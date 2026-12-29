package vn.com.coreacademy.learning.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.common.dto.PageResponse;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.web.PageQuery;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Actor;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.learning.constants.LearningCodes.AssignmentStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.EnrollmentMode;
import vn.com.coreacademy.learning.constants.LearningCodes.EnrollmentOrigin;
import vn.com.coreacademy.learning.constants.LearningCodes.GroupStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RecipientStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderChannel;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderKey;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionChangeMode;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionState;
import vn.com.coreacademy.learning.constants.LearningCodes.ShareStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.constants.LearningLimits;
import vn.com.coreacademy.learning.dto.LearningDetails;
import vn.com.coreacademy.learning.dto.LearningRequests;
import vn.com.coreacademy.learning.dto.LearningViews;
import vn.com.coreacademy.learning.email.EmailReminderReport;
import vn.com.coreacademy.learning.entity.AssignmentRecipient;
import vn.com.coreacademy.learning.entity.AssignmentTarget;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseAssignment;
import vn.com.coreacademy.learning.entity.CourseEnrollment;
import vn.com.coreacademy.learning.entity.CourseRevision;
import vn.com.coreacademy.learning.entity.CourseShare;
import vn.com.coreacademy.learning.entity.LearningGroup;
import vn.com.coreacademy.learning.entity.LearningGroupMember;
import vn.com.coreacademy.learning.entity.LearningReminder;
import vn.com.coreacademy.learning.entity.RecipientTargetSource;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.mapper.LearningMapper;
import vn.com.coreacademy.learning.repository.CourseAssignmentRepository;
import vn.com.coreacademy.learning.repository.LearningGroupRepository;
import vn.com.coreacademy.learning.repository.LearningRepository;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LearningAssignmentService {
    private static final Set<String> ASSIGNMENT_SORTS = Set.of("id", "startAt", "dueAt", "title");

    private final LearningRepository repository;
    private final LearningGroupRepository groups;
    private final CourseAssignmentRepository assignments;
    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;
    private final LearningContentService content;
    private final LearningMapper mapper;
    private final IdentityAuditService audit;
    private final EmailReminderReport emailReport;
    private final ObjectMapper json;

    public PageResponse<LearningViews.LearningGroupView> groups(Long orgId, int page, int size) {
        var actor = access.actor();
        access.requireManage(actor, orgId, null, null);
        return PageResponse.from(groups.findByOwnerOrgId(orgId,
            PageQuery.of(page, size, "id,asc", Set.of("id"))).map(mapper::view));
    }

    public LearningDetails.GroupDetail group(Long id) {
        var actor = access.actor();
        LearningGroup group = repository.require(LearningGroup.class, id);
        access.requireManage(actor, group.getOwnerOrgId(), null, null);
        return groupDetail(group);
    }

    @Transactional
    public LearningDetails.GroupDetail createGroup(LearningRequests.GroupRequest request) {
        // Bước 1: nhóm học không tạo role; chỉ người quản lý phạm vi tổ chức được gom thành viên.
        var actor = access.actor();
        access.requireManage(actor, request.ownerOrgId(), null, null);
        lock.acquire();
        if (groups.existsByOwnerOrgIdAndCodeIgnoreCase(request.ownerOrgId(), request.code().strip())) {
            throw new BusinessException(LearningResponseCode.DUPLICATE);
        }
        LearningGroup group = new LearningGroup();
        group.setOwnerOrgId(request.ownerOrgId());
        group.setCode(request.code().strip());
        group.setName(request.name().strip());
        group.setDescription(request.description());
        group.setStatus(GroupStatus.ACTIVE);
        repository.save(group, actor.person().id());
        audit.record(actor.person().id(), AuditAction.GROUP_CREATED, TargetType.LEARNING_GROUP,
            group.getId().toString(),
            group.getOwnerOrgId(), Map.of());
        repository.flush();
        return groupDetail(group);
    }

    @Transactional
    public LearningDetails.GroupDetail members(Long id, LearningRequests.MembersRequest request) {
        var actor = access.actor();
        lock.acquire();
        LearningGroup group = repository.require(LearningGroup.class, id);
        access.requireManage(actor, group.getOwnerOrgId(), null, null);
        LearningContentService.version(group, request.expectedVersion());
        Set<String> desired = Set.copyOf(request.userIds());
        var selected = identity.learners(TargetType.USER, desired, Set.of(), null);
        if (selected.size() != desired.size()) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }

        // Bước 2: kiểm tra toàn bộ thành viên trước khi thay; không âm thầm bỏ người ngoài quyền.
        for (Person person : selected) {
            access.requireRecipientScope(actor, person);
            if (!group.getOwnerOrgId().equals(person.orgId())) {
                throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
            }
        }
        var existing = repository.members(id);
        Instant now = Instant.now();
        for (LearningGroupMember member : existing) {
            if (!desired.contains(member.getUserId())) {
                member.setLeftAt(now);
                repository.save(member, actor.person().id());
            }
        }
        Set<String> current = existing.stream().map(LearningGroupMember::getUserId)
            .collect(Collectors.toSet());
        for (String user : desired) {
            if (!current.contains(user)) {
                LearningGroupMember member = new LearningGroupMember();
                member.setGroupId(id);
                member.setUserId(user);
                member.setJoinedAt(now);
                member.setAddedBy(actor.person().id());
                repository.save(member, actor.person().id());
            }
        }

        // Bước 3: đổi version nhóm kể cả danh sách con; assignment cũ vẫn giữ snapshot riêng.
        repository.save(group, actor.person().id());
        repository.flush();
        // Ép tăng version khi chỉ thay bảng con để expectedVersion vẫn bảo vệ lần thay thành viên tiếp theo.
        repository.incrementVersion(group);
        audit.record(actor.person().id(), AuditAction.GROUP_MEMBERS_CHANGED, TargetType.LEARNING_GROUP, id.toString(),
            group.getOwnerOrgId(), Map.of("memberCount", desired.size()));
        repository.flush();
        return groupDetail(group);
    }

    public List<LearningViews.CourseShareView> shares(Long courseId) {
        var actor = access.actor();
        access.requireManage(actor, repository.require(Course.class, courseId));
        return repository.shares(courseId).stream().map(mapper::view).toList();
    }

    @Transactional
    public LearningViews.CourseShareView share(Long courseId, LearningRequests.ShareRequest request) {
        var actor = access.actor();
        lock.acquire();
        Course course = repository.require(Course.class, courseId);
        access.requireManage(actor, course);
        identity.activeOrg(request.orgId());
        if (course.getOwnerOrgId().equals(request.orgId())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        var value = repository.shares(courseId).stream().filter(s -> s.getOrgId().equals(request.orgId()))
            .findFirst().orElseGet(CourseShare::new);
        value.setCourseId(courseId);
        value.setOrgId(request.orgId());
        value.setIncludeDescendants(request.includeDescendants());
        value.setCanAssign(request.canAssign());
        value.setCanSelfEnroll(request.canSelfEnroll());
        value.setStatus(request.active() ? ShareStatus.ACTIVE : ShareStatus.REVOKED);
        value.setSharedBy(actor.person().id());
        value.setSharedAt(Instant.now());
        value.setRevokedAt(request.active() ? null : Instant.now());
        repository.save(value, actor.person().id());
        audit.record(actor.person().id(), AuditAction.COURSE_SHARED, "course", courseId.toString(),
            course.getOwnerOrgId(), Map.of("targetOrgId", request.orgId(), "active", request.active()));
        repository.flush();
        return mapper.view(value);
    }

    public PageResponse<LearningViews.CourseAssignmentView> list(Long courseId, Long assigningOrgId, int page,
                                                                 int size) {
        var actor = access.actor();
        access.requireManage(actor, assigningOrgId, null, null);
        Course course = repository.require(Course.class, courseId);
        // Đọc lịch sử không đồng nghĩa đơn vị hiện tại được phép tạo lượt giao mới cho khóa khác đơn vị.
        if (!access.canManage(actor, course.getOwnerOrgId(), course.getOwnerTeamId(), course.getOwnerUserId())) {
            requireAssignCourse(actor, course, assigningOrgId);
        }
        return PageResponse.from(assignments.findByCourseIdAndAssigningOrgId(courseId, assigningOrgId,
            PageQuery.of(page, size, "id,desc", Set.of("id"))).map(mapper::view));
    }

    /**
     * Danh sách đợt giao của một đơn vị qua mọi khóa, có thể lọc một khóa, kèm khóa học, đối tượng và số liệu người
     * nhận. Đây là các đợt chính đơn vị đã tạo nên chỉ cần quyền quản lý đơn vị giao.
     */
    public PageResponse<LearningDetails.AssignmentSummary> listForOrg(Long assigningOrgId, Long courseId, int page,
                                                                      int size, String sort) {
        var actor = access.actor();
        access.requireManage(actor, assigningOrgId, null, null);
        var pageable = PageQuery.of(page, size, sort, ASSIGNMENT_SORTS);
        var result = courseId == null
            ? assignments.findByAssigningOrgId(assigningOrgId, pageable)
            : assignments.findByCourseIdAndAssigningOrgId(courseId, assigningOrgId, pageable);
        List<Long> ids = result.getContent().stream().map(CourseAssignment::getId).toList();
        if (ids.isEmpty()) {
            return PageResponse.from(result.map(value -> summary(value, null, Map.of(), Map.of())));
        }

        // Gom khóa học, đối tượng và số liệu cho cả trang để không truy vấn theo từng dòng.
        Map<Long, Object[]> courses = new HashMap<>();
        for (Object[] row : repository.assignmentCourses(ids)) {
            courses.put((Long) row[0], row);
        }
        Map<Long, List<LearningViews.AssignmentTargetView>> targets = new HashMap<>();
        for (AssignmentTarget target : repository.targets(ids)) {
            targets.computeIfAbsent(target.getAssignmentId(), key -> new ArrayList<>()).add(mapper.view(target));
        }
        Map<Long, Object[]> counts = new HashMap<>();
        for (Object[] row : repository.assignmentCounts(ids, Instant.now())) {
            counts.put((Long) row[0], row);
        }
        return PageResponse.from(result.map(value -> summary(value, courses.get(value.getId()), targets, counts)));
    }

    public LearningDetails.AssignmentDetail get(Long id) {
        CourseAssignment value = repository.require(CourseAssignment.class, id);
        requireAssignmentManager(access.actor(), value);
        return assignmentDetail(value, emailReport.summary(id));
    }

    /** Resolve snapshot, loại trùng và gắn enrollment trong một transaction toàn bộ thành công hoặc rollback. */
    @Transactional
    public LearningDetails.AssignmentDetail assign(Long courseId, LearningRequests.AssignmentRequest request) {
        // Bước 1: lấy actor, khóa ghi rồi kiểm tra quyền khai thác khóa và phạm vi đơn vị giao.
        var actor = access.actor();
        lock.acquire();
        Course course = repository.require(Course.class, courseId);
        requireAssignCourse(actor, course, request.assigningOrgId());
        String hash = hash(request);
        var prior = repository.idempotentAssignment(actor.person().id(), request.idempotencyKey());
        if (!prior.isEmpty()) {
            CourseAssignment existing = prior.get(0);
            if (!courseId.equals(existing.getCourseId()) || !hash.equals(existing.getRequestHash())) {
                throw new BusinessException(LearningResponseCode.CONFLICT);
            }
            return assignmentDetail(existing);
        }
        if (request.dueAt() != null && request.dueAt().isBefore(request.startAt())) {
            throw BusinessException.validation("dueAt", "OUT_OF_RANGE", "Hạn hoàn thành phải sau thời điểm mở học.");
        }
        CourseRevision revision = repository.require(CourseRevision.class, request.revisionId());
        requirePublished(course, revision);
        if (!revision.getId().equals(course.getPublishedRevisionId())) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
        CourseAssignment assignment = new CourseAssignment();
        assignment.setCourseId(courseId);
        assignment.setRevisionId(revision.getId());
        assignment.setAssigningOrgId(request.assigningOrgId());
        assignment.setAssignedBy(actor.person().id());
        assignment.setTitle(request.title());
        assignment.setStartAt(request.startAt());
        assignment.setDueAt(request.dueAt());
        assignment.setRequirement(request.requirement());
        assignment.setEnrollmentMode(request.enrollmentMode());
        assignment.setReminderEnabled(request.reminderEnabled());
        assignment.setReminderDaysBefore(request.reminderDaysBefore());
        assignment.setStatus(AssignmentStatus.ACTIVE);
        assignment.setActivatedAt(Instant.now());
        assignment.setIdempotencyKey(request.idempotencyKey());
        assignment.setRequestHash(hash);
        repository.save(assignment, actor.person().id());

        // Bước 2: resolve từng target từ DB; giữ tất cả nguồn nhưng mỗi user chỉ có một recipient trong đợt.
        Map<String, Person> people = new TreeMap<>();
        Map<String, List<Long>> sources = new LinkedHashMap<>();
        for (var input : request.targets()) {
            var resolved = resolveTarget(actor, request.assigningOrgId(), input, assignment.getId());
            if (resolved.people().isEmpty() || resolved.people().size() > LearningLimits.MAX_LEARNERS_PER_ASSIGNMENT) {
                throw new BusinessException(LearningResponseCode.EMPTY_TARGET);
            }
            for (Person person : resolved.people()) {
                access.requireRecipientScope(actor, person);
                if (!identity.activeOrgIds(request.assigningOrgId(), true).contains(person.orgId())) {
                    throw new AccessDeniedException("Recipient outside assigning organization");
                }
                people.put(person.id(), person);
                sources.computeIfAbsent(person.id(), key -> new ArrayList<>()).add(resolved.target().getId());
            }
        }
        if (people.size() > LearningLimits.MAX_LEARNERS_PER_ASSIGNMENT) {
            throw new BusinessException(LearningResponseCode.EMPTY_TARGET);
        }

        // Bước 3: dùng chung lần học tương thích; giữ hạn/nghĩa vụ riêng tại từng người nhận.
        for (Person person : people.values()) {
            CourseEnrollment enrollment = enrollment(course, revision, person, request.enrollmentMode(),
                EnrollmentOrigin.ASSIGNED, actor.person().id());
            AssignmentRecipient recipient = new AssignmentRecipient();
            recipient.setAssignmentId(assignment.getId());
            recipient.setUserId(person.id());
            recipient.setEnrollmentId(enrollment.getId());
            recipient.setOrgIdSnapshot(person.orgId());
            recipient.setTeamIdSnapshot(person.teamId());
            recipient.setResolvedAt(Instant.now());
            recipient.setEffectiveStartAt(request.startAt());
            recipient.setEffectiveDueAt(request.dueAt());
            recipient.setRequirement(request.requirement());
            recipient.setStatus(RecipientStatus.ACTIVE);
            repository.save(recipient, actor.person().id());
            for (Long targetId : sources.get(person.id())) {
                RecipientTargetSource source = new RecipientTargetSource();
                source.setRecipientId(recipient.getId());
                source.setTargetId(targetId);
                repository.save(source, actor.person().id());
            }
            if (request.reminderEnabled() && request.dueAt() != null) {
                createReminder(recipient, request.reminderDaysBefore(), actor.person().id());
            }
        }

        // Bước 4: audit và commit snapshot; đổi thành viên nhóm sau đó không đổi người đã nhận.
        audit.record(actor.person().id(), AuditAction.COURSE_ASSIGNED, "course_assignment",
            assignment.getId().toString(), request.assigningOrgId(), Map.of("recipientCount", people.size()));
        repository.flush();
        return assignmentDetail(assignment);
    }

    @Transactional
    public LearningViews.AssignmentRecipientView revoke(Long recipientId, LearningRequests.RevokeRequest request) {
        var actor = access.actor();
        lock.acquire();
        AssignmentRecipient recipient = repository.require(AssignmentRecipient.class, recipientId);
        CourseAssignment assignment = repository.require(CourseAssignment.class, recipient.getAssignmentId());
        requireAssignmentManager(actor, assignment);
        requireManual(assignment);
        if (RecipientStatus.REVOKED.equals(recipient.getStatus())) {
            return mapper.view(recipient);
        }
        revokeRecipient(recipient, request.reason(), actor.person().id());
        audit.record(actor.person().id(), AuditAction.ASSIGNMENT_REVOKED, "assignment_recipient",
            recipientId.toString(), assignment.getAssigningOrgId(), Map.of());
        repository.flush();
        return mapper.view(recipient);
    }

    /**
     * Đổi lịch đợt giao còn hiệu lực: cập nhật đợt và hạn riêng của mọi người nhận còn hiệu lực, hủy nhắc đang chờ rồi
     * lập lại theo hạn mới. Người đã thu hồi giữ nguyên. Khóa học, đối tượng và yêu cầu không đổi qua thao tác này.
     */
    @Transactional
    public LearningDetails.AssignmentDetail reschedule(Long id, LearningRequests.AssignmentScheduleRequest request) {
        var actor = access.actor();
        lock.acquire();
        CourseAssignment assignment = repository.require(CourseAssignment.class, id);
        requireAssignmentManager(actor, assignment);
        requireManual(assignment);
        requireActive(assignment);
        LearningContentService.version(assignment, request.expectedVersion());
        if (request.dueAt() != null && request.dueAt().isBefore(request.startAt())) {
            throw BusinessException.validation("dueAt", "OUT_OF_RANGE", "Hạn hoàn thành phải sau thời điểm mở học.");
        }
        assignment.setStartAt(request.startAt());
        assignment.setDueAt(request.dueAt());
        assignment.setReminderEnabled(request.reminderEnabled());
        assignment.setReminderDaysBefore(request.reminderDaysBefore());
        repository.save(assignment, actor.person().id());

        int changed = 0;
        for (AssignmentRecipient recipient : repository.recipients(id)) {
            if (!RecipientStatus.ACTIVE.equals(recipient.getStatus())) {
                continue;
            }
            recipient.setEffectiveStartAt(request.startAt());
            recipient.setEffectiveDueAt(request.dueAt());
            repository.save(recipient, actor.person().id());
            cancelPendingReminders(recipient.getId(), actor.person().id());
            if (request.reminderEnabled() && request.dueAt() != null) {
                createReminder(recipient, request.reminderDaysBefore(), actor.person().id());
            }
            changed++;
        }
        audit.record(actor.person().id(), AuditAction.ASSIGNMENT_RESCHEDULED, "course_assignment", id.toString(),
            assignment.getAssigningOrgId(), Map.of("recipientCount", changed));
        repository.flush();
        return assignmentDetail(assignment);
    }

    /**
     * Tạo nhắc học trong ứng dụng ngay cho người nhận còn hiệu lực chưa hoàn thành. Mỗi người chỉ được nhắc thủ công
     * một lần mỗi ngày (Asia/Ho_Chi_Minh) cho một đợt; lần bấm lặp trong ngày không tạo thêm thông báo.
     */
    @Transactional
    public LearningDetails.RemindResult remind(Long id) {
        var actor = access.actor();
        lock.acquire();
        CourseAssignment assignment = repository.require(CourseAssignment.class, id);
        requireAssignmentManager(actor, assignment);
        requireManual(assignment);
        requireActive(assignment);
        if (assignment.getDueAt() == null) {
            throw BusinessException.validation("dueAt", "REQUIRED", "Đợt giao không có hạn hoàn thành để nhắc học.");
        }

        Instant now = Instant.now();
        Map<String, AssignmentRecipient> pending = new LinkedHashMap<>();
        for (AssignmentRecipient recipient : repository.unfinishedRecipients(id)) {
            pending.put(manualReminderKey(recipient, now), recipient);
        }
        if (!pending.isEmpty()) {
            repository.existingReminderKeys(pending.keySet()).forEach(pending::remove);
        }
        for (AssignmentRecipient recipient : pending.values()) {
            remindRecipient(recipient, recipient.getEffectiveDueAt() == null
                ? assignment.getDueAt() : recipient.getEffectiveDueAt(), now, actor.person().id());
        }
        audit.record(actor.person().id(), AuditAction.ASSIGNMENT_REMINDED, "course_assignment", id.toString(),
            assignment.getAssigningOrgId(), Map.of("recipientCount", pending.size()));
        repository.flush();
        return emailReport.reminded(pending.values().stream().map(AssignmentRecipient::getUserId).toList());
    }

    /**
     * Thu hồi cả đợt giao: mọi người nhận còn hiệu lực bị thu hồi với cùng lý do và hủy nhắc đang chờ. Lần học, điểm
     * và tiến độ được giữ như thu hồi từng người. Gọi lại với đợt đã thu hồi trả kết quả hiện tại.
     */
    @Transactional
    public LearningDetails.AssignmentDetail revokeAssignment(Long id, LearningRequests.RevokeRequest request) {
        var actor = access.actor();
        lock.acquire();
        CourseAssignment assignment = repository.require(CourseAssignment.class, id);
        requireAssignmentManager(actor, assignment);
        requireManual(assignment);
        if (AssignmentStatus.REVOKED.equals(assignment.getStatus())) {
            return assignmentDetail(assignment);
        }
        int revoked = 0;
        for (AssignmentRecipient recipient : repository.recipients(id)) {
            if (RecipientStatus.ACTIVE.equals(recipient.getStatus())) {
                revokeRecipient(recipient, request.reason(), actor.person().id());
                revoked++;
            }
        }
        assignment.setStatus(AssignmentStatus.REVOKED);
        repository.save(assignment, actor.person().id());
        audit.record(actor.person().id(), AuditAction.ASSIGNMENT_WITHDRAWN, "course_assignment", id.toString(),
            assignment.getAssigningOrgId(), Map.of("recipientCount", revoked));
        repository.flush();
        return assignmentDetail(assignment);
    }

    @Transactional
    public LearningViews.CourseEnrollmentView selfEnroll(Long courseId) {
        var actor = access.actor();
        access.requireLearner(actor);
        lock.acquire();
        Course course = repository.require(Course.class, courseId);
        if (course.getPublishedRevisionId() == null || !canDiscover(actor, course, true)) {
            throw new AccessDeniedException("Self enrollment denied");
        }
        CourseRevision revision = repository.require(CourseRevision.class, course.getPublishedRevisionId());
        requirePublished(course, revision);
        if (!Requirement.OPTIONAL.equals(revision.getDefaultRequirement())) {
            throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
        }
        CourseEnrollment enrollment = enrollment(course, revision, actor.person(), EnrollmentMode.CONTINUE,
            EnrollmentOrigin.SELF,
            actor.person().id());
        // Nếu đã được giao rồi tự đăng ký hợp lệ, giữ cả quyền tự học khi nghĩa vụ giao được thu hồi.
        if (enrollment.getSelfEnrolledAt() == null) {
            enrollment.setSelfEnrolledAt(Instant.now());
        }
        repository.save(enrollment, actor.person().id());
        audit.record(actor.person().id(), AuditAction.SELF_ENROLLED, "course_enrollment",
            enrollment.getId().toString(), actor.person().orgId(), Map.of());
        repository.flush();
        return mapper.view(enrollment);
    }

    public boolean canDiscover(Actor actor, Course course, boolean selfEnroll) {
        if (Objects.equals(actor.person().orgId(), course.getOwnerOrgId())) {
            return true;
        }
        return repository.shares(course.getId()).stream().anyMatch(s -> ShareStatus.ACTIVE.equals(s.getStatus())
            && (!selfEnroll || s.getCanSelfEnroll())
            && (Objects.equals(s.getOrgId(), actor.person().orgId()) || (s.getIncludeDescendants()
                && identity.activeAncestorIds(actor.person().orgId()).contains(s.getOrgId()))));
    }

    public CourseEnrollment requireOwnEnrollment(Actor actor, Long id, boolean studying) {
        access.requireLearner(actor);
        CourseEnrollment enrollment = repository.require(CourseEnrollment.class, id);
        if (!actor.person().id().equals(enrollment.getUserId())) {
            throw new AccessDeniedException("Enrollment owner denied");
        }
        Course course = repository.require(Course.class, enrollment.getCourseId());
        if (ProgressStatus.WITHDRAWN.equals(enrollment.getStatus())) {
            throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
        }
        if (studying) {
            if (!CourseStatus.ACTIVE.equals(course.getLifecycleStatus())) {
                throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
            }
            CourseRevision revision = repository.require(CourseRevision.class, enrollment.getRevisionId());
            content.requireCatalogAvailable(revision);
            boolean assigned = repository.enrollmentRecipients(id).stream()
                .anyMatch(r -> !r.getEffectiveStartAt().isAfter(Instant.now()));
            boolean self = enrollment.getSelfEnrolledAt() != null && canDiscover(actor, course, true);
            if (!assigned && !self) {
                throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
            }
        }
        return enrollment;
    }

    private String revisionImpactToken(List<AssignmentRecipient> recipients) {
        String versions = recipients.stream().map(r -> r.getId() + ":" + r.getRowVersion()).sorted()
            .collect(Collectors.joining(","));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(versions.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Cannot fingerprint revision impact", exception);
        }
    }

    public LearningDetails.RevisionChangePreview revisionChangePreview(Long recipientId) {
        var actor = access.actor();
        AssignmentRecipient recipient = repository.require(AssignmentRecipient.class, recipientId);
        CourseAssignment source = repository.require(CourseAssignment.class, recipient.getAssignmentId());
        requireAssignmentManager(actor, source);
        requireManual(source);
        CourseEnrollment current = repository.require(CourseEnrollment.class, recipient.getEnrollmentId());
        if (!source.getCourseId().equals(current.getCourseId()) || !recipient.getUserId().equals(current.getUserId())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        Course course = repository.require(Course.class, current.getCourseId());
        CourseRevision previous = repository.require(CourseRevision.class, current.getRevisionId());
        CourseRevision target = course.getPublishedRevisionId() == null ? null
            : repository.require(CourseRevision.class, course.getPublishedRevisionId());
        var obligations = repository.enrollmentRecipients(current.getId());
        boolean completed = ProgressStatus.COMPLETED.equals(current.getStatus());
        boolean ownsAll = obligations.stream().allMatch(r -> {
            var assignment = repository.require(CourseAssignment.class, r.getAssignmentId());
            // Đổi lần học chưa hoàn thành sẽ thu hồi hoặc chuyển luôn nghĩa vụ của lộ trình gắn cùng lần học đó.
            return (assignment.getPathId() == null || completed)
                && access.canManage(actor, assignment.getAssigningOrgId(), null, assignment.getAssignedBy());
        });
        Long latest = repository.enrollmentHistory(course.getId(), current.getUserId()).stream()
            .filter(e -> !ProgressStatus.WITHDRAWN.equals(e.getStatus())).map(CourseEnrollment::getId)
            .findFirst().orElse(null);
        boolean allowed = target != null && CourseStatus.ACTIVE.equals(course.getLifecycleStatus())
            && AssignmentStatus.ACTIVE.equals(source.getStatus()) && RecipientStatus.ACTIVE.equals(recipient.getStatus())
            && current.getId().equals(latest) && ownsAll;
        boolean untouched = ProgressStatus.NOT_STARTED.equals(current.getStatus()) && current.getStartedAt() == null
            && current.getLastAccessAt() == null && current.getProgressPercent().signum() == 0
            && !repository.enrollmentHasInteractions(current.getId());
        String reason = !allowed ? "Lần học không còn hiện hành, nguồn giao không còn hiệu lực hoặc có nghĩa vụ ngoài quyền quản lý."
            : !untouched ? "Học viên đã có tương tác hoặc kết quả; cần tạo lần học lại để giữ lịch sử." : null;
        return new LearningDetails.RevisionChangePreview(current.getId(), current.getRowVersion(), previous.getId(),
            previous.getRevisionNo(), target == null ? null : target.getId(), target == null ? null : target.getRevisionNo(),
            current.getStatus(), obligations.size(), revisionImpactToken(obligations), allowed && untouched && !previous.getId().equals(target.getId()),
            allowed, reason);
    }

    @Transactional
    public LearningDetails.RevisionChangeResult changeRevision(Long recipientId, LearningRequests.RevisionChangeRequest request) {
        var actor = access.actor();
        lock.acquire();
        var preview = revisionChangePreview(recipientId);
        if (!preview.impactToken().equals(request.impactToken())
            || !preview.enrollmentId().equals(request.enrollmentId())
            || !Objects.equals(preview.targetRevisionId(), request.targetRevisionId())) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
        CourseEnrollment previous = repository.require(CourseEnrollment.class, request.enrollmentId());
        LearningContentService.version(previous, request.expectedVersion());
        boolean transfer = RevisionChangeMode.TRANSFER.equals(request.mode());
        if (transfer ? !preview.canTransfer() : !preview.canRelearn()) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
        AssignmentRecipient recipient = repository.require(AssignmentRecipient.class, recipientId);
        CourseAssignment source = repository.require(CourseAssignment.class, recipient.getAssignmentId());
        Course course = repository.require(Course.class, previous.getCourseId());
        CourseRevision target = repository.require(CourseRevision.class, request.targetRevisionId());
        requireAssignCourse(actor, course, source.getAssigningOrgId());
        requirePublished(course, target);
        Person person = identity.activePerson(previous.getUserId());
        access.requireRecipientScope(actor, person);
        var obligations = repository.enrollmentRecipients(previous.getId());
        String previousStatus = previous.getStatus();
        if (!ProgressStatus.COMPLETED.equals(previous.getStatus())) {
            previous.setStatus(ProgressStatus.WITHDRAWN);
            repository.save(previous, actor.person().id());
        }
        CourseEnrollment next;
        Long assignmentId = source.getId();
        if (transfer) {
            next = enrollment(course, target, person, EnrollmentMode.RETAKE, previous.getEnrollmentOrigin(), actor.person().id());
            next.setSelfEnrolledAt(previous.getSelfEnrolledAt());
            repository.save(next, actor.person().id());
            for (AssignmentRecipient obligation : obligations) {
                obligation.setEnrollmentId(next.getId());
                repository.save(obligation, actor.person().id());
            }
        } else {
            if (!ProgressStatus.COMPLETED.equals(previous.getStatus())) {
                for (AssignmentRecipient obligation : obligations) {
                    revokeRecipient(obligation, request.reason(), actor.person().id());
                }
            }
            var assigned = assign(course.getId(), new LearningRequests.AssignmentRequest(target.getId(),
                source.getAssigningOrgId(), "Học lại phiên bản " + target.getRevisionNo(), Instant.now(), request.dueAt(),
                source.getRequirement(), EnrollmentMode.RETAKE, false, 0, request.idempotencyKey(),
                List.of(new LearningRequests.TargetInput(TargetType.USER, person.id(), null, null, null, false))));
            assignmentId = assigned.assignment().id();
            next = repository.require(CourseEnrollment.class, assigned.recipients().get(0).enrollmentId());
        }
        audit.record(actor.person().id(), transfer ? AuditAction.ENROLLMENT_TRANSFERRED : AuditAction.RELEARNING_ASSIGNED,
            "course_enrollment", previous.getId().toString(), source.getAssigningOrgId(),
            Map.of("previousRevisionId", previous.getRevisionId(), "revisionId", target.getId(),
                "enrollmentId", next.getId(), "assignmentId", assignmentId, "reason", request.reason(),
                "previousStatus", previousStatus, "affectedRecipientIds", obligations.stream().map(AssignmentRecipient::getId).toList()));
        repository.flush();
        return new LearningDetails.RevisionChangeResult(previous.getId(), next.getId(), assignmentId, target.getId());
    }

    CourseEnrollment enrollment(Course course, CourseRevision revision, Person person, String mode, String origin,
                                String actor) {
        var history = repository.enrollmentHistory(course.getId(), person.id());
        var open = history.stream().filter(e -> Set.of(ProgressStatus.NOT_STARTED,
            ProgressStatus.IN_PROGRESS).contains(e.getStatus()))
            .findFirst();
        if (EnrollmentMode.CONTINUE.equals(mode)) {
            if (open.isPresent()) {
                return open.get();
            }
            var matching = history.stream().filter(e -> !ProgressStatus.WITHDRAWN.equals(e.getStatus())
                && revision.getId().equals(e.getRevisionId())).findFirst();
            if (matching.isPresent()) {
                return matching.get();
            }
        }
        if (open.isPresent()) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
        CourseEnrollment value = new CourseEnrollment();
        value.setCourseId(course.getId());
        value.setRevisionId(revision.getId());
        value.setUserId(person.id());
        value.setCycleNo(history.stream().mapToInt(CourseEnrollment::getCycleNo).max().orElse(0) + 1);
        value.setEnrollmentOrigin(origin);
        value.setSelfEnrolledAt(EnrollmentOrigin.SELF.equals(origin) ? Instant.now() : null);
        value.setOrgIdSnapshot(person.orgId());
        value.setTeamIdSnapshot(person.teamId());
        value.setEnrolledAt(Instant.now());
        value.setStatus(ProgressStatus.NOT_STARTED);
        value.setProgressPercent(BigDecimal.ZERO);
        repository.save(value, actor);
        return value;
    }

    private record Resolved(AssignmentTarget target, List<Person> people) {
    }

    private Resolved resolveTarget(Actor actor, Long assigningOrgId, LearningRequests.TargetInput input,
                                   Long assignmentId) {
        int count = (input.userId() == null ? 0 : 1) + (input.teamId() == null ? 0 : 1)
            + (input.orgId() == null ? 0 : 1) + (input.groupId() == null ? 0 : 1);
        if (count != 1 || (!TargetType.ORG.equals(input.targetType()) && input.includeDescendants())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        boolean correctColumn = switch (input.targetType()) {
            case TargetType.USER -> input.userId() != null && !input.userId().isBlank();
            case TargetType.TEAM -> input.teamId() != null;
            case TargetType.ORG -> input.orgId() != null;
            case TargetType.LEARNING_GROUP -> input.groupId() != null;
            default -> false;
        };
        if (!correctColumn) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        AssignmentTarget target = new AssignmentTarget();
        target.setAssignmentId(assignmentId);
        target.setTargetType(input.targetType());
        target.setUserId(input.userId());
        target.setTeamId(input.teamId());
        target.setOrgId(input.orgId());
        target.setGroupId(input.groupId());
        target.setIncludeDescendants(input.includeDescendants());
        List<Person> people;
        switch (input.targetType()) {
            case TargetType.USER -> {
                Person person = identity.activePerson(input.userId());
                access.requireRecipientScope(actor, person);
                target.setTargetNameSnapshot(person.name());
                people = identity.learners(TargetType.USER, List.of(person.id()), Set.of(), null);
            }
            case TargetType.TEAM -> {
                var team = identity.activeTeam(input.teamId());
                access.requireManage(actor, team.orgId(), team.id(), null);
                target.setTargetNameSnapshot(team.name());
                people = identity.learners(TargetType.TEAM, List.of(), Set.of(team.orgId()), team.id());
            }
            case TargetType.ORG -> {
                var orgs = identity.activeOrgIds(input.orgId(), input.includeDescendants());
                for (Long org : orgs) {
                    access.requireManage(actor, org, null, null);
                }
                target.setTargetNameSnapshot(identity.activeOrg(input.orgId()));
                people = identity.learners(TargetType.ORG, List.of(), orgs, null);
            }
            case TargetType.LEARNING_GROUP -> {
                LearningGroup group = repository.require(LearningGroup.class, input.groupId());
                access.requireManage(actor, group.getOwnerOrgId(), null, null);
                if (!GroupStatus.ACTIVE.equals(group.getStatus()) || !identity.activeOrgIds(assigningOrgId, true)
                    .contains(group.getOwnerOrgId())) {
                    throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
                }
                target.setTargetNameSnapshot(group.getName());
                people = identity.learners(TargetType.USER, repository.members(group.getId()).stream()
                    .map(LearningGroupMember::getUserId).toList(), Set.of(), null);
            }
            default -> throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        repository.save(target, actor.person().id());
        return new Resolved(target, people);
    }

    private void requireAssignCourse(Actor actor, Course course, Long assigningOrgId) {
        access.requireManage(actor, assigningOrgId, actor.person().teamId(), actor.person().id());
        if (!CourseStatus.ACTIVE.equals(course.getLifecycleStatus())) {
            throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
        }
        if (course.getOwnerOrgId().equals(assigningOrgId)) {
            access.requireManage(actor, course);
            return;
        }
        boolean shared = repository.shares(course.getId()).stream().anyMatch(s ->
            ShareStatus.ACTIVE.equals(s.getStatus())
            && s.getCanAssign() && (s.getOrgId().equals(assigningOrgId) || (s.getIncludeDescendants()
                && identity.activeAncestorIds(assigningOrgId).contains(s.getOrgId()))));
        if (!shared) {
            throw new AccessDeniedException("Course assignment not shared");
        }
    }

    private void requireAssignmentManager(Actor actor, CourseAssignment assignment) {
        access.requireManage(actor, assignment.getAssigningOrgId(), null, assignment.getAssignedBy());
    }

    /** Hạn và người nhận của đợt giao theo lộ trình là của từng người; sửa tại đây sẽ ghi đè hạn riêng của họ. */
    private void requireManual(CourseAssignment assignment) {
        if (assignment.getPathId() != null) {
            throw BusinessException.validation("pathId", "MANAGED_BY_PATH",
                "Lượt giao này do lộ trình tạo. Hãy thay đổi trong lộ trình.");
        }
    }

    private void requireActive(CourseAssignment assignment) {
        if (!AssignmentStatus.ACTIVE.equals(assignment.getStatus())) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
    }

    /** Khóa chống trùng của lời nhắc do quản lý bấm: một nghĩa vụ, một ngày (Asia/Ho_Chi_Minh). */
    static String manualReminderKey(AssignmentRecipient recipient, Instant now) {
        return ReminderKey.MANUAL_PREFIX + recipient.getId() + ":" + LearningActivityService.localDate(now);
    }

    /** Tạo lời nhắc ngay cho một người. Bên gọi giữ khóa ghi, đã kiểm quyền và chưa nhắc trong ngày. */
    void remindRecipient(AssignmentRecipient recipient, Instant dueAt, Instant now, String actor) {
        LearningReminder reminder = new LearningReminder();
        reminder.setRecipientId(recipient.getId());
        reminder.setScheduledAt(now);
        reminder.setDueAtSnapshot(dueAt);
        reminder.setChannel(ReminderChannel.IN_APP);
        reminder.setStatus(ReminderStatus.PENDING);
        reminder.setAttemptCount(0);
        reminder.setIdempotencyKey(manualReminderKey(recipient, now));
        repository.save(reminder, actor);
    }

    /** Đổi hạn riêng của một người, giữ hạn của đợt; lời nhắc tự động dời theo như khi đổi lịch cả đợt. */
    void extendRecipient(AssignmentRecipient recipient, CourseAssignment assignment, Instant dueAt, String actor) {
        recipient.setEffectiveDueAt(dueAt);
        repository.save(recipient, actor);
        cancelPendingReminders(recipient.getId(), actor);
        if (Boolean.TRUE.equals(assignment.getReminderEnabled())) {
            createReminder(recipient, assignment.getReminderDaysBefore(), actor);
        }
    }

    // Chỉ thu hồi nghĩa vụ này; không xóa enrollment khi còn nguồn giao khác hoặc tự đăng ký.
    void revokeRecipient(AssignmentRecipient recipient, String reason, String actor) {
        recipient.setStatus(RecipientStatus.REVOKED);
        recipient.setRevokedAt(Instant.now());
        recipient.setRevokeReason(reason);
        repository.save(recipient, actor);
        for (LearningReminder reminder : repository.reminders(recipient.getId())) {
            reminder.setStatus(ReminderStatus.CANCELLED);
            repository.save(reminder, actor);
        }
    }

    // Nhắc đã gửi giữ lịch sử; chỉ nhắc chưa đến lượt bị hủy khi lịch đổi.
    private void cancelPendingReminders(Long recipientId, String actor) {
        for (LearningReminder reminder : repository.reminders(recipientId)) {
            if (ReminderStatus.PENDING.equals(reminder.getStatus())) {
                reminder.setStatus(ReminderStatus.CANCELLED);
                repository.save(reminder, actor);
            }
        }
    }

    private LearningDetails.AssignmentSummary summary(CourseAssignment value, Object[] course,
                                                      Map<Long, List<LearningViews.AssignmentTargetView>> targets,
                                                      Map<Long, Object[]> counts) {
        Object[] count = counts.get(value.getId());
        long people = count == null ? 0 : (Long) count[1];
        long completed = count == null ? 0 : (Long) count[2];
        long overdue = count == null ? 0 : (Long) count[3];
        int percent = people == 0 ? 0 : (int) (completed * 100 / people);
        return new LearningDetails.AssignmentSummary(mapper.view(value), course == null ? null : (String) course[1],
            course == null ? null : (String) course[2], targets.getOrDefault(value.getId(), List.of()), people,
            completed, percent, overdue);
    }

    void requirePublished(Course course, CourseRevision revision) {
        if (!course.getId().equals(revision.getCourseId()) || !RevisionState.PUBLISHED.equals(revision.getState())
            || !CourseStatus.ACTIVE.equals(course.getLifecycleStatus())) {
            throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
        }
        content.requireCatalogAvailable(revision);
    }

    private void createReminder(AssignmentRecipient recipient, int daysBefore, String actor) {
        LearningReminder reminder = new LearningReminder();
        reminder.setRecipientId(recipient.getId());
        Instant scheduled = recipient.getEffectiveDueAt().minus(daysBefore, ChronoUnit.DAYS);
        reminder.setScheduledAt(scheduled.isBefore(recipient.getEffectiveStartAt())
            ? recipient.getEffectiveStartAt() : scheduled);
        reminder.setDueAtSnapshot(recipient.getEffectiveDueAt());
        reminder.setChannel(ReminderChannel.IN_APP);
        reminder.setStatus(ReminderStatus.PENDING);
        reminder.setAttemptCount(0);
        reminder.setIdempotencyKey("recipient:" + recipient.getId() + ":due:" + recipient.getEffectiveDueAt());
        repository.save(reminder, actor);
    }

    private LearningDetails.GroupDetail groupDetail(LearningGroup group) {
        return new LearningDetails.GroupDetail(mapper.view(group), repository.members(group.getId()).stream()
            .map(mapper::view).toList());
    }

    /** Kết quả của thao tác ghi không kèm số liệu email: đọc bảng của email không được làm hỏng việc giao học. */
    private LearningDetails.AssignmentDetail assignmentDetail(CourseAssignment assignment) {
        return assignmentDetail(assignment, null);
    }

    private LearningDetails.AssignmentDetail assignmentDetail(CourseAssignment assignment,
                                                              LearningDetails.EmailSummary emailSummary) {
        return new LearningDetails.AssignmentDetail(mapper.view(assignment),
            repository.targets(assignment.getId()).stream().map(mapper::view).toList(),
            repository.recipients(assignment.getId()).stream().map(mapper::view).toList(),
            repository.sources(assignment.getId()).stream().map(mapper::view).toList(), emailSummary);
    }

    private String hash(LearningRequests.AssignmentRequest request) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(json.writeValueAsString(request).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | JsonProcessingException exception) {
            throw new IllegalStateException("Cannot fingerprint assignment", exception);
        }
    }
}
