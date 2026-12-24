package vn.com.coreacademy.learning.repository;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.entity.LearningPathMember;

/** Thành viên của lộ trình nhóm và những người tác vụ nền cần xét; quy tắc nằm ở LearningPathMemberService. */
@Repository
@RequiredArgsConstructor
public class LearningPathMemberRepository {
    private final EntityManager entityManager;

    /** Một người cần được xét với một lộ trình. */
    public record PathUser(Long pathId, Long teamId, String userId) {
    }

    /**
     * Người đang ở trong nhóm có lộ trình đang dùng mà chưa có dòng thành viên. Chưa xét điều kiện học: điều kiện đó
     * thuộc Identity, xem LearningIdentityService.learners.
     */
    @SuppressWarnings("unchecked")
    public List<PathUser> withoutMember() {
        return entityManager.createNativeQuery("""
            select p.path_id, p.owner_team_id, u.user_id
            from learning_hub.learning_paths p
            join learning_hub.users u on u.team_id = p.owner_team_id and u.org_id = p.owner_org_id
            where p.status = :published
              and not exists (
                select 1 from learning_hub.learning_path_members m
                where m.path_id = p.path_id and m.user_id = u.user_id)
            order by p.path_id, u.user_id
            """, PathUser.class).setParameter("published", PathStatus.PUBLISHED).getResultList();
    }

    public Optional<LearningPathMember> find(Long pathId, String userId) {
        return entityManager.createQuery("""
            select m
            from LearningPathMember m
            where m.pathId = :path and m.userId = :user
            """, LearningPathMember.class).setParameter("path", pathId).setParameter("user", userId)
            .getResultStream().findFirst();
    }
}
