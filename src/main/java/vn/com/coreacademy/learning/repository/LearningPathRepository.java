package vn.com.coreacademy.learning.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.constants.LearningCodes.AssignmentStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CatalogStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RecipientStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionState;
import vn.com.coreacademy.learning.constants.LearningCodes.ShareStatus;
import vn.com.coreacademy.learning.entity.LearningPathMember;

/** Đọc lộ trình học mà một học viên thấy và dữ kiện về từng khóa của người đó; quy tắc nằm ở LearningPathService. */
@Repository
@RequiredArgsConstructor
public class LearningPathRepository {
    /** Người đã rời nhóm hoặc bị thu hồi chỉ còn xem lộ trình để tham khảo, như người có mặt từ trước. */
    public static final Set<String> OWN_STATES = Set.of(PathMemberState.ACTIVE, PathMemberState.COMPLETED);

    private final EntityManager entityManager;

    /** own: người này đang theo hoặc đã xong lộ trình của nhóm; completed: đã xong, lấy từ trạng thái thành viên. */
    public record PathRow(Long pathId, String name, String description, String audience, boolean own,
                          boolean completed) {
    }

    /** openedAt, dueAt, completedAt chỉ có ở chặng đã mở trong lộ trình của chính người này. */
    public record StageRow(Long stageId, Long pathId, String name, String description, Integer dueDays,
                           Instant openedAt, Instant dueAt, Instant completedAt) {
    }

    /**
     * Dữ kiện của một khóa trong lộ trình với một học viên.
     *
     * @param enrollmentId lần học hiện hành (chu kỳ lớn nhất chưa thu hồi); null khi chưa có
     * @param completedOnce từng hoàn thành ở bất kỳ chu kỳ hoặc phiên bản nào
     * @param courseAvailable khóa hoạt động và danh mục của bản học viên sẽ học còn xuất bản
     * @param discoverable khóa của đơn vị học viên hoặc đang được chia sẻ cho đơn vị đó
     * @param selfEnrollAllowed học viên tự học được theo nguồn khóa (đơn vị sở hữu hoặc chia sẻ cho tự đăng ký)
     * @param optional yêu cầu mặc định của bản xuất bản là tự chọn
     */
    public record CourseRow(Long stageId, Long courseId, String title, boolean required, Long enrollmentId,
                            String status, BigDecimal progressPercent, boolean completedOnce, Instant completedAt,
                            boolean selfEnrolled, boolean assignedNow, boolean assignedLater,
                            boolean courseAvailable, boolean discoverable, boolean selfEnrollAllowed,
                            boolean optional) {
    }

    /** Lúc mở, hạn và lúc xong của một chặng với một thành viên. */
    public record OpenedStage(Long pathMemberId, Long stageId, Instant openedAt, Instant dueAt, Instant completedAt) {
    }

    public record RequiredCourse(Long stageId, Long courseId) {
    }

    /** Một người từng hoàn thành một khóa ở bất kỳ chu kỳ hoặc phiên bản nào. */
    public record CompletedCourse(String userId, Long courseId) {
    }

    /** Lộ trình đang dùng của đơn vị, và lộ trình đã ngừng mà người này đang theo hoặc đã xong. */
    public List<PathRow> visible(Long orgId, String userId) {
        return rows(entityManager.createNativeQuery("""
            select p.path_id, p.name, p.description, p.audience, coalesce(m.state in (:own), false),
                   coalesce(m.state = :completed, false)
            from learning_hub.learning_paths p
            left join learning_hub.learning_path_members m on m.path_id = p.path_id and m.user_id = :user
            where p.owner_org_id = :org
              and (p.status = :published or (p.status = :archived and m.state in (:own)))
            order by p.name, p.path_id
            """, PathRow.class)
            .setParameter("org", orgId)
            .setParameter("user", userId)
            .setParameter("published", PathStatus.PUBLISHED)
            .setParameter("archived", PathStatus.ARCHIVED)
            .setParameter("completed", PathMemberState.COMPLETED)
            .setParameter("own", OWN_STATES));
    }

