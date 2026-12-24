package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.identity.service.LearningIdentityService.TeamInfo;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathMember;
import vn.com.coreacademy.learning.entity.LearningPathStage;
import vn.com.coreacademy.learning.entity.LearningPathStageProgress;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository.PathCourseRow;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository.PathUser;
import vn.com.coreacademy.learning.repository.LearningRepository;
import vn.com.coreacademy.learning.service.PathAssignmentService.OwnedPath;
import vn.com.coreacademy.learning.service.PathAssignmentService.Terms;

/**
 * Ai thuộc lộ trình của nhóm, ở trạng thái nào và chặng nào đã mở cho họ. Tác vụ nền gọi {@link #reconcileAll}; mỗi
 * người được xử lý trong một transaction riêng vì giao khóa và lưu tiến độ dùng chung một khóa ghi toàn hệ thống.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LearningPathMemberService {
    /** LearningIdentityService.learners trả tối đa 501 người mỗi lần hỏi. */
    private static final int LEARNER_BATCH = 500;

    private static final String AUDIT_ENTITY = "learning_path_member";

    private final LearningRepository repository;
    private final LearningPathAdminRepository paths;
    private final LearningPathMemberRepository members;
    private final PathAssignmentService assignments;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;
    private final IdentityAuditService audit;
    private final TransactionTemplate transaction;

    /** Kết quả một lượt: số người mới vừa được giao lộ trình và số người gặp lỗi, sẽ được thử lại ở lượt sau. */
    public record RunResult(int added, int failed) {
    }

    /**
     * Một lượt của tác vụ nền. Chạy lại không tạo thêm gì, kể cả khi hai lượt chạy cùng lúc. Lỗi của một người được
     * ghi log và không dừng những người còn lại. Không gọi bên trong một transaction.
     */
    public RunResult reconcileAll(Instant now) {
        int added = 0;
        int failed = 0;
        for (PathUser candidate : newMembers()) {
            try {
                if (Boolean.TRUE.equals(transaction.execute(status -> reconcile(candidate, now)))) {
                    added++;
                }
            } catch (RuntimeException exception) {
                failed++;
                log.error("Learning path member failed pathId={} userId={} type={}", candidate.pathId(),
                    candidate.userId(), exception.getClass().getName());
                log.debug("Learning path member failure detail", exception);
            }
        }
        if (added + failed > 0) {
            log.info("Learning path run finished added={} failed={}", added, failed);
        }
        return new RunResult(added, failed);
    }

    /**
     * Người mới là người trong nhóm, chưa có dòng thành viên và đủ điều kiện được giao học. Người chưa đổi mật khẩu tạm
     * vì vậy chờ đến lượt sau khi đổi, và hạn chỉ tính từ lúc đó. Nhóm hoặc đơn vị đã ngưng thì bỏ qua.
     */
    private List<PathUser> newMembers() {
        List<PathUser> candidates = members.withoutMember();
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<Long> teams = identity.activeTeams(false, Set.of(),
            candidates.stream().map(PathUser::teamId).collect(Collectors.toSet())).stream()
            .map(TeamInfo::id).collect(Collectors.toSet());

        List<PathUser> found = new ArrayList<>();
        for (int from = 0; from < candidates.size(); from += LEARNER_BATCH) {
            List<PathUser> batch = candidates.subList(from, Math.min(from + LEARNER_BATCH, candidates.size()));
            Set<String> learners = identity.learners(TargetType.USER, batch.stream().map(PathUser::userId).toList(),
                List.of(), null).stream().map(Person::id).collect(Collectors.toSet());
            batch.stream().filter(user -> teams.contains(user.teamId()) && learners.contains(user.userId()))
                .forEach(found::add);
        }
        return found;
    }

    /**
     * Đưa một người về đúng trạng thái với lộ trình. Danh sách cần xét được đọc trước khi giữ khóa nên mọi điều kiện
     * phải đọc lại ở đây. Trả false khi không còn gì để làm.
     */
    private boolean reconcile(PathUser candidate, Instant now) {
        lock.acquire();
        LearningPath path = repository.require(LearningPath.class, candidate.pathId());
        if (!PathStatus.PUBLISHED.equals(path.getStatus())
            || members.find(path.getId(), candidate.userId()).isPresent()
            || !isLearnerOf(path, candidate.userId())) {
            return false;
        }
        start(path, candidate.userId(), now, PathAssignmentService.SYSTEM);
        return true;
    }

    private boolean isLearnerOf(LearningPath path, String userId) {
        return identity.learners(TargetType.USER, List.of(userId), List.of(), null).stream()
            .anyMatch(person -> Objects.equals(person.teamId(), path.getOwnerTeamId())
                && Objects.equals(person.orgId(), path.getOwnerOrgId()));
    }

    /** Bắt đầu lộ trình cho một người chưa từng có dòng thành viên và mở chặng đầu tiên. */
    private void start(LearningPath path, String userId, Instant now, String actor) {
        LearningPathMember member = new LearningPathMember();
        member.setPathId(path.getId());
        member.setUserId(userId);
        member.setState(PathMemberState.ACTIVE);
        member.setStartedAt(now);
        repository.save(member, actor);
        audit.record(actor, AuditAction.PATH_MEMBER_STARTED, AUDIT_ENTITY, member.getId().toString(),
            path.getOwnerOrgId(), Map.of("pathId", path.getId(), "userId", userId));

        openStage(path, member, paths.stages(path.getId()).get(0), now, actor);
    }

    /**
     * Mở một chặng cho một người: ghi lúc mở và hạn rồi giao các khóa. Khóa tự chọn không có hạn. Khóa đang không giao
     * được thì bỏ qua thay vì làm hỏng cả chặng; chặng chờ khóa đó mở lại.
     */
    private void openStage(LearningPath path, LearningPathMember member, LearningPathStage stage, Instant now,
                           String actor) {
        LearningPathStageProgress progress = new LearningPathStageProgress();
        progress.setPathMemberId(member.getId());
        progress.setStageId(stage.getId());
        progress.setOpenedAt(now);
        progress.setDueAt(dueAt(now, stage.getDueDays()));
        repository.save(progress, actor);

        OwnedPath owned = new OwnedPath(path.getId(), path.getOwnerOrgId(), path.getOwnerTeamId());
        for (PathCourseRow course : paths.courseRows(path.getId(), path.getOwnerOrgId())) {
            if (course.stageId().equals(stage.getId()) && course.issue() == null) {
                Terms terms = course.required() ? new Terms(Requirement.MANDATORY, progress.getDueAt())
                    : new Terms(Requirement.OPTIONAL, null);
                assignments.assign(owned, course.courseId(), member.getUserId(), terms, now, actor);
            }
        }
    }

    /** Cuối ngày thứ dueDays sau ngày mở, theo ngày lịch Việt Nam; null khi chặng không đặt số ngày. */
    private static Instant dueAt(Instant openedAt, Integer dueDays) {
        return dueDays == null ? null : LearningActivityService.localDate(openedAt).plusDays(dueDays)
            .atTime(LocalTime.of(23, 59, 59)).atZone(LearningActivityService.ZONE).toInstant();
    }

    /**
     * Ghi mọi tài khoản đang ở trong nhóm là đã có mặt, bất kể vai trò và trạng thái: người cũ được mở lại tài khoản
     * không bị coi là người mới. Người đã có dòng giữ nguyên trạng thái. Trả số người vừa ghi.
     */
    @Transactional
    public int recordExisting(LearningPath path, String actorId) {
        lock.acquire();
        Set<String> known = new HashSet<>(paths.memberUserIds(path.getId()));
        List<String> added = identity.teamMemberIds(path.getOwnerTeamId()).stream()
            .filter(userId -> !known.contains(userId)).toList();
        for (String userId : added) {
            LearningPathMember member = new LearningPathMember();
            member.setPathId(path.getId());
            member.setUserId(userId);
            member.setState(PathMemberState.EXISTING);
            repository.save(member, actorId);
        }
        return added.size();
    }
}