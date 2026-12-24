package vn.com.coreacademy.learning.repository;

import java.util.Collection;
import java.util.List;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.entity.LearningPathStage;

/** Đọc lộ trình của nhóm cho người quản lý; quyền và quy tắc nằm ở LearningPathAdminService. */
@Repository
@RequiredArgsConstructor
public class LearningPathAdminRepository {
    private final EntityManager entityManager;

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
}