    public List<StageRow> stages(Collection<Long> pathIds, String userId) {
        return rows(entityManager.createNativeQuery("""
            select st.stage_id, st.path_id, st.name, st.description, st.due_days, sp.opened_at, sp.due_at,
                   sp.completed_at
            from learning_hub.learning_path_stages st
            left join learning_hub.learning_path_members m
                on m.path_id = st.path_id and m.user_id = :user and m.state in (:own)
            left join learning_hub.learning_path_stage_progress sp
                on sp.path_member_id = m.path_member_id and sp.stage_id = st.stage_id
            where st.path_id in (:paths)
            order by st.path_id, st.sort_no
            """, StageRow.class)
            .setParameter("paths", pathIds)
            .setParameter("user", userId)
            .setParameter("own", OWN_STATES));
    }

    /**
     * Mọi khóa của các lộ trình kèm dữ kiện của học viên, trong một truy vấn để số truy vấn không tăng theo số khóa.
     * Các cột assigned, courseAvailable, discoverable và selfEnrollAllowed phải giữ cùng điều kiện với cổng học
     * LearningAssignmentService.requireOwnEnrollment, selfEnroll và canDiscover: cổng đó xét từng khóa và báo bằng
     * exception nên không gọi lặp ở đây được. Đổi cổng thì đổi cả truy vấn này.
     */
    public List<CourseRow> courses(Collection<Long> pathIds, String userId, Long orgId, Collection<Long> ancestorIds) {
        return rows(entityManager.createNativeQuery("""
            select pc.stage_id, pc.course_id, coalesce(published.title, c.code), pc.is_required,
                   e.enrollment_id, e.status, e.progress_percent,
                   coalesce(done.any_completed, false), done.first_completed,
                   e.self_enrolled_at is not null,
                   coalesce(assigned.started, false), coalesce(assigned.upcoming, false),
                   c.lifecycle_status = :courseActive and coalesce(studied.state = :revisionPublished, false)
                       and coalesce(p.status = :catalogPublished and f.status = :catalogPublished, false)
                       and (studied.module_id is null or coalesce(m.status = :catalogPublished, false)),
                   c.owner_org_id = :org or coalesce(share.any_share, false),
                   c.owner_org_id = :org or coalesce(share.self_enroll, false),
                   coalesce(published.default_requirement = :optional, false)
            from learning_hub.learning_path_courses pc
            join learning_hub.learning_path_stages st on st.stage_id = pc.stage_id
            join learning_hub.courses c on c.course_id = pc.course_id
            left join learning_hub.course_revisions published on published.revision_id = c.published_revision_id
            left join lateral (
                select x.enrollment_id, x.revision_id, x.status, x.progress_percent, x.self_enrolled_at
                from learning_hub.course_enrollments x
                where x.course_id = c.course_id and x.user_id = :user and x.status <> :withdrawn
                order by x.cycle_no desc limit 1
            ) e on true
            left join lateral (
                select min(x.completed_at) as first_completed, bool_or(true) as any_completed
                from learning_hub.course_enrollments x
                where x.course_id = c.course_id and x.user_id = :user and x.status = :completed
            ) done on true
            left join learning_hub.course_revisions studied
                on studied.revision_id = coalesce(e.revision_id, c.published_revision_id)
            left join learning_hub.training_programs p on p.program_id = studied.program_id
            left join learning_hub.training_fields f on f.field_id = p.field_id
            left join learning_hub.business_modules m on m.module_id = studied.module_id
            left join lateral (
                select bool_or(ar.effective_start_at <= current_timestamp) as started,
                       bool_or(ar.effective_start_at > current_timestamp) as upcoming
                from learning_hub.assignment_recipients ar
                join learning_hub.course_assignments a on a.assignment_id = ar.assignment_id
                    and a.status = :assignmentActive
                where ar.enrollment_id = e.enrollment_id and ar.status = :recipientActive
            ) assigned on true
            left join lateral (
                select bool_or(true) as any_share, bool_or(s.can_self_enroll) as self_enroll
                from learning_hub.course_shares s
                where s.course_id = c.course_id and s.status = :shareActive
                  and (s.org_id = :org or (s.include_descendants and s.org_id in (:ancestors)))
            ) share on true
            where pc.path_id in (:paths)
            order by pc.path_id, st.sort_no, pc.sort_no
            """, CourseRow.class)
            .setParameter("paths", pathIds)
            .setParameter("user", userId)
            .setParameter("org", orgId)
            .setParameter("ancestors", ancestorIds.isEmpty() ? List.of(-1L) : ancestorIds)
            .setParameter("withdrawn", ProgressStatus.WITHDRAWN)
            .setParameter("completed", ProgressStatus.COMPLETED)
            .setParameter("courseActive", CourseStatus.ACTIVE)
            .setParameter("revisionPublished", RevisionState.PUBLISHED)
            .setParameter("catalogPublished", CatalogStatus.PUBLISHED)
            .setParameter("assignmentActive", AssignmentStatus.ACTIVE)
            .setParameter("recipientActive", RecipientStatus.ACTIVE)
            .setParameter("shareActive", ShareStatus.ACTIVE)
            .setParameter("optional", Requirement.OPTIONAL));
    }

