package vn.com.coreacademy.learning.repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.common.persistence.NativeSearchQuery;
import vn.com.coreacademy.learning.constants.LearningCodes.CatalogStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.PathCourseIssue;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionState;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.CourseOption;
import vn.com.coreacademy.learning.entity.LearningPathCourse;
import vn.com.coreacademy.learning.entity.LearningPathStage;

/** Đọc lộ trình của nhóm cho người quản lý; quyền và quy tắc nằm ở LearningPathAdminService. */
@Repository
@RequiredArgsConstructor
public class LearningPathAdminRepository {
    /** Khóa và danh mục của bản đang xuất bản; tên bảng tắt dùng chung cho các câu bên dưới. */
    static final String PUBLISHED_COURSE = """
        from learning_hub.courses c
        left join learning_hub.course_revisions r on r.revision_id = c.published_revision_id
        left join learning_hub.training_programs p on p.program_id = r.program_id
        left join learning_hub.training_fields f on f.field_id = p.field_id
        left join learning_hub.business_modules m on m.module_id = r.module_id
        """;

    /** Cùng điều kiện với courseAvailable của LearningPathRepository: đổi một bên thì đổi cả bên kia. */
    private static final String CATALOG_OPEN = """
        coalesce(p.status = :catalogPublished and f.status = :catalogPublished, false)
            and (r.module_id is null or coalesce(m.status = :catalogPublished, false))
        """;

    /** Khóa giao được, chưa xét đơn vị sở hữu; bằng điều kiện để issue của courseRows là null. */
    static final String USABLE_COURSE = """
        c.lifecycle_status = :courseActive and r.state = :revisionPublished
            and %s
        """.formatted(CATALOG_OPEN);

    private final EntityManager entityManager;

    /** issue theo LearningCodes.PathCourseIssue; null khi khóa giao được. */
    public record PathCourseRow(Long stageId, Long courseId, String code, String title, boolean required,
                                String issue) {
    }

    public record TeamPathRow(Long teamId, Long pathId, String name, String status) {
    }

    /** Mỗi nhóm tối đa một dòng: lộ trình nháp hoặc đang dùng, không có thì lộ trình ngừng dùng gần nhất. */
    @SuppressWarnings("unchecked")
    public List<TeamPathRow> currentPaths(Collection<Long> teamIds) {
        return entityManager.createNativeQuery("""
            select distinct on (owner_team_id) owner_team_id, path_id, name, status
            from learning_hub.learning_paths
            where owner_team_id in (:teams)
            order by owner_team_id, (status = :archived), path_id desc
            """, TeamPathRow.class)
            .setParameter("teams", teamIds)
            .setParameter("archived", PathStatus.ARCHIVED)
            .getResultList();
    }

    public boolean hasLivePath(Long teamId) {
        return entityManager.createQuery("""
            select count(p)
            from LearningPath p
            where p.ownerTeamId = :team and p.status in :live
            """, Long.class)
            .setParameter("team", teamId)
            .setParameter("live", List.of(PathStatus.DRAFT, PathStatus.PUBLISHED))
            .getSingleResult() > 0;
    }

    public long countByTeam(Long teamId) {
        return entityManager.createQuery("""
            select count(p)
            from LearningPath p
            where p.ownerTeamId = :team
            """, Long.class).setParameter("team", teamId).getSingleResult();
    }

    public List<LearningPathStage> stages(Long pathId) {
        return entityManager.createQuery("""
            select s
            from LearningPathStage s
            where s.pathId = :path
            order by s.sortNo
            """, LearningPathStage.class).setParameter("path", pathId).getResultList();
    }

    public List<LearningPathCourse> courses(Long pathId) {
        return entityManager.createQuery("""
            select c
            from LearningPathCourse c
            where c.pathId = :path
            """, LearningPathCourse.class).setParameter("path", pathId).getResultList();
    }

    public List<String> memberUserIds(Long pathId) {
        return entityManager.createQuery("""
            select m.userId
            from LearningPathMember m
            where m.pathId = :path
            """, String.class).setParameter("path", pathId).getResultList();
    }

    /** Các khóa của lộ trình theo thứ tự, kèm lý do khóa không giao được cho nhóm của đơn vị orgId. */
    @SuppressWarnings("unchecked")
    public List<PathCourseRow> courseRows(Long pathId, Long orgId) {
        return entityManager.createNativeQuery("""
            select pc.stage_id, c.course_id, c.code, coalesce(r.title, c.code), pc.is_required,
                   case when c.owner_org_id <> :org then :otherOrg
                        when c.lifecycle_status = :courseArchived then :archived
                        when c.lifecycle_status <> :courseActive then :paused
                        when coalesce(r.state <> :revisionPublished, true) then :unpublished
                        when not (%s) then :catalogUnavailable
                   end
            %s
            join learning_hub.learning_path_courses pc on pc.course_id = c.course_id
            join learning_hub.learning_path_stages st on st.stage_id = pc.stage_id
            where pc.path_id = :path
            order by st.sort_no, pc.sort_no
            """.formatted(CATALOG_OPEN, PUBLISHED_COURSE), PathCourseRow.class)
            .setParameter("path", pathId)
            .setParameter("org", orgId)
            .setParameter("courseActive", CourseStatus.ACTIVE)
            .setParameter("courseArchived", CourseStatus.ARCHIVED)
            .setParameter("revisionPublished", RevisionState.PUBLISHED)
            .setParameter("catalogPublished", CatalogStatus.PUBLISHED)
            .setParameter("otherOrg", PathCourseIssue.OTHER_ORG)
            .setParameter("archived", PathCourseIssue.ARCHIVED)
            .setParameter("paused", PathCourseIssue.PAUSED)
            .setParameter("unpublished", PathCourseIssue.UNPUBLISHED)
            .setParameter("catalogUnavailable", PathCourseIssue.CATALOG_UNAVAILABLE)
            .getResultList();
    }

    /** Khóa giao được của đơn vị, gồm khóa của mọi nhóm (ADR 0006); q tìm trong mã và tên. */
    public Page<CourseOption> usableCourses(Long orgId, String q, Pageable pageable) {
        NativeSearchQuery sql = usable(orgId);
        String term = NativeSearchQuery.containsPattern(q);
        if (term != null) {
            sql.and("lower(c.code) like :term escape '!' or lower(r.title) like :term escape '!'");
            sql.bind("term", term);
        }
        return options(sql, pageable);
    }

    /** Những khóa trong ids giao được cho nhóm của đơn vị orgId. */
    public List<Long> usableCourseIds(Long orgId, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        NativeSearchQuery sql = usable(orgId);
        sql.in("c.course_id", "ids", ids);
        return options(sql, PageRequest.of(0, ids.size(), Sort.by("id"))).map(CourseOption::courseId).getContent();
    }

    private Page<CourseOption> options(NativeSearchQuery sql, Pageable pageable) {
        return sql.page(entityManager, """
            select c.course_id, c.code, r.title, p.name
            """, CourseOption.class, pageable, Map.of("id", "c.course_id", "title", "r.title"));
    }

    private static NativeSearchQuery usable(Long orgId) {
        NativeSearchQuery sql = new NativeSearchQuery(PUBLISHED_COURSE);
        sql.and("c.owner_org_id = :org");
        sql.and(USABLE_COURSE);
        sql.bind("org", orgId);
        sql.bind("courseActive", CourseStatus.ACTIVE);
        sql.bind("revisionPublished", RevisionState.PUBLISHED);
        sql.bind("catalogPublished", CatalogStatus.PUBLISHED);
        return sql;
    }
}
