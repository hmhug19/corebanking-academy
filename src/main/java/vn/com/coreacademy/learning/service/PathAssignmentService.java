package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.identity.service.LearningIdentityService.TeamInfo;
import vn.com.coreacademy.learning.constants.LearningCodes.AssignmentStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.EnrollmentMode;
import vn.com.coreacademy.learning.constants.LearningCodes.EnrollmentOrigin;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RecipientStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.entity.AssignmentRecipient;
import vn.com.coreacademy.learning.entity.AssignmentTarget;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseAssignment;
import vn.com.coreacademy.learning.entity.CourseEnrollment;
import vn.com.coreacademy.learning.entity.CourseRevision;
import vn.com.coreacademy.learning.entity.RecipientTargetSource;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningRepository;

/**
 * Giao khóa cho từng người theo lộ trình của Nhóm, không cần quản lý đang đăng nhập. Không mở API trực tiếp: đường này
 * không xét quyền giao học của ai (ADR 0006) mà tự kiểm tra khóa thuộc Ban và người học thuộc Nhóm của lộ trình.
 */
@Service
@RequiredArgsConstructor
public class PathAssignmentService {
    /** Tác nhân khi tác vụ nền làm; người bấm nút thì truyền mã cán bộ của người đó. */
    public static final String SYSTEM = "SYSTEM";

    private static final String ENTITY = "assignment_recipient";

    private final LearningRepository repository;
    private final LearningAssignmentService assignments;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;
    private final IdentityAuditService audit;

    /** Lộ trình và nơi sở hữu, đọc từ learning_paths; không nhận từ request. */
    public record OwnedPath(Long pathId, Long orgId, Long teamId) {
    }

    /** Yêu cầu và hạn riêng của một người với một khóa; dueAt null là không có hạn. */
    public record Terms(String requirement, Instant dueAt) {
    }

