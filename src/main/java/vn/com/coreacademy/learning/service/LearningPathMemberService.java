package vn.com.coreacademy.learning.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathMember;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository;
import vn.com.coreacademy.learning.repository.LearningRepository;

/** Ai thuộc lộ trình của nhóm và ở trạng thái nào. */
@Service
@RequiredArgsConstructor
public class LearningPathMemberService {
    private final LearningRepository repository;
    private final LearningPathAdminRepository paths;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;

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
