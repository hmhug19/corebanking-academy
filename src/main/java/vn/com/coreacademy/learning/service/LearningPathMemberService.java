package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.identity.service.LearningIdentityService.TeamInfo;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathMember;
import vn.com.coreacademy.learning.entity.LearningPathStage;
import vn.com.coreacademy.learning.entity.LearningPathStageProgress;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository.PathCourseRow;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository.PathUser;
import vn.com.coreacademy.learning.repository.LearningRepository;
import vn.com.coreacademy.learning.service.PathAssignmentService.OwnedPath;
import vn.com.coreacademy.learning.service.PathAssignmentService.Terms;

/**
 * Ai thuộc lộ trình của nhóm, ở trạng thái nào và chặng nào đã mở cho họ. Tác vụ nền gọi {@link #reconcileAll}; mỗi
 * người được xử lý trong một transaction riêng vì giao khóa và lưu tiến độ dùng chung một khóa ghi toàn hệ thống.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LearningPathMemberService {
    /** LearningIdentityService.learners trả tối đa 501 người mỗi lần hỏi. */
    private static final int LEARNER_BATCH = 500;

    private static final String AUDIT_ENTITY = "learning_path_member";

    private final LearningRepository repository;
    private final LearningPathAdminRepository paths;
    private final LearningPathMemberRepository members;
    private final PathAssignmentService assignments;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;
    private final IdentityAuditService audit;
    private final TransactionTemplate transaction;

    /**
     * Kết quả một lượt: số người mới vừa được giao lộ trình, số chặng vừa mở (kể cả chặng đã xong sẵn và được đi qua)
     * và số người gặp lỗi, sẽ được thử lại ở lượt sau.
     */
    public record RunResult(int added, int opened, int failed) {
        private static final RunResult NONE = new RunResult(0, 0, 0);

        private RunResult plus(RunResult other) {
            return new RunResult(added + other.added, opened + other.opened, failed + other.failed);
        }
    }

    /**
     * Một lượt của tác vụ nền: nhận người mới, rồi đưa người đang theo sang chặng tiếp theo. Chạy lại không tạo thêm
     * gì, kể cả khi hai lượt chạy cùng lúc. Lỗi của một người được ghi log và không dừng những người còn
     * lại. Không gọi bên trong một transaction.
     */
    public RunResult reconcileAll(Instant now) {
        RunResult result = forEach(members.withoutMember(), user -> join(user, now))
            .plus(forEach(members.needingWork(), user -> follow(user, now)));
        if (!RunResult.NONE.equals(result)) {
            log.info("Learning path run finished added={} opened={} failed={}", result.added(), result.opened(),
                result.failed());
        }
        return result;
    }

    private RunResult forEach(List<PathUser> candidates, Function<PathUser, RunResult> step) {
        RunResult result = RunResult.NONE;
        for (PathUser candidate : learners(candidates)) {
            try {
                result = result.plus(transaction.execute(status -> step.apply(candidate)));
            } catch (RuntimeException exception) {
                result = result.plus(new RunResult(0, 0, 1));
                log.error("Learning path member failed pathId={} userId={} type={}", candidate.pathId(),
                    candidate.userId(), exception.getClass().getName());
                log.debug("Learning path member failure detail", exception);
            }
        }
        return result;
    }

    /**
     * Giữ lại người đủ điều kiện được giao học. Người chưa đổi mật khẩu tạm vì vậy chờ đến lượt sau khi đổi, và hạn chỉ
     * tính từ lúc đó. Nhóm hoặc đơn vị đã ngưng thì bỏ qua.
     */
    private List<PathUser> learners(List<PathUser> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<Long> teams = identity.activeTeams(false, Set.of(),
            candidates.stream().map(PathUser::teamId).collect(Collectors.toSet())).stream()
            .map(TeamInfo::id).collect(Collectors.toSet());

        List<PathUser> found = new ArrayList<>();
        for (int from = 0; from < candidates.size(); from += LEARNER_BATCH) {
            List<PathUser> batch = candidates.subList(from, Math.min(from + LEARNER_BATCH, candidates.size()));
            Set<String> learners = identity.learners(TargetType.USER, batch.stream().map(PathUser::userId).toList(),
                List.of(), null).stream().map(Person::id).collect(Collectors.toSet());
            batch.stream().filter(user -> teams.contains(user.teamId()) && learners.contains(user.userId()))
                .forEach(found::add);
        }
        return found;
    }

    /**
     * Giao lộ trình đang dùng cho một người mới. Danh sách cần xét được đọc trước khi giữ khóa nên mọi điều kiện phải
     * đọc lại ở đây, như ở {@link #follow}.
     */
    private RunResult join(PathUser candidate, Instant now) {
        lock.acquire();
        LearningPath path = repository.require(LearningPath.class, candidate.pathId());
        if (!PathStatus.PUBLISHED.equals(path.getStatus())
            || members.find(path.getId(), candidate.userId()).isPresent()
            || !isLearnerOf(path, candidate.userId())) {
            return RunResult.NONE;
        }
        return new RunResult(1, start(path, candidate.userId(), now, PathAssignmentService.SYSTEM), 0);
    }

    /** Đưa một người đang theo đi tiếp; lộ trình đã ngừng dùng vẫn đi tiếp được cho tới khi xong. */
    private RunResult follow(PathUser candidate, Instant now) {
        lock.acquire();
        LearningPath path = repository.require(LearningPath.class, candidate.pathId());
        LearningPathMember member = members.find(path.getId(), candidate.userId()).orElse(null);
        if (member == null || !PathMemberState.ACTIVE.equals(member.getState())
            || !isLearnerOf(path, candidate.userId())) {
            return RunResult.NONE;
        }
        int opened = advance(path, member, now, PathAssignmentService.SYSTEM);
        log.info("Learning path member updated pathId={} userId={} opened={} state={}", path.getId(),
            member.getUserId(), opened, member.getState());
        return new RunResult(0, opened, 0);
    }

    private boolean isLearnerOf(LearningPath path, String userId) {
        return identity.learners(TargetType.USER, List.of(userId), List.of(), null).stream()
            .anyMatch(person -> Objects.equals(person.teamId(), path.getOwnerTeamId())
                && Objects.equals(person.orgId(), path.getOwnerOrgId()));
    }

    /** Bắt đầu lộ trình cho một người chưa từng có dòng thành viên và mở chặng đầu tiên. Trả số chặng vừa mở. */
    private int start(LearningPath path, String userId, Instant now, String actor) {
        LearningPathMember member = new LearningPathMember();
        member.setPathId(path.getId());
        member.setUserId(userId);
        member.setState(PathMemberState.ACTIVE);
        member.setStartedAt(now);
        repository.save(member, actor);
        audit.record(actor, AuditAction.PATH_MEMBER_STARTED, AUDIT_ENTITY, member.getId().toString(),
            path.getOwnerOrgId(), Map.of("pathId", path.getId(), "userId", userId));

        return advance(path, member, now, actor);
    }

    /**
     * Ghi các chặng vừa xong rồi, khi không còn chặng nào đang học, mở chặng tiếp theo; chặng đã xong sẵn được ghi và
     * đi qua ngay trong lượt này. Hết chặng thì lộ trình hoàn thành. Trả số chặng vừa mở.
     */
    private int advance(LearningPath path, LearningPathMember member, Instant now, String actor) {
        List<LearningPathStage> stages = paths.stages(path.getId());
        Map<Long, List<PathCourseRow>> courses = paths.courseRows(path.getId(), path.getOwnerOrgId()).stream()
            .collect(Collectors.groupingBy(PathCourseRow::stageId));
        Set<Long> completed = members.completedCourses(path.getId(), member.getUserId());
        Set<Long> unfinished = courses.values().stream().flatMap(List::stream)
            .filter(course -> course.required() && !completed.contains(course.courseId()))
            .map(PathCourseRow::stageId).collect(Collectors.toSet());
        Map<Long, LearningPathStageProgress> progress = members.stageProgress(member.getId()).stream()
            .collect(Collectors.toMap(LearningPathStageProgress::getStageId, Function.identity()));

        boolean studying = false;
        for (LearningPathStage stage : stages) {
            LearningPathStageProgress current = progress.get(stage.getId());
            if (current != null && current.getCompletedAt() == null) {
                if (unfinished.contains(stage.getId())) {
                    studying = true;
                } else {
                    current.setCompletedAt(now);
                    repository.save(current, actor);
                }
            }
        }

        int opened = 0;
        for (LearningPathStage stage : stages) {
            if (!studying && !progress.containsKey(stage.getId())) {
                studying = unfinished.contains(stage.getId());
                progress.put(stage.getId(), openStage(member, stage, now, studying ? null : now, actor));
                opened++;
            }
        }

        OwnedPath owned = new OwnedPath(path.getId(), path.getOwnerOrgId(), path.getOwnerTeamId());
        for (LearningPathStageProgress stage : progress.values()) {
            courses.getOrDefault(stage.getStageId(), List.of()).stream()
                .filter(course -> course.issue() == null && !completed.contains(course.courseId()))
                .forEach(course -> assignments.assign(owned, course.courseId(), member.getUserId(),
                    terms(course, stage), now, actor));
        }

        if (!studying) {
            member.setState(PathMemberState.COMPLETED);
            member.setEndedAt(now);
            repository.save(member, actor);
        }
        return opened;
    }

    private LearningPathStageProgress openStage(LearningPathMember member, LearningPathStage stage, Instant now,
                                                Instant completedAt, String actor) {
        LearningPathStageProgress progress = new LearningPathStageProgress();
        progress.setPathMemberId(member.getId());
        progress.setStageId(stage.getId());
        progress.setOpenedAt(now);
        progress.setDueAt(dueAt(now, stage.getDueDays()));
        progress.setCompletedAt(completedAt);
        return repository.save(progress, actor);
    }

    /**
     * Khóa bắt buộc theo hạn của chặng, kể cả khi khóa chỉ giao được sau lúc chặng mở. Khóa tự chọn không có hạn; chặng
     * đã xong không tạo thêm nghĩa vụ nên khóa còn lại của nó cũng là tự chọn.
     */
    private static Terms terms(PathCourseRow course, LearningPathStageProgress stage) {
        return course.required() && stage.getCompletedAt() == null
            ? new Terms(Requirement.MANDATORY, stage.getDueAt()) : new Terms(Requirement.OPTIONAL, null);
    }

    /** Cuối ngày thứ dueDays sau ngày mở, theo ngày lịch Việt Nam; null khi chặng không đặt số ngày. */
    private static Instant dueAt(Instant openedAt, Integer dueDays) {
        return dueDays == null ? null : LearningActivityService.localDate(openedAt).plusDays(dueDays)
            .atTime(LocalTime.of(23, 59, 59)).atZone(LearningActivityService.ZONE).toInstant();
    }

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