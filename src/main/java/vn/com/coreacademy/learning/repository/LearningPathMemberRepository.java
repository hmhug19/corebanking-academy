package vn.com.coreacademy.learning.repository;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.constants.LearningCodes.CatalogStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RecipientStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionState;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathMember;
import vn.com.coreacademy.learning.entity.LearningPathStageProgress;
import vn.com.coreacademy.learning.service.LearningActivityService;

/** Thành viên của lộ trình nhóm và những người tác vụ nền cần xét; quy tắc nằm ở LearningPathMemberService. */
@Repository
@RequiredArgsConstructor
public class LearningPathMemberRepository {
    /** Người u đang theo một lộ trình khác của cùng nhóm với lp; không ai theo hai lộ trình của một nhóm cùng lúc. */
    private static final String FOLLOWS_ANOTHER = """
        exists (
            select 1
            from learning_hub.learning_path_members other
            join learning_hub.learning_paths another on another.path_id = other.path_id
            where another.owner_team_id = lp.owner_team_id and another.path_id <> lp.path_id
              and other.user_id = u.user_id and other.state = :active)""";

    private final EntityManager entityManager;

    /** Một người cần được xét với một lộ trình. */
    public record PathUser(Long pathId, Long teamId, String userId) {
    }

    /**
     * Người đang ở trong nhóm có lộ trình đang dùng mà chưa có dòng thành viên. Người còn đang theo một lộ trình đã
     * ngừng dùng của nhóm thì đợi xong lộ trình đó. Chưa xét điều kiện học: điều kiện đó thuộc Identity, xem
     * LearningIdentityService.learners.
     */
    @SuppressWarnings("unchecked")
    public List<PathUser> withoutMember() {
        return entityManager.createNativeQuery("""
            select lp.path_id, lp.owner_team_id, u.user_id
            from learning_hub.learning_paths lp
            join learning_hub.users u on u.team_id = lp.owner_team_id and u.org_id = lp.owner_org_id
            where lp.status = :published
              and not exists (
                select 1 from learning_hub.learning_path_members m
                where m.path_id = lp.path_id and m.user_id = u.user_id)
              and not %s
            order by lp.path_id, u.user_id
            """.formatted(FOLLOWS_ANOTHER), PathUser.class)
            .setParameter("published", PathStatus.PUBLISHED)
            .setParameter("active", PathMemberState.ACTIVE)
            .getResultList();
    }

