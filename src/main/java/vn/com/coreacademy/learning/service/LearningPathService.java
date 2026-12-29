package vn.com.coreacademy.learning.service;

import java.math.BigDecimal;
import java.time.Instant;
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
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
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
import vn.com.coreacademy.learning.service.PathProgress.Following;
import vn.com.coreacademy.learning.service.PathProgress.RequiredCount;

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
        Person person = learner();
        return details(person, visiblePaths(person)).stream()
            .map(path -> new PathSummary(path.pathId(), path.name(), path.audience(), path.state(),
                path.requiredDone(), path.requiredTotal(), openStage(path.stages()) == null ? null
                    : openStage(path.stages()).name(), path.own()))
            .toList();
    }

    public PathDetail get(Long pathId) {
        Person person = learner();
        List<PathRow> visible = visiblePaths(person).stream().filter(path -> path.pathId().equals(pathId)).toList();
        if (visible.isEmpty()) {
            throw new BusinessException(LearningResponseCode.NOT_FOUND);
        }
        return details(person, visible).get(0);
    }

    /**
     * Lộ trình một người đang theo hoặc đã xong, đúng như chính họ thấy; bỏ lộ trình họ chỉ được xem tham khảo. Không
     * kiểm quyền: bên gọi phải xác nhận trước rằng caller được xem người này.
     */
    List<PathDetail> followedBy(Person person) {
        return details(person, visiblePaths(person).stream().filter(PathRow::own).toList());
    }

    /** Chặng đang mở đầu tiên; null khi chưa mở chặng nào tiếp theo hoặc đã xong lộ trình. */
    static PathStage currentStage(PathDetail path) {
        return openStage(path.stages());
    }

    private Person learner() {
        Actor actor = access.actor();
        access.requireLearner(actor);
        return actor.person();
    }

    private List<PathRow> visiblePaths(Person person) {
        return person.orgId() == null ? List.of() : paths.visible(person.orgId(), person.id());
    }

    private List<PathDetail> details(Person person, List<PathRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rows.stream().map(PathRow::pathId).toList();
        Long orgId = person.orgId();
        Map<Long, List<PathCourse>> courses = paths
            .courses(ids, person.id(), orgId, identity.activeAncestorIds(orgId)).stream()
            .collect(Collectors.groupingBy(CourseRow::stageId,
                Collectors.mapping(LearningPathService::course, Collectors.toList())));
        Map<Long, List<StageRow>> stages = paths.stages(ids, person.id()).stream()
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

    private static List<PathStage> stages(PathRow path, List<StageRow> rows, Map<Long, List<PathCourse>> all,
                                          Instant now) {
        Map<Long, List<PathCourse>> courses = rows.stream().collect(Collectors.toMap(StageRow::stageId,
            row -> all.getOrDefault(row.stageId(), List.of()).stream().map(course -> forStage(row, course)).toList()));
        Map<Long, RequiredCount> counts = courses.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
            entry -> new RequiredCount(requiredDone(entry.getValue()), requiredTotal(entry.getValue()))));
        return PathProgress.stages(rows, counts, new Following(path.own(), path.completed()), now).stream()
            .map(standing -> {
                StageRow row = standing.stage();
                return new PathStage(row.stageId(), row.name(), row.description(), row.dueDays(), standing.state(),
                    standing.required().done(), standing.required().total(), standing.remainingToUnlock(),
                    standing.openingSoon(), row.openedAt(), row.dueAt(), standing.overdue(),
                    courses.get(row.stageId()));
            }).toList();
    }

    private static PathCourse forStage(StageRow stage, PathCourse course) {
        boolean required = PathProgress.counts(stage, course.required(),
            ProgressStatus.COMPLETED.equals(course.state()));
        return new PathCourse(course.courseId(), course.title(), required, course.state(), course.progressPercent(),
            course.completedAt(), course.action(), course.blockedReason());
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
