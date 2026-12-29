package vn.com.coreacademy.learning.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.common.dto.PageResponse;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.web.PageQuery;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Actor;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.FollowUpResult;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.StopKind;
import vn.com.coreacademy.learning.constants.LearningLimits;
import vn.com.coreacademy.learning.dto.CourseFollowUp;
import vn.com.coreacademy.learning.dto.CourseFollowUp.ExtendLearner;
import vn.com.coreacademy.learning.dto.CourseFollowUp.PersonResult;
import vn.com.coreacademy.learning.email.EmailReminderReport;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseAssignment;
import vn.com.coreacademy.learning.entity.CourseEnrollment;
import vn.com.coreacademy.learning.entity.CourseRevision;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningRepository;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository.LearnerFilter;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository.LearnerRow;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository.Obligation;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository.RevisionRow;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository.StopRow;

/**
 * Trang theo dõi của một khóa. Quyền xét theo khóa, không theo đơn vị của học viên: ai quản lý khóa thì thấy và nhắc
 * được mọi người đang học khóa đó, kể cả người của đơn vị được chia sẻ. Vì vậy rộng hơn báo cáo đào tạo.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class CourseFollowUpService {
    private static final String RECIPIENT = "assignment_recipient";

    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;
    private final LearningRepository repository;
    private final CourseFollowUpRepository followUp;
    private final LearningInstructorFeedbackService feedback;
    private final LearningAssignmentService assignments;
    private final LearningWriteLock lock;
    private final IdentityAuditService audit;
    private final EmailReminderReport emailReport;

    public CourseFollowUp.Overview overview(Long courseId) {
        Course course = managedCourse(access.actor(), courseId);
        CourseRevision published = published(course);
        CourseRevision shown = published != null ? published
            : repository.revisions(courseId).stream().findFirst().orElse(null);
        Instant now = Instant.now();

        List<CourseFollowUp.Team> teams = identity.teamNames(followUp.teamIds(courseId)).entrySet().stream()
            .map(entry -> new CourseFollowUp.Team(entry.getKey(), entry.getValue()))
            .sorted((a, b) -> a.name().compareToIgnoreCase(b.name())).toList();
        return new CourseFollowUp.Overview(now, courseId, course.getCode(), shown == null ? null : shown.getTitle(),
            published == null ? null : published.getId(), published == null ? null : published.getRevisionNo(),
            open(course), LearningLimits.FOLLOW_UP_IDLE_DAYS, followUp.counts(courseId, idleSince(now)),
            feedback.summary(courseId).newCount(), teams);
    }

    public PageResponse<CourseFollowUp.Learner> learners(Long courseId, LearnerFilter filter, int page, int size,
                                                         String sort) {
        Actor actor = access.actor();
        Course course = managedCourse(actor, courseId);
        Instant now = Instant.now();
        Page<LearnerRow> rows = followUp.learners(courseId, filter, idleSince(now),
            nullsLast(PageQuery.of(page, size, sort, CourseFollowUpRepository.SORTS)));

        Map<Long, String> orgs = identity.orgNames(ids(rows, LearnerRow::orgId));
        Map<Long, String> teams = identity.teamNames(ids(rows, LearnerRow::teamId));
        Map<Long, List<Obligation>> obligations = obligations(ids(rows, LearnerRow::id));
        Set<String> reminded = remindedToday(obligations.values().stream().flatMap(List::stream).toList(), now);
        boolean open = open(course);
        return PageResponse.from(rows.map(row -> {
            var duties = new FollowUpObligations(obligations.getOrDefault(row.id(), List.of()), now);
            boolean completed = ProgressStatus.COMPLETED.equals(row.status());
            return new CourseFollowUp.Learner(row.userId(), row.fullName(), orgs.get(row.orgId()),
                teams.get(row.teamId()), row.revisionId(), row.revisionNo(),
                !row.revisionId().equals(course.getPublishedRevisionId()), row.state(), row.status(),
                row.progressPercent(), row.dueAt(), row.opensAt(), row.lastActivityAt(),
                open ? remindBlock(duties, completed, reminded, now) : FollowUpResult.NOT_ALLOWED,
                open ? extendBlock(actor, duties, completed) : FollowUpResult.NOT_ALLOWED);
        }));
    }

    /** revisionId bỏ trống là phiên bản đã xuất bản; không cộng các phiên bản vì bài không nối được với nhau. */
    public CourseFollowUp.LessonStops lessons(Long courseId, Long revisionId) {
        Course course = managedCourse(access.actor(), courseId);
        Long shownId = revisionId == null ? course.getPublishedRevisionId() : revisionId;
        Instant now = Instant.now();
        if (shownId == null) {
            return new CourseFollowUp.LessonStops(now, null, null, List.of(), List.of(), null, 0);
        }
        CourseRevision shown = repository.require(CourseRevision.class, shownId);
        if (!courseId.equals(shown.getCourseId())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }

        long startedAt = System.nanoTime();
        List<StopRow> stops = followUp.stops(courseId, shownId, idleSince(now));
        log.info("Course follow-up lessons courseId={} stopsQueryMs={}", courseId,
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
        Map<Long, Map<String, Long>> byLesson = stops.stream().filter(row -> row.lessonId() != null)
            .collect(Collectors.groupingBy(StopRow::lessonId, Collectors.toMap(StopRow::kind, StopRow::people)));
        List<CourseFollowUp.LessonStop> lessons = followUp.lessons(courseId, shownId).stream().map(row -> {
            Map<String, Long> kinds = byLesson.getOrDefault(row.lessonId(), Map.of());
            long opened = kinds.getOrDefault(StopKind.OPENED, 0L);
            long notOpened = kinds.getOrDefault(StopKind.NOT_OPENED, 0L);
            long failed = kinds.getOrDefault(StopKind.FAILED, 0L);
            return new CourseFollowUp.LessonStop(row.lessonId(), row.title(), row.chapterTitle(), row.lessonType(),
                Boolean.TRUE.equals(row.required()), opened + notOpened + failed, opened, notOpened, failed,
                row.completed());
        }).toList();
        boolean exam = repository.finalQuizIds(List.of(shownId)).containsKey(shownId);
        return new CourseFollowUp.LessonStops(now, shownId, shown.getRevisionNo(),
            revisions(course, now), lessons, exam ? people(stops, StopKind.FINAL_EXAM) : null,
            people(stops, StopKind.UNKNOWN));
    }

    /**
     * Nhắc từng người được chọn, mỗi người một kết quả. Dùng chung khóa chống trùng với "Nhắc học" của Giao học nên một
     * nghĩa vụ được nhắc tối đa một lần mỗi ngày (Asia/Ho_Chi_Minh), bấm ở màn nào cũng vậy.
     */
    @Transactional
    public CourseFollowUp.RemindResult remind(Long courseId, CourseFollowUp.RemindRequest request) {
        Actor actor = access.actor();
        lock.acquire();
        requireOpen(managedCourse(actor, courseId));
        Instant now = Instant.now();
        Set<String> userIds = new LinkedHashSet<>(request.userIds());
        Map<String, CourseEnrollment> enrollments = enrollments(courseId, userIds);
        Map<Long, List<Obligation>> obligations = obligations(enrollmentIds(enrollments));
        Set<String> reminded = remindedToday(obligations.values().stream().flatMap(List::stream).toList(), now);

        Map<String, String> codes = new LinkedHashMap<>();
        for (String userId : userIds) {
            CourseEnrollment enrollment = enrollments.get(userId);
            if (enrollment == null) {
                codes.put(userId, FollowUpResult.NOT_A_LEARNER);
                continue;
            }
            var duties = new FollowUpObligations(obligations.getOrDefault(enrollment.getId(), List.of()), now);
            String block = remindBlock(duties, completed(enrollment), reminded, now);
            if (block == null) {
                Obligation target = duties.toRemind().orElseThrow();
                assignments.remindRecipient(target.recipient(), FollowUpObligations.due(target), now,
                    actor.person().id());
                audit.record(actor.person().id(), AuditAction.ASSIGNMENT_REMINDED, RECIPIENT,
                    target.recipient().getId().toString(), target.assignment().getAssigningOrgId(),
                    Map.of("courseId", courseId, "userId", userId));
            }
            codes.put(userId, block == null ? FollowUpResult.DONE : block);
        }
        repository.flush();
        report("remind", courseId, codes);
        var emails = emailReport.reminded(done(codes));
        return new CourseFollowUp.RemindResult(results(codes), emails.emailExpected(), emails.withoutEmail());
    }

    /**
     * Gia hạn từng người được chọn. Hạn hiển thị là hạn sớm nhất nên mọi nghĩa vụ sớm hơn hạn mới đều được dời; chỉ cần
     * một nghĩa vụ không được phép đổi thì người đó giữ nguyên toàn bộ. Hạn của cả đợt và của người khác không đổi.
     */
    @Transactional
    public CourseFollowUp.ExtendResult extend(Long courseId, CourseFollowUp.ExtendRequest request) {
        Actor actor = access.actor();
        lock.acquire();
        requireOpen(managedCourse(actor, courseId));
        Instant now = Instant.now();
        if (!request.dueAt().isAfter(now)) {
            throw BusinessException.validation("dueAt", "OUT_OF_RANGE", "Hạn mới phải sau thời điểm hiện tại.");
        }
        Map<String, ExtendLearner> chosen = new LinkedHashMap<>();
        request.learners().forEach(learner -> chosen.putIfAbsent(learner.userId(), learner));
        Map<String, CourseEnrollment> enrollments = enrollments(courseId, chosen.keySet());
        Map<Long, List<Obligation>> obligations = obligations(enrollmentIds(enrollments));

        Map<String, String> codes = new LinkedHashMap<>();
        for (ExtendLearner learner : chosen.values()) {
            CourseEnrollment enrollment = enrollments.get(learner.userId());
            if (enrollment == null) {
                codes.put(learner.userId(), FollowUpResult.NOT_A_LEARNER);
                continue;
            }
            var duties = new FollowUpObligations(obligations.getOrDefault(enrollment.getId(), List.of()), now);
            String block = extendBlock(actor, duties, completed(enrollment), learner.shownDueAt(), request.dueAt());
            if (block == null) {
                for (Obligation duty : duties.dueBefore(request.dueAt())) {
                    extend(actor, courseId, duty, request.dueAt(), request.reason().strip());
                }
            }
            codes.put(learner.userId(), block == null ? FollowUpResult.DONE : block);
        }
        repository.flush();
        report("extend", courseId, codes);
        return new CourseFollowUp.ExtendResult(results(codes));
    }

    private void extend(Actor actor, Long courseId, Obligation duty, Instant dueAt, String reason) {
        Map<String, Object> changes = new HashMap<>();
        changes.put("courseId", courseId);
        changes.put("userId", duty.recipient().getUserId());
        changes.put("fromDueAt", FollowUpObligations.due(duty).toString());
        changes.put("toDueAt", dueAt.toString());
        changes.put("reason", reason);
        assignments.extendRecipient(duty.recipient(), duty.assignment(), dueAt, actor.person().id());
        audit.record(actor.person().id(), AuditAction.DUE_DATE_EXTENDED, RECIPIENT,
            duty.recipient().getId().toString(), duty.assignment().getAssigningOrgId(), changes);
    }

    private static String remindBlock(FollowUpObligations duties, boolean completed, Set<String> reminded,
                                      Instant now) {
        if (completed) {
            return FollowUpResult.COMPLETED;
        }
        if (duties.currentDue().isEmpty()) {
            return duties.withoutDue();
        }
        Obligation target = duties.toRemind().orElse(null);
        if (target == null) {
            return FollowUpResult.MANAGED_BY_PATH;
        }
        return reminded.contains(LearningAssignmentService.manualReminderKey(target.recipient(), now))
            ? FollowUpResult.ALREADY_REMINDED_TODAY : null;
    }

    /** Điều biết được trước khi có hạn mới: chỉ xét các nghĩa vụ đang tạo ra hạn hiển thị. */
    private String extendBlock(Actor actor, FollowUpObligations duties, boolean completed) {
        if (completed) {
            return FollowUpResult.COMPLETED;
        }
        Instant due = duties.currentDue().orElse(null);
        return due == null ? duties.withoutDue() : changeBlock(actor, duties.dueBefore(due.plusMillis(1)));
    }

    private String extendBlock(Actor actor, FollowUpObligations duties, boolean completed, Instant shownDueAt,
                               Instant dueAt) {
        if (completed) {
            return FollowUpResult.COMPLETED;
        }
        Instant due = duties.currentDue().orElse(null);
        if (due == null) {
            return duties.withoutDue();
        }
        if (shownDueAt == null || shownDueAt.toEpochMilli() != due.toEpochMilli()) {
            return FollowUpResult.CHANGED;
        }
        return dueAt.isAfter(due) ? changeBlock(actor, duties.dueBefore(dueAt)) : FollowUpResult.NOT_LATER;
    }

    /**
     * Người tự giao thì gia hạn được dù phạm vi chỉ là nhóm: quyền sửa cả đợt giao xét theo đơn vị nên từ chối giảng viên
     * của nhóm ngay trên đợt họ tạo. Hạn do người khác đặt vẫn theo quyền sửa đợt giao.
     */
    private String changeBlock(Actor actor, List<Obligation> duties) {
        if (duties.stream().anyMatch(FollowUpObligations::ofPath)) {
            return FollowUpResult.MANAGED_BY_PATH;
        }
        boolean allowed = duties.stream().map(Obligation::assignment).allMatch(assignment ->
            actor.person().id().equals(assignment.getAssignedBy()) || canManage(actor, assignment));
        return allowed ? null : FollowUpResult.NOT_ALLOWED;
    }

    private boolean canManage(Actor actor, CourseAssignment assignment) {
        return access.canManage(actor, assignment.getAssigningOrgId(), null, assignment.getAssignedBy());
    }

    private Course managedCourse(Actor actor, Long courseId) {
        Course course = repository.require(Course.class, courseId);
        access.requireManage(actor, course);
        return course;
    }

    private CourseRevision published(Course course) {
        return course.getPublishedRevisionId() == null ? null
            : repository.require(CourseRevision.class, course.getPublishedRevisionId());
    }

    private static boolean open(Course course) {
        return CourseStatus.ACTIVE.equals(course.getLifecycleStatus()) && course.getPublishedRevisionId() != null;
    }

    private static void requireOpen(Course course) {
        if (!open(course)) {
            throw new BusinessException(LearningResponseCode.NOT_AVAILABLE);
        }
    }

    private List<CourseFollowUp.Revision> revisions(Course course, Instant now) {
        List<CourseFollowUp.Revision> result = new ArrayList<>();
        for (RevisionRow row : followUp.revisions(course.getId(), idleSince(now))) {
            result.add(new CourseFollowUp.Revision(row.id(), row.revisionNo(),
                row.id().equals(course.getPublishedRevisionId()), row.inProgress(), row.stopped()));
        }
        CourseRevision published = published(course);
        if (published != null && result.stream().noneMatch(CourseFollowUp.Revision::published)) {
            result.add(0, new CourseFollowUp.Revision(published.getId(), published.getRevisionNo(), true, 0, 0));
        }
        return result;
    }

    private Map<String, CourseEnrollment> enrollments(Long courseId, Set<String> userIds) {
        return followUp.currentEnrollments(courseId, userIds).stream()
            .collect(Collectors.toMap(CourseEnrollment::getUserId, enrollment -> enrollment));
    }

    private static Set<Long> enrollmentIds(Map<String, CourseEnrollment> enrollments) {
        return enrollments.values().stream().map(CourseEnrollment::getId).collect(Collectors.toSet());
    }

    private Map<Long, List<Obligation>> obligations(Set<Long> enrollmentIds) {
        return followUp.obligations(enrollmentIds).stream()
            .collect(Collectors.groupingBy(obligation -> obligation.recipient().getEnrollmentId()));
    }

    private Set<String> remindedToday(List<Obligation> obligations, Instant now) {
        Set<String> keys = obligations.stream()
            .map(obligation -> LearningAssignmentService.manualReminderKey(obligation.recipient(), now))
            .collect(Collectors.toSet());
        return keys.isEmpty() ? Set.of() : Set.copyOf(repository.existingReminderKeys(keys));
    }

    private List<PersonResult> results(Map<String, String> codes) {
        Map<String, String> names = identity.fullNames(codes.keySet());
        return codes.entrySet().stream()
            .map(entry -> new PersonResult(entry.getKey(), names.get(entry.getKey()), entry.getValue())).toList();
    }

    private static List<String> done(Map<String, String> codes) {
        return codes.entrySet().stream().filter(entry -> FollowUpResult.DONE.equals(entry.getValue()))
            .map(Map.Entry::getKey).toList();
    }

    private static void report(String action, Long courseId, Map<String, String> codes) {
        log.info("Course follow-up {} courseId={} results={}", action, courseId,
            codes.values().stream().collect(Collectors.groupingBy(code -> code, Collectors.counting())));
    }

    private static boolean completed(CourseEnrollment enrollment) {
        return ProgressStatus.COMPLETED.equals(enrollment.getStatus());
    }

    private static long people(List<StopRow> stops, String kind) {
        return stops.stream().filter(row -> kind.equals(row.kind())).mapToLong(StopRow::people).sum();
    }

    private static Instant idleSince(Instant now) {
        return now.minus(Duration.ofDays(LearningLimits.FOLLOW_UP_IDLE_DAYS));
    }

    /** Người không có hạn hoặc chưa học luôn ở cuối, dù xếp chiều nào. */
    private static Pageable nullsLast(PageRequest page) {
        return page.withSort(Sort.by(page.getSort().stream().map(Sort.Order::nullsLast).toList()));
    }

    private static Set<Long> ids(Page<LearnerRow> rows, Function<LearnerRow, Long> id) {
        return rows.stream().map(id).filter(Objects::nonNull).collect(Collectors.toSet());
    }
}