    /**
     * Người đang theo một lộ trình (kể cả lộ trình đã ngừng dùng) mà lượt này có việc: không còn chặng nào đang mở, có
     * chặng đang mở đã xong mọi khóa bắt buộc, hoặc có khóa của chặng đã mở giờ giao được mà chưa giao. Người đang học
     * dở hoặc đang chờ khóa tạm dừng không được chọn, nên một lượt bình thường không giữ khóa ghi. Điều kiện học xét
     * như {@link #withoutMember}.
     * <p>
     * Sau khi lộ trình được sửa, người chưa khớp cũng được chọn: hạn của chặng đang mở khác số ngày mới, có chặng chưa
     * mở nằm trước chặng đang mở, hoặc khóa đã giao mà chưa học xong nay không còn trong chặng đã mở hay sai yêu cầu,
     * hạn.
     * Các điều kiện này soi đúng những gì LearningPathMemberService.advance sửa, nên người vừa xử lý không bị chọn lại.
     */
    @SuppressWarnings("unchecked")
    public List<PathUser> needingWork() {
        return entityManager.createNativeQuery("""
            select lp.path_id, lp.owner_team_id, u.user_id
            from learning_hub.learning_path_members mb
            join learning_hub.learning_paths lp on lp.path_id = mb.path_id and lp.status in (:running)
            join learning_hub.users u on u.user_id = mb.user_id and u.team_id = lp.owner_team_id
                and u.org_id = lp.owner_org_id
            where mb.state = :active
              and (
                not exists (
                    select 1 from learning_hub.learning_path_stage_progress sp
                    where sp.path_member_id = mb.path_member_id and sp.completed_at is null)
                or exists (
                    select 1 from learning_hub.learning_path_stage_progress sp
                    where sp.path_member_id = mb.path_member_id and sp.completed_at is null
                      and not exists (
                        select 1 from learning_hub.learning_path_courses pc
                        where pc.stage_id = sp.stage_id and pc.is_required
                          and not exists (
                            select 1 from learning_hub.course_enrollments e
                            where e.course_id = pc.course_id and e.user_id = mb.user_id and e.status = :completed)))
                or exists (
                    select 1
                    %s
                    join learning_hub.learning_path_courses pc on pc.course_id = c.course_id
                    join learning_hub.learning_path_stage_progress sp on sp.stage_id = pc.stage_id
                    where sp.path_member_id = mb.path_member_id and c.owner_org_id = lp.owner_org_id
                      and %s
                      and not exists (
                        select 1 from learning_hub.course_enrollments e
                        where e.course_id = pc.course_id and e.user_id = mb.user_id and e.status = :completed)
                      and not exists (
                        select 1 from learning_hub.course_assignments a
                        join learning_hub.assignment_recipients ar on ar.assignment_id = a.assignment_id
                        where a.path_id = lp.path_id and a.course_id = pc.course_id and ar.user_id = mb.user_id
                          and ar.status = :recipientActive))
                or exists (
                    select 1
                    from learning_hub.learning_path_stage_progress sp
                    join learning_hub.learning_path_stages st on st.stage_id = sp.stage_id
                    where sp.path_member_id = mb.path_member_id and sp.completed_at is null
                      and (sp.due_at is distinct from (date_trunc('day', sp.opened_at at time zone :zone)
                            + make_interval(days => st.due_days) + interval '23:59:59') at time zone :zone
                        or exists (
                            select 1 from learning_hub.learning_path_stages earlier
                            where earlier.path_id = st.path_id and earlier.sort_no < st.sort_no
                              and not exists (
                                select 1 from learning_hub.learning_path_stage_progress done
                                where done.path_member_id = mb.path_member_id and done.stage_id = earlier.stage_id))))
                or exists (
                    select 1
                    from learning_hub.course_assignments a
                    join learning_hub.assignment_recipients ar on ar.assignment_id = a.assignment_id
                        and ar.user_id = mb.user_id and ar.status = :recipientActive
                    join learning_hub.course_enrollments own on own.enrollment_id = ar.enrollment_id
                        and own.status <> :completed
                    left join learning_hub.learning_path_courses pc
                        on pc.path_id = a.path_id and pc.course_id = a.course_id
                    left join learning_hub.learning_path_stage_progress sp
                        on sp.stage_id = pc.stage_id and sp.path_member_id = mb.path_member_id
                    where a.path_id = lp.path_id
                      and (sp.stage_id is null
                        or (not exists (
                                select 1 from learning_hub.course_enrollments e
                                where e.course_id = a.course_id and e.user_id = mb.user_id and e.status = :completed)
                            and (ar.requirement <> case when pc.is_required and sp.completed_at is null
                                    then :mandatory else :optional end
                                or ar.effective_due_at is distinct from
                                    case when pc.is_required and sp.completed_at is null then sp.due_at end))))
              )
            order by lp.path_id, u.user_id
            """.formatted(LearningPathAdminRepository.PUBLISHED_COURSE, LearningPathAdminRepository.USABLE_COURSE),
            PathUser.class)
            .setParameter("running", List.of(PathStatus.PUBLISHED, PathStatus.ARCHIVED))
            .setParameter("active", PathMemberState.ACTIVE)
            .setParameter("completed", ProgressStatus.COMPLETED)
            .setParameter("courseActive", CourseStatus.ACTIVE)
            .setParameter("revisionPublished", RevisionState.PUBLISHED)
            .setParameter("catalogPublished", CatalogStatus.PUBLISHED)
            .setParameter("recipientActive", RecipientStatus.ACTIVE)
            .setParameter("mandatory", Requirement.MANDATORY)
            .setParameter("optional", Requirement.OPTIONAL)
            .setParameter("zone", LearningActivityService.ZONE.getId())
            .getResultList();
    }

    /**
     * Người đang theo một lộ trình, kể cả lộ trình đã ngừng dùng, mà hồ sơ không còn ở nhóm và đơn vị của lộ trình. Tài
     * khoản bị khóa hoặc nhóm ngưng hoạt động không phải là rời nhóm.
     */
    @SuppressWarnings("unchecked")
    public List<PathUser> leavers() {
        return entityManager.createNativeQuery("""
            select lp.path_id, lp.owner_team_id, u.user_id
            from learning_hub.learning_path_members mb
            join learning_hub.learning_paths lp on lp.path_id = mb.path_id
            join learning_hub.users u on u.user_id = mb.user_id
            where mb.state = :active
              and (u.team_id is distinct from lp.owner_team_id or u.org_id is distinct from lp.owner_org_id)
            order by lp.path_id, u.user_id
            """, PathUser.class).setParameter("active", PathMemberState.ACTIVE).getResultList();
    }

