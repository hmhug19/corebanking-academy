package vn.com.coreacademy.learning.repository.custom;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.common.persistence.NativeSearchQuery;
import vn.com.coreacademy.learning.constants.LearningCodes.AssignmentStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.FollowUpFilter;
import vn.com.coreacademy.learning.constants.LearningCodes.FollowUpState;
import vn.com.coreacademy.learning.constants.LearningCodes.LessonType;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RecipientStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.StopKind;
import vn.com.coreacademy.learning.dto.CourseFollowUp;
import vn.com.coreacademy.learning.dto.LearningReportFilter;
import vn.com.coreacademy.learning.entity.AssignmentRecipient;
import vn.com.coreacademy.learning.entity.CourseAssessment;
import vn.com.coreacademy.learning.entity.CourseAssignment;
import vn.com.coreacademy.learning.entity.CourseEnrollment;
import vn.com.coreacademy.learning.repository.custom.LearningAnalyticsRepository.Criteria;
import vn.com.coreacademy.learning.repository.custom.LearningAnalyticsRepository.Source;
import vn.com.coreacademy.learning.service.LearningAssessmentAccess.ReportScope;

/**
 * Số liệu theo dõi một khóa. Lần học hiện hành, hạn và quá hạn lấy từ nguồn của báo cáo đào tạo; ở đây chỉ thêm hoạt
 * động gần nhất, trạng thái và bài đang đứng. Bên gọi đã kiểm quyền quản lý khóa.
 */
@Repository
@RequiredArgsConstructor
public class CourseFollowUpRepository {
    public static final Set<String> SORTS = Set.of("id", "dueAt", "lastActivityAt", "progressPercent");
    private static final Map<String, String> ORDER_COLUMNS = Map.of("id", "y.id", "dueAt", "y.due_at",
        "lastActivityAt", "y.last_activity_at", "progressPercent", "y.progress_percent");

    /**
     * Làm bài kiểm tra hoặc Nhập vai mà chưa đạt không chạm vào last_access_at của lần học, nên phải tính riêng; nếu
     * không, người vừa thi hôm qua bị coi là không hoạt động. Hạn chưa hiệu lực chỉ dùng để nhận ra "chưa mở".
     */
    private static final String STATE_JOINS = """
        join learning_hub.course_enrollments e2 on e2.enrollment_id = x.id
        join learning_hub.course_revisions r2 on r2.revision_id = x.revision_id
        left join learning_hub.users u on u.user_id = x.user_id
        cross join lateral (
            select greatest(x.started_at, x.last_access_at,
                (select max(coalesce(qa.submitted_at, qa.started_at)) from learning_hub.quiz_attempts qa
                 where qa.enrollment_id = x.id),
                (select max(greatest(ra.first_answered_at, ra.solved_at)) from learning_hub.roleplay_answers ra
                 where ra.enrollment_id = x.id)) as last_activity_at
        ) act
        cross join lateral (
            select min(ar.effective_start_at) as opens_at
            from learning_hub.assignment_recipients ar
            join learning_hub.course_assignments a on a.assignment_id = ar.assignment_id
            where ar.enrollment_id = x.id and ar.status = :recipientActive and a.status = :assignmentActive
              and ar.effective_start_at > current_timestamp and not x.assigned and e2.self_enrolled_at is null
        ) up
        cross join lateral (
            select x.status = :inProgress
                   and coalesce(act.last_activity_at, x.enrolled_at) <= :idleSince as idle
        ) idl
        cross join lateral (
            select case when x.status = :completed then :stateCompleted
                        when x.overdue then :stateOverdue
                        when idl.idle then :stateSlow
                        when x.status = :notStarted and up.opens_at is not null then :stateNotOpen
                        when x.status = :notStarted then :stateNotStarted
                        else :stateInProgress end as state
        ) st
        """;

