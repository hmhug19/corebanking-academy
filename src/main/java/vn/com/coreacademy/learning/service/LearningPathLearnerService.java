package vn.com.coreacademy.learning.service;

import java.text.Collator;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.common.dto.PageResponse;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.common.web.PageQuery;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Actor;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.GivePathResult;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.PathLearner;
import vn.com.coreacademy.learning.dto.LearningPathRequests.GivePath;
import vn.com.coreacademy.learning.dto.LearningPathRequests.WithdrawPath;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository;
import vn.com.coreacademy.learning.service.PathStandingReader.MemberStanding;

/** Người học của lộ trình nhóm: theo dõi, giao thêm và thu hồi. Quyền như khi soạn lộ trình. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LearningPathLearnerService {
    /** Thứ tự trong bảng: người đang theo trước, người không có nghĩa vụ sau cùng. */
    private static final List<String> STATE_ORDER = List.of(PathMemberState.ACTIVE, PathMemberState.COMPLETED,
        PathMemberState.WITHDRAWN, PathMemberState.LEFT, PathMemberState.EXISTING);

    private final LearningPathAdminService paths;
    private final PathStandingReader standings;
    private final LearningPathMemberService members;
    private final LearningPathMemberRepository memberRows;
    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;

    /** null là không lọc theo điều kiện đó; assignable chỉ giữ người có thể giao thêm. */
    public record LearnerFilter(String state, boolean overdue, boolean assignable, String q) {
    }

    /**
     * Lọc và phân trang trong bộ nhớ: tiến độ và quá hạn tính bằng PathProgress nên không lọc được ở SQL, và số thành
     * viên không vượt quá số người từng ở trong một nhóm.
     */
    public PageResponse<PathLearner> learners(Long pathId, LearnerFilter filter, int page, int size) {
        LearningPath path = paths.managed(access.actor(), pathId);
        Pageable pageable = PageQuery.of(page, size, "name", Set.of("name"));

        List<String> states = filter.state() == null ? STATE_ORDER : List.of(filter.state());
        List<MemberStanding> found = standings.members(List.of(pathId), states, Instant.now());
        Map<String, String> names = identity.fullNames(found.stream().map(s -> s.member().getUserId()).toList());
        Set<String> assignable = filter.assignable() ? assignableIds(path) : null;
        String term = filter.q() == null ? "" : filter.q().strip().toLowerCase(Locale.ROOT);

        Comparator<PathLearner> order = Comparator.comparingInt(learner -> STATE_ORDER.indexOf(learner.state()));
        List<PathLearner> learners = found.stream()
            .filter(standing -> !filter.overdue() || standing.overdue())
            .filter(standing -> assignable == null || isAssignable(standing, assignable))
            .map(standing -> view(standing, names.getOrDefault(standing.member().getUserId(), "")))
            .filter(learner -> learner.fullName().toLowerCase(Locale.ROOT).contains(term)
                || learner.userId().toLowerCase(Locale.ROOT).contains(term))
            .sorted(order.thenComparing(PathLearner::fullName, Collator.getInstance(Locale.forLanguageTag("vi")))
                .thenComparing(PathLearner::userId))
            .toList();
        return PageResponse.from(new PageImpl<>(
            learners.stream().skip(pageable.getOffset()).limit(pageable.getPageSize()).toList(), pageable,
            learners.size()));
    }

    @Transactional
    public GivePathResult give(Long pathId, GivePath request) {
        Actor actor = access.actor();
        lock.acquire();
        LearningPath path = paths.managed(actor, pathId);
        if (!PathStatus.PUBLISHED.equals(path.getStatus())) {
            throw BusinessException.field(ResponseCode.CONFLICT, "status", "INVALID_STATE",
                "Chỉ giao được lộ trình đang dùng.");
        }
        return new GivePathResult(members.give(path, request.userIds(), Instant.now(), actor.person().id()));
    }

    @Transactional
    public void withdraw(Long pathId, String userId, WithdrawPath request) {
        Actor actor = access.actor();
        lock.acquire();
        LearningPath path = paths.managed(actor, pathId);
        members.withdraw(path, userId, request.reason().strip(), Instant.now(), actor.person().id());
    }

    private static boolean isAssignable(MemberStanding standing, Set<String> eligible) {
        String state = standing.member().getState();
        return !PathMemberState.ACTIVE.equals(state) && !PathMemberState.COMPLETED.equals(state)
            && eligible.contains(standing.member().getUserId());
    }

    private Set<String> assignableIds(LearningPath path) {
        Set<String> eligible = identity.learners(TargetType.TEAM, Set.of(), Set.of(path.getOwnerOrgId()),
            path.getOwnerTeamId()).stream().map(Person::id).collect(Collectors.toSet());
        eligible.removeAll(memberRows.followingAnother(path, eligible));
        return eligible;
    }

    private static PathLearner view(MemberStanding standing, String fullName) {
        var current = standing.current();
        return new PathLearner(standing.member().getUserId(), fullName, standing.member().getState(),
            current == null ? null : current.stage().name(), standing.required().done(), standing.required().total(),
            current == null ? null : current.stage().dueAt(), standing.openingSoon(), standing.overdue(),
            standing.member().getEndReason());
    }
}