    /**
     * Người đã rời một lộ trình nay lại ở trong nhóm của nó. Lộ trình đã ngừng mà nhóm có lộ trình mới đang dùng thì chỉ
     * đi tiếp với người có mặt từ trước ở lộ trình mới (existing); người khác theo lộ trình mới. Giữa các lộ trình đã
     * ngừng chỉ đi tiếp lộ trình dừng sau cùng, và không đi tiếp khi đang theo lộ trình khác của nhóm, để không ai có
     * hạn của hai lộ trình cùng lúc. Điều kiện học xét như {@link #withoutMember}.
     *
     * @param userId chỉ xét người này; null là xét mọi người
     */
    @SuppressWarnings("unchecked")
    public List<PathUser> returners(String userId) {
        return entityManager.createNativeQuery("""
            select lp.path_id, lp.owner_team_id, u.user_id
            from learning_hub.learning_path_members mb
            join learning_hub.learning_paths lp on lp.path_id = mb.path_id
            join learning_hub.users u on u.user_id = mb.user_id and u.team_id = lp.owner_team_id
                and u.org_id = lp.owner_org_id
            where mb.state = :left
              and (cast(:user as varchar) is null or mb.user_id = :user)
              and not %s
              and (lp.status = :published
                or not exists (
                    select 1
                    from learning_hub.learning_paths newer
                    left join learning_hub.learning_path_members known
                        on known.path_id = newer.path_id and known.user_id = mb.user_id
                    where newer.owner_team_id = lp.owner_team_id and newer.status = :published
                      and known.state is distinct from :existing)
                  and not exists (
                    select 1
                    from learning_hub.learning_path_members later
                    join learning_hub.learning_paths ended on ended.path_id = later.path_id
                    where ended.owner_team_id = lp.owner_team_id and later.user_id = mb.user_id
                      and (later.ended_at, later.path_id) > (mb.ended_at, mb.path_id)))
            order by lp.path_id, u.user_id
            """.formatted(FOLLOWS_ANOTHER), PathUser.class)
            .setParameter("active", PathMemberState.ACTIVE)
            .setParameter("left", PathMemberState.LEFT)
            .setParameter("published", PathStatus.PUBLISHED)
            .setParameter("existing", PathMemberState.EXISTING)
            .setParameter("user", userId)
            .getResultList();
    }

    /** Bỏ dữ liệu của các chặng bị xóa khỏi lộ trình, để người đang học chặng đó đi tiếp chặng khác. */
    public void forgetStages(Collection<Long> stageIds) {
        entityManager.createQuery("""
            delete from LearningPathStageProgress p
            where p.stageId in :stages
            """).setParameter("stages", stageIds).executeUpdate();
    }

    public List<LearningPathStageProgress> stageProgress(Long memberId) {
        return entityManager.createQuery("""
            select p
            from LearningPathStageProgress p
            where p.pathMemberId = :member
            """, LearningPathStageProgress.class).setParameter("member", memberId).getResultList();
    }

    /** Khóa của lộ trình mà người này từng hoàn thành, ở bất kỳ lần học hoặc phiên bản nào. */
    public Set<Long> completedCourses(Long pathId, String userId) {
        return new HashSet<>(entityManager.createQuery("""
            select e.courseId
            from CourseEnrollment e
            where e.userId = :user and e.status = :completed
              and e.courseId in (select c.courseId from LearningPathCourse c where c.pathId = :path)
            """, Long.class)
            .setParameter("user", userId)
            .setParameter("completed", ProgressStatus.COMPLETED)
            .setParameter("path", pathId)
            .getResultList());
    }

    public Optional<LearningPathMember> find(Long pathId, String userId) {
        return entityManager.createQuery("""
            select m
            from LearningPathMember m
            where m.pathId = :path and m.userId = :user
            """, LearningPathMember.class).setParameter("path", pathId).setParameter("user", userId)
            .getResultStream().findFirst();
    }

    /** Dòng thành viên của những người này trong lộ trình; người chưa có dòng thì không có trong kết quả. */
    public List<LearningPathMember> findAll(Long pathId, Collection<String> userIds) {
        return entityManager.createQuery("""
            select m
            from LearningPathMember m
            where m.pathId = :path and m.userId in :users
            """, LearningPathMember.class).setParameter("path", pathId).setParameter("users", userIds)
            .getResultList();
    }

    /** Những người trong số này đang theo một lộ trình khác của cùng nhóm, thường là lộ trình đã ngừng dùng. */
    public Set<String> followingAnother(LearningPath path, Collection<String> userIds) {
        return new HashSet<>(entityManager.createQuery("""
            select m.userId
            from LearningPathMember m, LearningPath p
            where p.id = m.pathId and p.ownerTeamId = :team and p.id <> :path
              and m.state = :active and m.userId in :users
            """, String.class)
            .setParameter("team", path.getOwnerTeamId())
            .setParameter("path", path.getId())
            .setParameter("active", PathMemberState.ACTIVE)
            .setParameter("users", userIds)
            .getResultList());
    }
}