    /**
     * Bài đang đứng: bài mở gần nhất nếu chưa xong, rồi bài bắt buộc chưa xong kế tiếp theo thứ tự khóa, rồi bài bắt
     * buộc chưa xong đầu tiên. Không còn bài nào mà thiếu bài kiểm tra cuối khóa thì đứng ở đó.
     */
    private static final String STOP_JOINS = """
        left join learning_hub.course_lessons ll on ll.lesson_id = e2.last_lesson_id
        left join learning_hub.course_chapters lch on lch.chapter_id = ll.chapter_id
        left join lateral (
            select l.lesson_id,
                   case when l.lesson_type = :quizLesson and exists (
                            select 1 from learning_hub.quiz_attempts qa
                            where qa.enrollment_id = x.id and qa.quiz_id = l.quiz_id
                              and qa.status in ('SUBMITTED', 'AUTO_SUBMITTED')) then :kindFailed
                        when lp.lesson_progress_id is not null or l.lesson_id = e2.last_lesson_id then :kindOpened
                        else :kindNotOpened end as kind
            from learning_hub.course_chapters ch
            join learning_hub.course_lessons l on l.chapter_id = ch.chapter_id
            left join learning_hub.lesson_progress lp on lp.enrollment_id = x.id and lp.lesson_id = l.lesson_id
            where ch.revision_id = x.revision_id and coalesce(lp.progress_percent, 0) < 100
              and (l.is_required or l.lesson_id = e2.last_lesson_id)
            order by case when l.lesson_id = e2.last_lesson_id then 0
                          when (ch.sort_no, l.sort_no, l.lesson_id) > (lch.sort_no, ll.sort_no, ll.lesson_id) then 1
                          else 2 end,
                     ch.sort_no, l.sort_no, l.lesson_id
            limit 1
        ) stand on idl.idle
        cross join lateral (
            select case when stand.lesson_id is not null then stand.kind
                        when (exists (select 1 from learning_hub.course_assessments ca
                                      where ca.revision_id = x.revision_id and ca.placement = :placementFinal)
                              or exists (select 1 from learning_hub.course_completion_rules cr
                                         where cr.revision_id = x.revision_id and cr.final_quiz_id is not null))
                             and exists (select 1 from learning_hub.course_chapters rch
                                         join learning_hub.course_lessons rl on rl.chapter_id = rch.chapter_id
                                         where rch.revision_id = x.revision_id and rl.is_required)
                            then :kindFinalExam
                        else :kindUnknown end as kind
        ) stop
        """;

    private final EntityManager entityManager;
    private final LearningAnalyticsRepository analytics;

    /** stoppedLessonId và stoppedAtFinalExam chọn đúng những người mà bảng bài học đã đếm. */
    public record LearnerFilter(String state, String q, Long teamId, Long revisionId, Long stoppedLessonId,
                                boolean stoppedAtFinalExam) {
    }

    public record LearnerRow(Long id, String userId, String fullName, Long orgId, Long teamId, Long revisionId,
                             Integer revisionNo, String state, String status, BigDecimal progressPercent,
                             Instant dueAt, Instant opensAt, Instant lastActivityAt) {
    }

    public record RevisionRow(Long id, Integer revisionNo, Long inProgress, Long stopped) {
    }

    public record StopRow(Long lessonId, String kind, Long people) {
    }

    public record LessonRow(Long lessonId, String title, String chapterTitle, String lessonType, Boolean required,
                            Long completed) {
    }

    /** Một nghĩa vụ còn hiệu lực cùng đợt giao của nó. */
    public record Obligation(AssignmentRecipient recipient, CourseAssignment assignment) {
    }

    public CourseFollowUp.Counts counts(Long courseId, Instant idleSince) {
        Source source = source(courseId, STATE_JOINS, List.of());
        return (CourseFollowUp.Counts) bindState(source, entityManager.createNativeQuery("""
            select count(*),
                   count(*) filter (where x.status = :notStarted and st.state <> :stateNotOpen),
                   count(*) filter (where st.state = :stateNotOpen),
                   count(*) filter (where st.state = :stateSlow),
                   count(*) filter (where x.overdue),
                   count(*) filter (where x.status = :completed),
                   coalesce(round(avg(x.progress_percent), 2), 0)
            """ + source.sql(), CourseFollowUp.Counts.class), idleSince).getSingleResult();
    }

    public List<Long> teamIds(Long courseId) {
        Source source = source(courseId, "", List.of("x.team_id is not null"));
        return source.bind(entityManager.createNativeQuery("select distinct x.team_id " + source.sql(), Long.class))
            .getResultList().stream().map(Long.class::cast).toList();
    }