    public List<LearningPathMember> members(Collection<Long> pathIds, Collection<String> states) {
        return entityManager.createQuery("""
            select m
            from LearningPathMember m
            where m.pathId in :paths and m.state in :states
            """, LearningPathMember.class)
            .setParameter("paths", pathIds)
            .setParameter("states", states)
            .getResultList();
    }

    /** Các chặng theo thứ tự, không gắn với học viên nào nên các mốc thời gian đều null. */
    public List<StageRow> stages(Collection<Long> pathIds) {
        return rows(entityManager.createNativeQuery("""
            select st.stage_id, st.path_id, st.name, st.description, st.due_days,
                   cast(null as timestamptz), cast(null as timestamptz), cast(null as timestamptz)
            from learning_hub.learning_path_stages st
            where st.path_id in (:paths)
            order by st.path_id, st.sort_no
            """, StageRow.class).setParameter("paths", pathIds));
    }

    public List<OpenedStage> openedStages(Collection<Long> pathIds) {
        return rows(entityManager.createNativeQuery("""
            select sp.path_member_id, sp.stage_id, sp.opened_at, sp.due_at, sp.completed_at
            from learning_hub.learning_path_stage_progress sp
            join learning_hub.learning_path_members m on m.path_member_id = sp.path_member_id
            where m.path_id in (:paths)
            """, OpenedStage.class).setParameter("paths", pathIds));
    }

    public List<RequiredCourse> requiredCourses(Collection<Long> pathIds) {
        return rows(entityManager.createNativeQuery("""
            select pc.stage_id, pc.course_id
            from learning_hub.learning_path_courses pc
            where pc.path_id in (:paths) and pc.is_required
            """, RequiredCourse.class).setParameter("paths", pathIds));
    }

    /** Khóa của lộ trình mà thành viên đã hoàn thành, cùng điều kiện với completedOnce của {@link #courses}. */
    public List<CompletedCourse> completedCourses(Collection<Long> pathIds) {
        return rows(entityManager.createNativeQuery("""
            select distinct x.user_id, x.course_id
            from learning_hub.learning_path_members m
            join learning_hub.learning_path_courses pc on pc.path_id = m.path_id
            join learning_hub.course_enrollments x on x.course_id = pc.course_id and x.user_id = m.user_id
            where m.path_id in (:paths) and x.status = :completed
            """, CompletedCourse.class)
            .setParameter("paths", pathIds)
            .setParameter("completed", ProgressStatus.COMPLETED));
    }

    /** Như {@link #completedCourses(Collection)} nhưng cho các khóa bất kỳ, kể cả khóa chưa nằm trong lộ trình. */
    public List<CompletedCourse> completedCourses(Long pathId, Collection<Long> courseIds) {
        return courseIds.isEmpty() ? List.of() : rows(entityManager.createNativeQuery("""
            select distinct x.user_id, x.course_id
            from learning_hub.learning_path_members m
            join learning_hub.course_enrollments x on x.user_id = m.user_id
            where m.path_id = :path and x.course_id in (:courses) and x.status = :completed
            """, CompletedCourse.class)
            .setParameter("path", pathId)
            .setParameter("courses", courseIds)
            .setParameter("completed", ProgressStatus.COMPLETED));
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> rows(Query query) {
        return query.getResultList();
    }
}
