package vn.com.coreacademy.identity.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.common.persistence.NativeSearchQuery;
import vn.com.coreacademy.identity.dto.RoleGrant;
import vn.com.coreacademy.identity.entity.UserAccount;
import vn.com.coreacademy.identity.enums.UserStatus;
import vn.com.coreacademy.identity.repository.RevokedSessionRepository;
import vn.com.coreacademy.identity.repository.UserRepository;
import vn.com.coreacademy.organization.repository.OrganizationRepository;
import vn.com.coreacademy.organization.repository.TeamRepository;

/** Adapter công khai để Learning và Knowledge sử dụng hồ sơ/scope mà không truy cập repository Identity trực tiếp. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LearningIdentityService {
    private final IdentityAccessPolicy policy;
    private final AuthorizationService authorization;
    private final UserRepository users;
    private final OrganizationRepository organizations;
    private final TeamRepository teams;
    private final RevokedSessionRepository revokedSessions;

    public record Person(String id, String name, Long orgId, Long teamId) {
    }

    public record Actor(Person person, List<RoleGrant> grants) {
    }

    /** status: active, locked hoặc inactive. */
    public record Account(Person person, String status) {
    }

    public record TeamInfo(Long id, Long orgId, String name) {
    }

    public Actor actor(String userId) {
        var current = policy.current(userId);
        policy.requirePasswordChanged(current);
        return new Actor(new Person(current.getId(), current.getFullName(), current.getOrgId(), current.getTeamId()),
            authorization.rights(userId).roles());
    }

    public Person activePerson(String id) {
        var user = users.findById(id).filter(u -> u.getStatus() == UserStatus.ACTIVE)
            .orElseThrow(() -> new BusinessException(ResponseCode.RESOURCE_NOT_FOUND));
        return new Person(user.getId(), user.getFullName(), user.getOrgId(), user.getTeamId());
    }

    /** Hồ sơ của một tài khoản ở bất kỳ trạng thái nào; dùng khi cần biết nơi làm việc chứ không phải quyền học. */
    public Optional<Person> person(String id) {
        return users.findById(id)
            .map(user -> new Person(user.getId(), user.getFullName(), user.getOrgId(), user.getTeamId()));
    }

    /** Như {@link #person} kèm trạng thái, cho màn hình phải nói rõ tài khoản đã khóa hoặc ngừng hoạt động. */
    public Optional<Account> account(String id) {
        return users.findById(id).map(user -> new Account(
            new Person(user.getId(), user.getFullName(), user.getOrgId(), user.getTeamId()),
            user.getStatus().getValue()));
    }

    /**
     * auth_ver hiện tại của tài khoản đang hoạt động, để kênh xác thực không dùng JWT (Kết nối trợ lý ngoài) đối chiếu
     * như một JWT đăng nhập. Tài khoản không có hoặc không active trả BusinessException UNAUTHORIZED.
     */
    public long authorizationVersion(String userId) {
        return policy.current(userId).getAuthorizationVersion();
    }

    /** Kiểm tra lại phiên phòng học từ danh tính tin cậy đã gắn với vé WebSocket, không nhận ID từ packet. */
    public void requireChatRoomSession(String userId, long authorizationVersion, String sessionId) {
        requireSession(userId, authorizationVersion, sessionId);
    }

    /**
     * Kênh sống lâu phải dừng khi phiên bị thu hồi: đăng xuất phiên này (sid), đổi mật khẩu hoặc quyền (auth_ver).
     * sessionId null là token phát trước khi có mã phiên.
     */
    public void requireSession(String userId, long authorizationVersion, String sessionId) {
        var user = policy.current(userId);
        if (user.getAuthorizationVersion() != authorizationVersion
            || sessionId != null && revokedSessions.isRevoked(sessionId)) {
            throw new BusinessException(ResponseCode.UNAUTHORIZED);
        }
        policy.requirePasswordChanged(user);
    }

    /** Hồ sơ theo lô, ở mọi trạng thái; mã không tồn tại bị bỏ qua. */
    public Map<String, Person> people(Collection<String> ids) {
        return users.findAllById(ids).stream().collect(Collectors.toMap(UserAccount::getId,
            user -> new Person(user.getId(), user.getFullName(), user.getOrgId(), user.getTeamId())));
    }

    /** Những người trong số này đang là người soạn của đơn vị. */
    public Set<String> activeAuthors(Long orgId, Collection<String> ids) {
        return ids.isEmpty() ? Set.of() : Set.copyOf(users.findAuthorIds(ids, orgId, managingOrgs(orgId)));
    }

    /** userId null là tìm mọi người; excluded là những người đã được mời. */
    public record AuthorSearch(Long orgId, Long ownerTeamId, String ownerId, String q, String userId,
                               Collection<String> excluded) {
    }

    public record Author(String id, String fullName, String teamName) {
    }

    /** Người có thể mời cùng soạn một khóa, xếp theo tên; không trả thông tin nào khác của tài khoản. */
    public List<Author> authors(AuthorSearch search, int limit) {
        String term = NativeSearchQuery.containsPattern(search.q());
        return users.findInvitableAuthors(search.orgId(), search.ownerTeamId() == null ? -1L : search.ownerTeamId(),
            search.ownerId(), managingOrgs(search.orgId()),
            search.excluded().isEmpty() ? Set.of("") : search.excluded(),
            search.userId() == null ? "" : search.userId(), term == null ? "" : term, PageRequest.of(0, limit)).stream()
            .map(row -> new Author(row.getId(), row.getFullName(), row.getTeamName())).toList();
    }

    private Set<Long> managingOrgs(Long orgId) {
        Set<Long> orgs = new HashSet<>(activeAncestorIds(orgId));
        orgs.add(orgId);
        return orgs;
    }

    /** Tên hiển thị theo lô cho một trang kết quả; mã không tồn tại bị bỏ qua. */
    public Map<String, String> fullNames(Collection<String> ids) {
        Map<String, String> names = new HashMap<>();
        users.findAllById(ids).forEach(user -> names.put(user.getId(), user.getFullName()));
        return names;
    }

    /** Tên đơn vị theo lô cho báo cáo; giữ cả đơn vị đã ngưng vì dữ liệu lịch sử vẫn tham chiếu. */
    public Map<Long, String> orgNames(Collection<Long> ids) {
        Map<Long, String> names = new HashMap<>();
        organizations.findAllById(ids).forEach(org -> names.put(org.getId(), org.getName()));
        return names;
    }

    /** Tên nhóm theo lô cho báo cáo; giữ cả nhóm đã ngưng vì dữ liệu lịch sử vẫn tham chiếu. */
    public Map<Long, String> teamNames(Collection<Long> ids) {
        Map<Long, String> names = new HashMap<>();
        teams.findAllById(ids).forEach(team -> names.put(team.getId(), team.getName()));
        return names;
    }

    public String activeOrg(Long id) {
        policy.requireActiveOrg(id);
        return organizations.findById(id).orElseThrow().getName();
    }

    public Set<Long> activeOrgIds(Long root, boolean descendants) {
        activeOrg(root);
        return descendants ? Set.copyOf(organizations.findActiveDescendantIds(root)) : Set.of(root);
    }

    public Set<Long> activeAncestorIds(Long orgId) {
        if (orgId == null || !organizations.hasActiveAncestry(orgId)) {
            return Set.of();
        }
        return Set.copyOf(organizations.findActiveAncestorIds(orgId));
    }

    public TeamInfo activeTeam(Long id) {
        if (id == null || !teams.existsById(id)) {
            throw new BusinessException(ResponseCode.RESOURCE_NOT_FOUND);
        }
        var team = teams.findById(id).filter(t -> "active".equals(t.getStatus()))
            .orElseThrow(() -> new BusinessException(ResponseCode.RESOURCE_NOT_FOUND));
        activeOrg(team.getOrgId());
        return new TeamInfo(team.getId(), team.getOrgId(), team.getName());
    }

    /** Nhóm đang hoạt động trong phạm vi đã tính cho người gọi, xếp theo đơn vị rồi tên nhóm. */
    public List<TeamInfo> activeTeams(boolean all, Collection<Long> orgIds, Collection<Long> teamIds) {
        var orgs = orgIds.isEmpty() ? Set.of(-1L) : orgIds;
        var ids = teamIds.isEmpty() ? Set.of(-1L) : teamIds;
        return teams.findActiveInScope(all, orgs, ids).stream()
            .map(team -> new TeamInfo(team.getId(), team.getOrgId(), team.getName())).toList();
    }

    /** Những nhóm trong số này mà {@link #activeTeam} chấp nhận: nhóm, đơn vị và mọi cấp trên đều đang hoạt động. */
    public Set<Long> operatingTeamIds(Collection<Long> teamIds) {
        Map<Long, List<TeamInfo>> byOrg = activeTeams(false, Set.of(), teamIds).stream()
            .collect(Collectors.groupingBy(TeamInfo::orgId));
        return byOrg.entrySet().stream().filter(entry -> organizations.hasActiveAncestry(entry.getKey()))
            .flatMap(entry -> entry.getValue().stream()).map(TeamInfo::id).collect(Collectors.toSet());
    }

    /** Mã của mọi tài khoản trong nhóm, kể cả tài khoản khóa, ngừng hoặc không phải học viên. */
    public List<String> teamMemberIds(Long teamId) {
        return users.findIdsByTeamId(teamId);
    }

    /** Lọc đủ điều kiện học tại query và trả tối đa 501 để bên gọi phát hiện vượt ngưỡng 500. */
    public List<Person> learners(String kind, Collection<String> userIds, Collection<Long> orgIds, Long teamId) {
        if ("user".equals(kind) && userIds.isEmpty()) {
            return List.of();
        }
        return candidates(kind, userIds, orgIds, teamId, 501);
    }

    /**
     * Học viên đủ điều kiện học (cùng điều kiện với {@link #learners}) trong một nhóm, đơn vị hoặc toàn hệ thống
     * (kind = "all") để xếp hạng. Trả tối đa limit + 1 người để bên gọi phát hiện phạm vi vượt giới hạn.
     */
    public List<Person> rankableLearners(String kind, Collection<Long> orgIds, Long teamId, int limit) {
        return candidates(kind, Set.of(), orgIds, teamId, limit + 1);
    }

    private List<Person> candidates(String kind, Collection<String> userIds, Collection<Long> orgIds, Long teamId,
                                    int size) {
        var ids = userIds.isEmpty() ? Set.of("__no_user__") : userIds;
        var orgs = orgIds.isEmpty() ? Set.of(-1L) : orgIds;
        return users.findLearningCandidates(kind, ids, orgs, teamId, PageRequest.of(0, size)).stream()
            .map(u -> new Person(u.getId(), u.getFullName(), u.getOrgId(), u.getTeamId())).toList();
    }
}