    public Page<LearnerRow> learners(Long courseId, LearnerFilter filter, Instant idleSince, Pageable page) {
        List<String> conditions = new ArrayList<>();
        if (filter.state() != null) {
            conditions.add(switch (filter.state()) {
                case FollowUpFilter.ATTENTION -> "st.state in (:stateOverdue, :stateSlow, :stateNotStarted)";
                case FollowUpState.OVERDUE -> "x.overdue";
                case FollowUpState.NOT_STARTED -> "x.status = :notStarted and st.state <> :stateNotOpen";
                case FollowUpState.SLOW -> "st.state = :stateSlow";
                default -> "x.status = :completed";
            });
        }
        String term = NativeSearchQuery.containsPattern(filter.q());
        if (term != null) {
            conditions.add("(lower(x.user_id) like :term escape '!' or lower(u.user_name) like :term escape '!' "
                + "or lower(u.full_name) like :term escape '!')");
        }
        if (filter.teamId() != null) {
            conditions.add("x.team_id = :teamFilter");
        }
        if (filter.revisionId() != null) {
            conditions.add("x.revision_id = :revisionFilter");
        }
        boolean stopped = filter.stoppedLessonId() != null || filter.stoppedAtFinalExam();
        if (filter.stoppedLessonId() != null) {
            conditions.add("idl.idle and stand.lesson_id = :lessonFilter");
        }
        if (filter.stoppedAtFinalExam()) {
            conditions.add("idl.idle and stop.kind = :kindFinalExam");
        }

        Source source = source(courseId, STATE_JOINS + (stopped ? STOP_JOINS : ""), conditions);
        NativeSearchQuery sql = new NativeSearchQuery("""
            from (select x.id, x.user_id, u.full_name, x.org_id, x.team_id, x.revision_id, r2.revision_no, st.state,
                         x.status, x.progress_percent, x.due_at, up.opens_at, act.last_activity_at
            """ + source.sql() + ") y\n");
        source.params().forEach(sql::bind);
        stateParameters(idleSince).forEach(sql::bind);
        if (stopped) {
            stopParameters().forEach(sql::bind);
        }
        bind(sql, "term", term);
        bind(sql, "teamFilter", filter.teamId());
        bind(sql, "revisionFilter", filter.revisionId());
        bind(sql, "lessonFilter", filter.stoppedLessonId());
        return sql.page(entityManager, "select y.*\n", LearnerRow.class, page, ORDER_COLUMNS);
    }

    /** Mọi phiên bản còn người đang học; phiên bản không có ai không xuất hiện. */
    @SuppressWarnings("unchecked")
    public List<RevisionRow> revisions(Long courseId, Instant idleSince) {
        Source source = source(courseId, STATE_JOINS, List.of("x.status = :inProgress"));
        return bindState(source, entityManager.createNativeQuery("""
            select x.revision_id, r2.revision_no, count(*), count(*) filter (where idl.idle)
            """ + source.sql() + " group by x.revision_id, r2.revision_no order by r2.revision_no desc",
            RevisionRow.class), idleSince).getResultList();
    }

    /** Người đang dừng của một phiên bản theo bài và cách dừng; mỗi người đúng một dòng. */
    @SuppressWarnings("unchecked")
    public List<StopRow> stops(Long courseId, Long revisionId, Instant idleSince) {
        Source source = source(courseId, STATE_JOINS + STOP_JOINS,
            List.of("idl.idle", "x.revision_id = :revisionFilter"));
        Query query = bindState(source, entityManager.createNativeQuery(
            "select stand.lesson_id, stop.kind, count(*) " + source.sql() + " group by stand.lesson_id, stop.kind",
            StopRow.class), idleSince).setParameter("revisionFilter", revisionId);
        stopParameters().forEach(query::setParameter);
        return query.getResultList();
    }

