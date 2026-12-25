package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import vn.com.coreacademy.common.dto.FieldViolation;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathMember;
import vn.com.coreacademy.learning.entity.LearningPathStage;
import vn.com.coreacademy.learning.entity.LearningPathStageProgress;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository.PathCourseRow;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository.PathUser;
import vn.com.coreacademy.learning.repository.LearningRepository;
import vn.com.coreacademy.learning.service.PathAssignmentService.OwnedPath;
import vn.com.coreacademy.learning.service.PathAssignmentService.Terms;

import static vn.com.coreacademy.learning.repository.LearningPathRepository.OWN_STATES;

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
    private static final String LEFT_REASON = "Không còn ở trong nhóm.";

    private static final String REMOVED_REASON = "Khóa không còn trong các chặng đã mở của lộ trình.";

    private final LearningRepository repository;
    private final LearningPathAdminRepository paths;
    private final LearningPathMemberRepository members;
    private final PathAssignmentService assignments;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;
    private final IdentityAuditService audit;
    private final TransactionTemplate transaction;

    /**
     * Kết quả một lượt: số người mới vừa được giao lộ trình, số người trở lại nhóm và đi tiếp, số người đang theo vừa
     * được cập nhật (sang chặng mới, hoàn thành, hoặc giao thêm, thu hồi, đổi hạn khóa), số chặng vừa mở (kể cả chặng đã
     * xong sẵn và được đi qua), số người dừng vì rời nhóm và số người gặp lỗi, sẽ được thử lại ở lượt sau.
     */
    public record RunResult(int added, int returned, int updated, int opened, int stopped, int failed) {
        private static final RunResult NONE = new RunResult(0, 0, 0, 0, 0, 0);

        private RunResult plus(RunResult other) {
            return new RunResult(added + other.added, returned + other.returned, updated + other.updated,
                opened + other.opened, stopped + other.stopped, failed + other.failed);
        }
    }

    /**
     * Một lượt của tác vụ nền: dừng lộ trình của người đã rời nhóm, nhận người mới và người trở lại, rồi đưa người đang
     * theo sang chặng tiếp theo. Dừng trước để người chuyển nhóm không có hạn của hai lộ trình cùng lúc. Chạy lại không
     * tạo thêm gì, kể cả khi hai lượt chạy cùng lúc. Lỗi của một người được ghi log và không dừng những người còn lại.
     * Không gọi bên trong một transaction.
     */
    public RunResult reconcileAll(Instant now) {
        RunResult result = forEach(members.leavers(), user -> leave(user, now))
            .plus(forEach(learners(members.withoutMember()), user -> join(user, now)))
            .plus(forEach(learners(members.returners(null)), user -> resume(user, now)))
            .plus(forEach(learners(members.needingWork()), user -> follow(user, now)));
        if (!RunResult.NONE.equals(result)) {
            log.info("Learning path run finished added={} returned={} updated={} opened={} stopped={} failed={}",
                result.added(), result.returned(), result.updated(), result.opened(), result.stopped(),
                result.failed());
        }
        return result;
    }

    private RunResult forEach(List<PathUser> candidates, Function<PathUser, RunResult> step) {
        RunResult result = RunResult.NONE;
        for (PathUser candidate : candidates) {
            try {
                result = result.plus(transaction.execute(status -> step.apply(candidate)));
            } catch (RuntimeException exception) {
                result = result.plus(new RunResult(0, 0, 0, 0, 0, 1));
                log.error("Learning path member failed pathId={} userId={} type={}", candidate.pathId(),
                    candidate.userId(), exception.getClass().getName());
                log.debug("Learning path member failure detail", exception);
            }
        }
        return result;
    }

    /**
     * Giữ lại người đủ điều kiện được giao học. Người chưa đổi mật khẩu tạm vì vậy chờ đến lượt sau khi đổi, và hạn chỉ
     * tính từ lúc đó. Nhóm, đơn vị hoặc cấp trên đã ngưng thì bỏ qua vì không giao khóa được.
     */
    private List<PathUser> learners(List<PathUser> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<Long> teams = identity.operatingTeamIds(
            candidates.stream().map(PathUser::teamId).collect(Collectors.toSet()));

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
            || !members.followingAnother(path, List.of(candidate.userId())).isEmpty()
            || !isLearnerOf(path, candidate.userId())) {
            return RunResult.NONE;
        }
        return new RunResult(1, 0, 0, start(path, candidate.userId(), now, PathAssignmentService.SYSTEM), 0, 0);
    }

    /** Dừng lộ trình của người đã chuyển nhóm hoặc đơn vị, kể cả khi tài khoản đang bị khóa. */
    private RunResult leave(PathUser candidate, Instant now) {
        lock.acquire();
        LearningPath path = repository.require(LearningPath.class, candidate.pathId());
        LearningPathMember member = members.find(path.getId(), candidate.userId()).orElse(null);
        if (member == null || !PathMemberState.ACTIVE.equals(member.getState())
            || identity.person(candidate.userId()).filter(person -> belongsTo(path, person)).isPresent()) {
            return RunResult.NONE;
        }
        stop(path, member, PathMemberState.LEFT, LEFT_REASON, now, PathAssignmentService.SYSTEM);
        return new RunResult(0, 0, 0, 0, 1, 0);
    }

    /** Người trở lại nhóm đi tiếp lộ trình cũ với các chặng và hạn đã lưu. */
    private RunResult resume(PathUser candidate, Instant now) {
        lock.acquire();
        LearningPath path = repository.require(LearningPath.class, candidate.pathId());
        if (!members.returners(candidate.userId()).contains(candidate) || !isLearnerOf(path, candidate.userId())) {
            return RunResult.NONE;
        }
        LearningPathMember member = members.find(path.getId(), candidate.userId()).orElseThrow();
        return new RunResult(0, 1, 0, activate(path, member, now, PathAssignmentService.SYSTEM), 0, 0);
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
        return new RunResult(0, 0, 1, opened, 0, 0);
    }

    private boolean isLearnerOf(LearningPath path, String userId) {
        return !learnersOf(path, List.of(userId)).isEmpty();
    }

    /** Những người trong số này đủ điều kiện học và đang ở trong nhóm của lộ trình; tối đa {@link #LEARNER_BATCH}. */
    private Set<String> learnersOf(LearningPath path, List<String> userIds) {
        return identity.learners(TargetType.USER, userIds, List.of(), null).stream()
            .filter(person -> belongsTo(path, person)).map(Person::id).collect(Collectors.toSet());
    }

    private static boolean belongsTo(LearningPath path, Person person) {
        return Objects.equals(person.teamId(), path.getOwnerTeamId())
            && Objects.equals(person.orgId(), path.getOwnerOrgId());
    }

    /**
     * Người quản lý giao lộ trình cho những người đang ở trong nhóm. Người đang theo hoặc đã xong không đổi gì. Có một
     * người không đủ điều kiện, hoặc còn đang theo lộ trình khác của nhóm, thì không giao cho ai. Trả số người vừa được
     * giao.
     */
    @Transactional
    public int give(LearningPath path, List<String> userIds, Instant now, String actor) {
        lock.acquire();
        Map<String, LearningPathMember> known = members.findAll(path.getId(), userIds).stream()
            .collect(Collectors.toMap(LearningPathMember::getUserId, Function.identity()));
        Set<String> learners = learnersOf(path, userIds);
        Set<String> busy = members.followingAnother(path, userIds);
        Map<String, LearningPathMember> chosen = new LinkedHashMap<>();
        List<FieldViolation> problems = new ArrayList<>();
        for (int i = 0; i < userIds.size(); i++) {
            String userId = userIds.get(i);
            LearningPathMember member = known.get(userId);
            if (member != null && OWN_STATES.contains(member.getState())) {
                continue;
            }
            if (!learners.contains(userId)) {
                problems.add(new FieldViolation("userIds[" + i + "]", "INVALID_REFERENCE",
                    "Người này không ở trong nhóm hoặc chưa đủ điều kiện học."));
            } else if (busy.contains(userId)) {
                problems.add(new FieldViolation("userIds[" + i + "]", "INVALID_STATE",
                    "Người này đang theo một lộ trình khác của nhóm."));
            } else {
                chosen.put(userId, member);
            }
        }
        if (!problems.isEmpty()) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE, problems);
        }

        chosen.forEach((userId, member) -> {
            if (member == null) {
                start(path, userId, now, actor);
            } else {
                activate(path, member, now, actor);
            }
        });
        repository.flush();
        return chosen.size();
    }

    /** Thu hồi lộ trình của một người đang theo; tác vụ nền không tự giao lại cho người bị thu hồi. */
    @Transactional
    public void withdraw(LearningPath path, String userId, String reason, Instant now, String actor) {
        lock.acquire();
        LearningPathMember member = members.find(path.getId(), userId)
            .orElseThrow(() -> new BusinessException(LearningResponseCode.NOT_FOUND));
        if (!PathMemberState.ACTIVE.equals(member.getState())) {
            throw BusinessException.field(ResponseCode.CONFLICT, "state", "INVALID_STATE",
                "Chỉ thu hồi được lộ trình của người đang theo.");
        }
        stop(path, member, PathMemberState.WITHDRAWN, reason, now, actor);
        repository.flush();
    }

    /**
     * Dừng lộ trình của một người với trạng thái kết thúc endState (withdrawn hoặc left): thu hồi những khóa lộ trình
     * đã giao mà chưa học xong. Các chặng đã mở giữ nguyên để {@link #activate} đi tiếp với đúng hạn cũ.
     */
    private void stop(LearningPath path, LearningPathMember member, String endState, String reason, Instant now,
                      String actor) {
        member.setState(endState);
        member.setEndedAt(now);
        member.setEndReason(reason);
        repository.save(member, actor);
        assignments.takeBackAll(owned(path), member.getUserId(), reason, actor);
        audit.record(actor, AuditAction.PATH_MEMBER_STOPPED, AUDIT_ENTITY, member.getId().toString(),
            path.getOwnerOrgId(), Map.of("pathId", path.getId(), "userId", member.getUserId(), "state", endState,
                "reason", reason));
    }

    /** Bắt đầu lộ trình cho một người chưa từng có dòng thành viên. Trả số chặng vừa mở. */
    private int start(LearningPath path, String userId, Instant now, String actor) {
        LearningPathMember member = new LearningPathMember();
        member.setPathId(path.getId());
        member.setUserId(userId);
        return activate(path, member, now, actor);
    }

    /**
     * Đưa một người vào trạng thái đang theo rồi để {@link #advance} mở chặng và giao khóa. Người từng theo đi tiếp các
     * chặng đã lưu, giữ nguyên lúc mở và hạn. Trả số chặng vừa mở.
     */
    private int activate(LearningPath path, LearningPathMember member, Instant now, String actor) {
        member.setState(PathMemberState.ACTIVE);
        if (member.getStartedAt() == null) {
            member.setStartedAt(now);
        }
        member.setEndedAt(null);
        member.setEndReason(null);
        repository.save(member, actor);
        audit.record(actor, AuditAction.PATH_MEMBER_STARTED, AUDIT_ENTITY, member.getId().toString(),
            path.getOwnerOrgId(), Map.of("pathId", path.getId(), "userId", member.getUserId()));

        return advance(path, member, now, actor);
    }

    /**
     * Ghi các chặng vừa xong rồi, khi không còn chặng nào đang học, mở chặng tiếp theo; chặng đã xong sẵn được ghi và
     * đi qua ngay trong lượt này. Hết chặng thì lộ trình hoàn thành. Trả số chặng vừa mở.
     * <p>
     * Cũng đưa người đang theo về khớp lộ trình vừa sửa: hạn của chặng đang mở tính lại từ ngày mở, chặng mới nằm trước
     * chặng đang học được mở luôn, khóa không còn trong chặng đã mở bị thu hồi. Chặng đã ghi xong không mở lại. Mọi sai
     * lệch sửa ở đây phải được LearningPathMemberRepository.needingWork nhận ra, và ngược lại.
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

        int lastStudied = -1;
        for (int i = 0; i < stages.size(); i++) {
            LearningPathStage stage = stages.get(i);
            LearningPathStageProgress current = progress.get(stage.getId());
            if (current != null && current.getCompletedAt() == null) {
                if (unfinished.contains(stage.getId())) {
                    lastStudied = i;
                    reschedule(current, stage, actor);
                } else {
                    current.setCompletedAt(now);
                    repository.save(current, actor);
                }
            }
        }

        boolean studying = lastStudied >= 0;
        int opened = 0;
        for (int i = 0; i < stages.size(); i++) {
            LearningPathStage stage = stages.get(i);
            if ((!studying || i < lastStudied) && !progress.containsKey(stage.getId())) {
                boolean toStudy = unfinished.contains(stage.getId());
                progress.put(stage.getId(), openStage(member, stage, now, toStudy ? null : now, actor));
                studying |= toStudy;
                opened++;
            }
        }

        assign(path, member, progress.values(), courses, completed, now, actor);

        if (!studying) {
            member.setState(PathMemberState.COMPLETED);
            member.setEndedAt(now);
            repository.save(member, actor);
        }
        return opened;
    }

    /** Giao khóa của các chặng đã mở và thu hồi khóa lộ trình từng giao mà nay không còn nằm trong chặng nào đã mở. */
    private void assign(LearningPath path, LearningPathMember member, Collection<LearningPathStageProgress> opened,
                        Map<Long, List<PathCourseRow>> courses, Set<Long> completed, Instant now, String actor) {
        Set<Long> current = opened.stream()
            .flatMap(stage -> courses.getOrDefault(stage.getStageId(), List.of()).stream())
            .map(PathCourseRow::courseId).collect(Collectors.toSet());
        assignments.takeBackOthers(owned(path), member.getUserId(), current, REMOVED_REASON, actor);

        for (LearningPathStageProgress stage : opened) {
            for (PathCourseRow course : courses.getOrDefault(stage.getStageId(), List.of())) {
                if (completed.contains(course.courseId())) {
                    continue;
                }
                Terms terms = terms(course, stage);
                if (course.issue() == null) {
                    assignments.assign(owned(path), course.courseId(), member.getUserId(), terms, now, actor);
                } else {
                    // Khóa tạm dừng không giao mới được, nhưng lượt đã giao vẫn phải theo hạn và yêu cầu mới.
                    assignments.changeTerms(owned(path), member.getUserId(), List.of(course.courseId()), terms, actor);
                }
            }
        }
    }

    private void reschedule(LearningPathStageProgress progress, LearningPathStage stage, String actor) {
        Instant dueAt = dueAt(progress.getOpenedAt(), stage.getDueDays());
        if (!Objects.equals(progress.getDueAt(), dueAt)) {
            progress.setDueAt(dueAt);
            repository.save(progress, actor);
        }
    }

    /**
     * Ghi tiến độ của những người này như tác vụ nền vừa chạy, để lộ trình sắp sửa không kéo họ lại chặng đã học xong.
     * Gọi trong transaction đang giữ khóa ghi, trước khi đổi chặng và khóa.
     */
    void settle(LearningPath path, Collection<String> userIds, Instant now, String actor) {
        for (String userId : userIds) {
            members.find(path.getId(), userId).ifPresent(member -> advance(path, member, now, actor));
        }
        repository.flush();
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

    private static OwnedPath owned(LearningPath path) {
        return new OwnedPath(path.getId(), path.getOwnerOrgId(), path.getOwnerTeamId());
    }

    /**
     * Cuối ngày thứ dueDays sau ngày mở, theo ngày lịch Việt Nam; null khi chặng không đặt số ngày. Đổi cách tính thì
     * đổi cả câu so hạn trong LearningPathMemberRepository.needingWork, nếu không mọi người bị xét lại mãi.
     */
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
