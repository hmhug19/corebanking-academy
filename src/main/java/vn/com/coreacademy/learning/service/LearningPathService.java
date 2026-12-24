package vn.com.coreacademy.learning.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Actor;
import vn.com.coreacademy.learning.constants.LearningCodes.PathCourseAction;
import vn.com.coreacademy.learning.constants.LearningCodes.PathCourseBlock;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStageState;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathCourse;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathDetail;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathStage;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathSummary;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningPathRepository;
import vn.com.coreacademy.learning.repository.LearningPathRepository.CourseRow;
import vn.com.coreacademy.learning.repository.LearningPathRepository.PathRow;
import vn.com.coreacademy.learning.repository.LearningPathRepository.StageRow;

/**
 * Lộ trình học của người gọi, chỉ đọc: không giao khóa, không đặt hạn và không chặn khóa nào. Học viên thấy lộ trình đã
 * phát hành của đúng đơn vị mình, và lộ trình đã ngừng dùng mà mình đang theo hoặc đã xong; mọi lộ trình khác đều trả
 * LEARNING-NOT_FOUND để câu trả lời không lộ ra là trường hợp nào. Tiến độ tính từ các lần học, gồm cả khóa hoàn thành
 * trước khi có lộ trình.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LearningPathService {
    private final LearningPathRepository paths;
    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;

    public List<PathSummary> mine() {
        Actor actor = learner();
        return details(actor, visiblePaths(actor)).stream()
            .map(path -> new PathSummary(path.pathId(), path.name(), path.audience(), path.state(),
                path.requiredDone(), path.requiredTotal(), openStage(path.stages()) == null ? null
                    : openStage(path.stages()).name(), path.own()))
            .toList();
    }

    public PathDetail get(Long pathId) {
        Actor actor = learner();
        List<PathRow> visible = visiblePaths(actor).stream().filter(path -> path.pathId().equals(pathId)).toList();
        if (visible.isEmpty()) {
            throw new BusinessException(LearningResponseCode.NOT_FOUND);
        }
        return details(actor, visible).get(0);
    }

    private Actor learner() {
        Actor actor = access.actor();
        access.requireLearner(actor);
        return actor;
    }

    private List<PathRow> visiblePaths(Actor actor) {
        return actor.person().orgId() == null ? List.of()
            : paths.visible(actor.person().orgId(), actor.person().id());
    }

    private List<PathDetail> details(Actor actor, List<PathRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rows.stream().map(PathRow::pathId).toList();
        Long orgId = actor.person().orgId();
        Map<Long, List<PathCourse>> courses = paths
            .courses(ids, actor.person().id(), orgId, identity.activeAncestorIds(orgId)).stream()
            .collect(Collectors.groupingBy(CourseRow::stageId,
                Collectors.mapping(LearningPathService::course, Collectors.toList())));
        Map<Long, List<StageRow>> stages = paths.stages(ids, actor.person().id()).stream()
            .collect(Collectors.groupingBy(StageRow::pathId));
        Instant now = Instant.now();
        return rows.stream().map(row -> detail(row, stages.getOrDefault(row.pathId(), List.of()), courses, now))
            .toList();
    }

    private static PathDetail detail(PathRow path, List<StageRow> rows, Map<Long, List<PathCourse>> courses,
                                     Instant now) {
        List<PathStage> stages = stages(path, rows, courses, now);
        List<PathCourse> all = stages.stream().flatMap(stage -> stage.courses().stream()).toList();
        PathStage open = openStage(stages);
        String state = ProgressStatus.IN_PROGRESS;
        if (path.own() ? path.completed() : open == null && !stages.isEmpty()) {
            state = ProgressStatus.COMPLETED;
        } else if (all.stream().allMatch(course -> ProgressStatus.NOT_STARTED.equals(course.state()))) {
            state = ProgressStatus.NOT_STARTED;
        }
        return new PathDetail(path.pathId(), path.name(), path.description(), path.audience(), state,
            requiredDone(all), requiredTotal(all), open == null ? null : nextCourseId(open), path.own(), stages);
    }

    /**
     * Chặng đầu tiên chưa mở cho biết còn bao nhiêu khóa bắt buộc, hoặc sắp mở khi các chặng đang mở đã học xong mà tác
     * vụ nền chưa chạy tới.
     */
    private static List<PathStage> stages(PathRow path, List<StageRow> rows, Map<Long, List<PathCourse>> courses,
                                          Instant now) {
        List<String> states = path.own() ? storedStates(rows) : computedStates(rows, courses);
        int remaining = 0;
        for (int i = 0; i < rows.size(); i++) {
            if (PathStageState.OPEN.equals(states.get(i))) {
                List<PathCourse> items = courses.getOrDefault(rows.get(i).stageId(), List.of());
                remaining += requiredTotal(items) - requiredDone(items);
            }
        }

        List<PathStage> stages = new ArrayList<>();
        int next = states.indexOf(PathStageState.LOCKED);
        for (int i = 0; i < rows.size(); i++) {
            StageRow row = rows.get(i);
            List<PathCourse> items = courses.getOrDefault(row.stageId(), List.of());
            int done = requiredDone(items);
            int total = requiredTotal(items);
            boolean overdue = PathStageState.OPEN.equals(states.get(i)) && done < total && row.dueAt() != null
                && now.isAfter(row.dueAt());
            stages.add(new PathStage(row.stageId(), row.name(), row.description(), row.dueDays(), states.get(i), done,
                total, i == next && remaining > 0 ? remaining : null,
                i == next && remaining == 0 && path.own() && !path.completed(), row.openedAt(), row.dueAt(), overdue,
                items));
        }
        return stages;
    }

    /** Lộ trình của chính học viên: chặng đã ghi xong thì giữ xong, đã mở thì giữ mở cho tới khi được ghi xong. */
    private static List<String> storedStates(List<StageRow> rows) {
        return rows.stream().map(row -> {
            if (row.completedAt() != null) {
                return PathStageState.COMPLETED;
            }
            return row.openedAt() == null ? PathStageState.LOCKED : PathStageState.OPEN;
        }).toList();
    }

    /**
     * Lộ trình tham khảo: chặng xong khi mọi khóa bắt buộc đã xong; chặng chưa xong đầu tiên là chặng đang mở, các
     * chặng chưa xong còn lại chưa mở. Chặng sau có thể xong trước vì khóa học được bằng nguồn khác vẫn được tính.
     */
    private static List<String> computedStates(List<StageRow> rows, Map<Long, List<PathCourse>> courses) {
        List<String> states = new ArrayList<>();
        for (StageRow row : rows) {
            List<PathCourse> items = courses.getOrDefault(row.stageId(), List.of());
            if (requiredDone(items) == requiredTotal(items)) {
                states.add(PathStageState.COMPLETED);
            } else {
                states.add(states.contains(PathStageState.OPEN) ? PathStageState.LOCKED : PathStageState.OPEN);
            }
        }
        return states;
    }

    private static PathCourse course(CourseRow row) {
        String state = ProgressStatus.NOT_STARTED;
        BigDecimal percent = null;
        if (row.completedOnce()) {
            state = ProgressStatus.COMPLETED;
            percent = BigDecimal.valueOf(100);
        } else if (ProgressStatus.IN_PROGRESS.equals(row.status())) {
            state = ProgressStatus.IN_PROGRESS;
            percent = row.progressPercent();
        }
        String action = action(row);
        return new PathCourse(row.courseId(), row.title(), row.required(), state, percent, row.completedAt(), action,
            action == null ? blockedReason(row) : null);
    }

    private static String action(CourseRow row) {
        if (!row.courseAvailable()) {
            return null;
        }
        if (row.enrollmentId() == null) {
            return row.selfEnrollAllowed() && row.optional() ? PathCourseAction.ENROLL : null;
        }
        return row.assignedNow() || (row.selfEnrolled() && row.selfEnrollAllowed()) ? PathCourseAction.STUDY : null;
    }

    private static String blockedReason(CourseRow row) {
        if (row.courseAvailable() && row.enrollmentId() == null && row.discoverable()) {
            return PathCourseBlock.AWAITING_ASSIGNMENT;
        }
        return row.courseAvailable() && row.assignedLater() ? PathCourseBlock.NOT_STARTED_YET
            : PathCourseBlock.UNAVAILABLE;
    }

    /** Khóa chưa xong học được ngay: bắt buộc trước tự chọn, đang học trước chưa học, rồi theo thứ tự lộ trình. */
    private static Long nextCourseId(PathStage open) {
        return open.courses().stream()
            .filter(course -> course.action() != null && !ProgressStatus.COMPLETED.equals(course.state()))
            .min(Comparator.comparing((PathCourse course) -> !course.required())
                .thenComparing(course -> !ProgressStatus.IN_PROGRESS.equals(course.state())))
            .map(PathCourse::courseId).orElse(null);
    }

    private static PathStage openStage(List<PathStage> stages) {
        return stages.stream().filter(stage -> PathStageState.OPEN.equals(stage.state())).findFirst().orElse(null);
    }

    private static int requiredDone(List<PathCourse> courses) {
        return (int) courses.stream()
            .filter(course -> course.required() && ProgressStatus.COMPLETED.equals(course.state())).count();
    }

    private static int requiredTotal(List<PathCourse> courses) {
        return (int) courses.stream().filter(PathCourse::required).count();
    }
}