    /** Bài của một phiên bản theo thứ tự học, kèm số người của lần học hiện hành đã xong bài. */
    @SuppressWarnings("unchecked")
    public List<LessonRow> lessons(Long courseId, Long revisionId) {
        Source source = source(courseId, """
            join learning_hub.lesson_progress lp on lp.enrollment_id = x.id and lp.progress_percent >= 100
            """, List.of("x.revision_id = :revisionFilter"));
        return source.bind(entityManager.createNativeQuery("""
            with done as (
                select lp.lesson_id, count(*) as people
            """ + source.sql() + """
             group by lp.lesson_id
            )
            select l.lesson_id, l.title, ch.title as chapter_title, l.lesson_type, l.is_required,
                   coalesce(done.people, 0)
            from learning_hub.course_chapters ch
            join learning_hub.course_lessons l on l.chapter_id = ch.chapter_id
            left join done on done.lesson_id = l.lesson_id
            where ch.revision_id = :revisionFilter
            order by ch.sort_no, l.sort_no, l.lesson_id
            """, LessonRow.class)).setParameter("revisionFilter", revisionId).getResultList();
    }

    /** Lần học hiện hành (chu kỳ cao nhất chưa rút) của những người được chọn. */
    public List<CourseEnrollment> currentEnrollments(Long courseId, Set<String> userIds) {
        return entityManager.createQuery("""
            select e
            from CourseEnrollment e
            where e.courseId = :course
            and e.userId in :users
            and e.status <> :withdrawn
            and not exists (
                select 1 from CourseEnrollment newer
                where newer.courseId = e.courseId and newer.userId = e.userId
                and newer.status <> :withdrawn and newer.cycleNo > e.cycleNo)
            """, CourseEnrollment.class).setParameter("course", courseId).setParameter("users", userIds)
            .setParameter("withdrawn", ProgressStatus.WITHDRAWN).getResultList();
    }

    /** Nghĩa vụ còn hiệu lực, kể cả chưa đến ngày mở. */
    public List<Obligation> obligations(Set<Long> enrollmentIds) {
        if (enrollmentIds.isEmpty()) {
            return List.of();
        }
        return entityManager.createQuery("""
            select r, a
            from AssignmentRecipient r, CourseAssignment a
            where r.assignmentId = a.id
            and r.enrollmentId in :ids
            and r.status = :recipientStatus
            and a.status = :assignmentStatus
            order by r.id
            """, Object[].class).setParameter("ids", enrollmentIds)
            .setParameter("recipientStatus", RecipientStatus.ACTIVE)
            .setParameter("assignmentStatus", AssignmentStatus.ACTIVE).getResultList().stream()
            .map(row -> new Obligation((AssignmentRecipient) row[0], (CourseAssignment) row[1])).toList();
    }

    private Source source(Long courseId, String joins, List<String> conditions) {
        LearningReportFilter filter = new LearningReportFilter(null, null, null, null, courseId, null, null, null,
            null, null, null);
        return analytics.source(new Criteria(filter, new ReportScope(true, Set.of(), Set.of()), Set.of(), null, null,
            Set.of(), null), joins, conditions);
    }

    private static Query bindState(Source source, Query query, Instant idleSince) {
        source.bind(query);
        stateParameters(idleSince).forEach(query::setParameter);
        return query;
    }

    private static Map<String, Object> stateParameters(Instant idleSince) {
        return Map.of("inProgress", ProgressStatus.IN_PROGRESS, "notStarted", ProgressStatus.NOT_STARTED,
            "idleSince", idleSince, "stateCompleted", FollowUpState.COMPLETED,
            "stateOverdue", FollowUpState.OVERDUE, "stateSlow", FollowUpState.SLOW,
            "stateNotOpen", FollowUpState.NOT_OPEN, "stateNotStarted", FollowUpState.NOT_STARTED,
            "stateInProgress", FollowUpState.IN_PROGRESS);
    }

    private static Map<String, Object> stopParameters() {
        return Map.of("quizLesson", LessonType.QUIZ, "placementFinal", CourseAssessment.PLACEMENT_FINAL,
            "kindFailed", StopKind.FAILED, "kindOpened", StopKind.OPENED, "kindNotOpened", StopKind.NOT_OPENED,
            "kindFinalExam", StopKind.FINAL_EXAM, "kindUnknown", StopKind.UNKNOWN);
    }

    private static void bind(NativeSearchQuery sql, String name, Object value) {
        if (value != null) {
            sql.bind(name, value);
        }
    }
}