    /**
     * Giao một khóa cho một thành viên. Gọi lại không tạo thêm nghĩa vụ mà chỉ đưa yêu cầu và hạn về đúng terms; người
     * từng bị thu hồi dùng lại dòng người nhận cũ. Đã từng hoàn thành khóa thì không giao và trả rỗng.
     */
    @Transactional
    public Optional<AssignmentRecipient> assign(OwnedPath path, Long courseId, String userId, Terms terms,
                                                Instant startAt, String actor) {
        lock.acquire();
        Course course = repository.require(Course.class, courseId);
        if (!Objects.equals(course.getOwnerOrgId(), path.orgId())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        if (course.getPublishedRevisionId() == null) {
            throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
        }
        CourseRevision revision = repository.require(CourseRevision.class, course.getPublishedRevisionId());
        assignments.requirePublished(course, revision);
        TeamInfo team = identity.activeTeam(path.teamId());
        Person person = member(path, team, userId);

        var history = repository.enrollmentHistory(courseId, userId);
        if (history.stream().anyMatch(e -> ProgressStatus.COMPLETED.equals(e.getStatus()))) {
            return Optional.empty();
        }
        // Nghĩa vụ có thể nằm ở đợt của phiên bản cũ; xuất bản lại khóa không được làm một người có hai nghĩa vụ.
        Optional<AssignmentRecipient> current = active(path.pathId(), userId, List.of(courseId)).stream().findFirst();
        if (current.isPresent()) {
            change(current.get(), terms, path, actor);
            repository.flush();
            return current;
        }

        CourseAssignment assignment = repository.pathAssignment(path.pathId(), courseId, revision.getId())
            .orElseGet(() -> create(path, team, course, revision, terms, startAt, actor));
        CourseEnrollment enrollment = assignments.enrollment(course, revision, person, EnrollmentMode.CONTINUE,
            EnrollmentOrigin.ASSIGNED, actor);
        AssignmentRecipient recipient = repository.recipient(assignment.getId(), userId).orElse(null);
        boolean added = recipient == null;
        if (added) {
            recipient = new AssignmentRecipient();
            recipient.setAssignmentId(assignment.getId());
            recipient.setUserId(userId);
        }
        recipient.setEnrollmentId(enrollment.getId());
        recipient.setOrgIdSnapshot(person.orgId());
        recipient.setTeamIdSnapshot(person.teamId());
        recipient.setResolvedAt(Instant.now());
        recipient.setEffectiveStartAt(startAt);
        recipient.setEffectiveDueAt(terms.dueAt());
        recipient.setRequirement(terms.requirement());
        recipient.setStatus(RecipientStatus.ACTIVE);
        recipient.setRevokedAt(null);
        recipient.setRevokeReason(null);
        repository.save(recipient, actor);
        if (added) {
            RecipientTargetSource source = new RecipientTargetSource();
            source.setRecipientId(recipient.getId());
            source.setTargetId(repository.targets(assignment.getId()).get(0).getId());
            repository.save(source, actor);
        }
        audit.record(actor, AuditAction.COURSE_ASSIGNED, ENTITY, recipient.getId().toString(), path.orgId(),
            Map.of("pathId", path.pathId(), "courseId", courseId, "userId", userId));
        repository.flush();
        return Optional.of(recipient);
    }

    /**
     * Đổi yêu cầu và hạn của các khóa đang giao; dùng được cả khi khóa tạm dừng. Khóa đã học xong giữ hạn cũ để kết quả
     * đúng hạn không đổi về sau. Trả số nghĩa vụ đã đổi.
     */
    @Transactional
    public int changeTerms(OwnedPath path, String userId, Collection<Long> courseIds, Terms terms, String actor) {
        lock.acquire();
        int changed = 0;
        for (AssignmentRecipient recipient : active(path.pathId(), userId, courseIds)) {
            if (!finished(recipient) && change(recipient, terms, path, actor)) {
                changed++;
            }
        }
        repository.flush();
        return changed;
    }

    /**
     * Thu hồi những gì lộ trình đã giao trong các khóa này mà người học chưa xong. Lần học, điểm và lượt giao từ nguồn
     * khác giữ nguyên. Trả số nghĩa vụ đã thu hồi.
     */
    @Transactional
    public int takeBack(OwnedPath path, String userId, Collection<Long> courseIds, String reason, String actor) {
        lock.acquire();
        return takeBack(path, active(path.pathId(), userId, courseIds), reason, actor);
    }

    /** Như {@link #takeBack} cho mọi khóa lộ trình đã giao, kể cả khóa không còn trong lộ trình. */
    @Transactional
    public int takeBackAll(OwnedPath path, String userId, String reason, String actor) {
        lock.acquire();
        return takeBack(path, repository.activePathRecipients(path.pathId(), userId), reason, actor);
    }

    /** Như {@link #takeBack} cho mọi khóa lộ trình đã giao nằm ngoài courseIds. */
    @Transactional
    public int takeBackOthers(OwnedPath path, String userId, Collection<Long> courseIds, String reason, String actor) {
        lock.acquire();
        return takeBack(path, repository.activePathRecipients(path.pathId(), userId).stream()
            .filter(recipient -> !courseIds.contains(courseId(recipient))).toList(), reason, actor);
    }

    private int takeBack(OwnedPath path, List<AssignmentRecipient> recipients, String reason, String actor) {
        int revoked = 0;
        for (AssignmentRecipient recipient : recipients) {
            if (finished(recipient)) {
                continue;
            }
            assignments.revokeRecipient(recipient, reason, actor);
            audit.record(actor, AuditAction.ASSIGNMENT_REVOKED, ENTITY, recipient.getId().toString(), path.orgId(),
                Map.of("pathId", path.pathId()));
            revoked++;
        }
        repository.flush();
        return revoked;
    }

    /** Cùng điều kiện với giao học trực tiếp: active, có LEARNER/OWN, đã đổi mật khẩu tạm; thêm đúng Nhóm và Ban. */
    private Person member(OwnedPath path, TeamInfo team, String userId) {
        return identity.learners(TargetType.USER, List.of(userId), List.of(), null).stream()
            .filter(p -> Objects.equals(team.orgId(), path.orgId()) && Objects.equals(p.orgId(), path.orgId())
                && Objects.equals(p.teamId(), path.teamId()))
            .findFirst()
            .orElseThrow(() -> new BusinessException(LearningResponseCode.INVALID_REFERENCE));
    }

    private List<AssignmentRecipient> active(Long pathId, String userId, Collection<Long> courseIds) {
        return repository.activePathRecipients(pathId, userId).stream()
            .filter(recipient -> courseIds.contains(courseId(recipient)))
            .toList();
    }

    private Long courseId(AssignmentRecipient recipient) {
        return repository.require(CourseAssignment.class, recipient.getAssignmentId()).getCourseId();
    }

    private boolean finished(AssignmentRecipient recipient) {
        return ProgressStatus.COMPLETED.equals(
            repository.require(CourseEnrollment.class, recipient.getEnrollmentId()).getStatus());
    }

    private boolean change(AssignmentRecipient recipient, Terms terms, OwnedPath path, String actor) {
        if (Objects.equals(recipient.getEffectiveDueAt(), terms.dueAt())
            && Objects.equals(recipient.getRequirement(), terms.requirement())) {
            return false;
        }
        recipient.setEffectiveDueAt(terms.dueAt());
        recipient.setRequirement(terms.requirement());
        repository.save(recipient, actor);
        audit.record(actor, AuditAction.ASSIGNMENT_RESCHEDULED, ENTITY, recipient.getId().toString(), path.orgId(),
            Map.of("pathId", path.pathId()));
        return true;
    }

    /** Một đợt cho mỗi lộ trình, khóa và phiên bản. Hạn để trống ở đợt vì mỗi người có hạn riêng. */
    private CourseAssignment create(OwnedPath path, TeamInfo team, Course course, CourseRevision revision, Terms terms,
                                    Instant startAt, String actor) {
        CourseAssignment assignment = new CourseAssignment();
        assignment.setPathId(path.pathId());
        assignment.setCourseId(course.getId());
        assignment.setRevisionId(revision.getId());
        assignment.setAssigningOrgId(path.orgId());
        // Không ghi tên người bấm nút: đợt dùng chung cho cả Nhóm và quyền OWN xét theo người giao.
        assignment.setAssignedBy(SYSTEM);
        assignment.setStartAt(startAt);
        assignment.setRequirement(terms.requirement());
        assignment.setEnrollmentMode(EnrollmentMode.CONTINUE);
        assignment.setReminderEnabled(false);
        assignment.setReminderDaysBefore(0);
        assignment.setStatus(AssignmentStatus.ACTIVE);
        assignment.setActivatedAt(Instant.now());
        assignment.setIdempotencyKey("path:" + path.pathId() + ":revision:" + revision.getId());
        // Không có request để đối chiếu; khóa ở trên đã xác định đủ nội dung đợt giao.
        assignment.setRequestHash("path");
        repository.save(assignment, actor);

        AssignmentTarget target = new AssignmentTarget();
        target.setAssignmentId(assignment.getId());
        target.setTargetType(TargetType.TEAM);
        target.setTeamId(team.id());
        target.setIncludeDescendants(false);
        target.setTargetNameSnapshot(team.name());
        repository.save(target, actor);
        return assignment;
    }
}
