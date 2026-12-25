package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.entity.LearningPathMember;
import vn.com.coreacademy.learning.repository.LearningPathRepository;
import vn.com.coreacademy.learning.repository.LearningPathRepository.CompletedCourse;
import vn.com.coreacademy.learning.repository.LearningPathRepository.OpenedStage;
import vn.com.coreacademy.learning.repository.LearningPathRepository.RequiredCourse;
import vn.com.coreacademy.learning.repository.LearningPathRepository.StageRow;
import vn.com.coreacademy.learning.service.PathProgress.Following;
import vn.com.coreacademy.learning.service.PathProgress.RequiredCount;
import vn.com.coreacademy.learning.service.PathProgress.StageStanding;

/**
 * Tiến độ của nhiều thành viên cùng lúc cho người quản lý, tính bằng {@link PathProgress} như bản đồ của học viên. Số
 * truy vấn cố định, không theo số người hay số lộ trình. Người gọi đã kiểm quyền trên các lộ trình truyền vào.
 */
@Component
@RequiredArgsConstructor
class PathStandingReader {
    private final LearningPathRepository paths;

    /**
     * current là chặng đang mở; null khi đã xong mọi chặng hoặc người này không theo lộ trình. openingSoon: đã học xong
     * chặng đang mở, tác vụ nền sắp mở chặng tiếp theo.
     */
    record MemberStanding(LearningPathMember member, RequiredCount required, StageStanding current,
                          boolean openingSoon, boolean overdue) {
    }

    List<MemberStanding> members(Collection<Long> pathIds, Collection<String> states, Instant now) {
        List<LearningPathMember> members = pathIds.isEmpty() ? List.of() : paths.members(pathIds, states);
        if (members.isEmpty()) {
            return List.of();
        }
        Map<Long, List<StageRow>> stages = paths.stages(pathIds).stream()
            .collect(Collectors.groupingBy(StageRow::pathId));
        Map<Long, List<RequiredCourse>> required = paths.requiredCourses(pathIds).stream()
            .collect(Collectors.groupingBy(RequiredCourse::stageId));
        Set<CompletedCourse> completed = Set.copyOf(paths.completedCourses(pathIds));
        Map<Long, Map<Long, OpenedStage>> opened = paths.openedStages(pathIds).stream()
            .collect(Collectors.groupingBy(OpenedStage::pathMemberId,
                Collectors.toMap(OpenedStage::stageId, Function.identity())));

        return members.stream().map(member -> standing(member, stages.getOrDefault(member.getPathId(), List.of()),
            required, completed, opened.getOrDefault(member.getId(), Map.of()), now)).toList();
    }

    private static MemberStanding standing(LearningPathMember member, List<StageRow> rows,
                                           Map<Long, List<RequiredCourse>> required, Set<CompletedCourse> completed,
                                           Map<Long, OpenedStage> opened, Instant now) {
        boolean own = LearningPathRepository.OWN_STATES.contains(member.getState());
        List<StageRow> dated = rows.stream().map(row -> own ? dated(row, opened.get(row.stageId())) : row).toList();
        Map<Long, RequiredCount> counts = dated.stream().collect(Collectors.toMap(StageRow::stageId, row -> {
            List<Boolean> done = required.getOrDefault(row.stageId(), List.of()).stream()
                .map(course -> completed.contains(new CompletedCourse(member.getUserId(), course.courseId())))
                .filter(finished -> PathProgress.counts(row, true, finished)).toList();
            return new RequiredCount((int) done.stream().filter(finished -> finished).count(), done.size());
        }));
        List<StageStanding> stages = PathProgress.stages(dated, counts,
            new Following(own, PathMemberState.COMPLETED.equals(member.getState())), now);
        RequiredCount total = new RequiredCount(stages.stream().mapToInt(stage -> stage.required().done()).sum(),
            stages.stream().mapToInt(stage -> stage.required().total()).sum());

        return new MemberStanding(member, total, own ? PathProgress.open(stages).orElse(null) : null,
            stages.stream().anyMatch(StageStanding::openingSoon), stages.stream().anyMatch(StageStanding::overdue));
    }

    private static StageRow dated(StageRow row, OpenedStage opened) {
        return opened == null ? row : new StageRow(row.stageId(), row.pathId(), row.name(), row.description(),
            row.dueDays(), opened.openedAt(), opened.dueAt(), opened.completedAt());
    }
}
