package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathMember;
import vn.com.coreacademy.learning.repository.LearningPathRepository;
import vn.com.coreacademy.learning.repository.LearningPathRepository.CompletedCourse;
import vn.com.coreacademy.learning.repository.LearningPathRepository.OpenedStage;

/**
 * Một lần sửa lộ trình đang dùng ảnh hưởng tới ai. Xem trước và lưu thật cùng gọi lớp này nên số báo cho người quản lý
 * không lệch với số được áp dụng. Chỉ đọc; số truy vấn cố định, không theo số người.
 */
@Component
@RequiredArgsConstructor
class PathEditImpactReader {
    private final LearningPathRepository paths;
    private final LearningIdentityService identity;

    /** Phần của một chặng tạo ra nghĩa vụ; courses là mã khóa và có bắt buộc hay không. stageId null là chặng mới. */
    record StageTerms(Long stageId, Integer dueDays, Map<Long, Boolean> courses) {
        private boolean isDone(Set<Long> completed) {
            return courses.entrySet().stream().allMatch(course -> !course.getValue()
                || completed.contains(course.getKey()));
        }

        private StageTerms without(Set<Long> completed) {
            Map<Long, Boolean> left = new HashMap<>(courses);
            left.keySet().removeAll(completed);
            return new StageTerms(stageId, dueDays, left);
        }
    }

    /**
     * affected: người đang theo có phần chưa học xong bị thay đổi. settling: người đã học xong một chặng mà tác vụ nền
     * chưa ghi; phải ghi trước khi đổi cây, nếu không khóa mới thêm sẽ kéo họ lại chặng đó.
     */
    record EditImpact(Set<String> affected, Set<String> settling, int requiredAdded, int requiredRemoved) {
    }

    EditImpact read(LearningPath path, List<StageTerms> current, List<StageTerms> proposed) {
        Set<Long> before = required(current);
        Set<Long> after = required(proposed);
        Set<String> affected = new HashSet<>();
        Set<String> settling = new HashSet<>();
        if (!current.equals(proposed)) {
            compare(path, current, proposed, affected, settling);
        }
        return new EditImpact(affected, settling, countOutside(after, before), countOutside(before, after));
    }

    private void compare(LearningPath path, List<StageTerms> current, List<StageTerms> proposed, Set<String> affected,
                         Set<String> settling) {
        List<LearningPathMember> members = activeLearners(path);
        if (members.isEmpty()) {
            return;
        }
        Set<Long> courses = new HashSet<>();
        current.forEach(stage -> courses.addAll(stage.courses().keySet()));
        proposed.forEach(stage -> courses.addAll(stage.courses().keySet()));
        Map<String, Set<Long>> completed = paths.completedCourses(path.getId(), courses).stream()
            .collect(Collectors.groupingBy(CompletedCourse::userId,
                Collectors.mapping(CompletedCourse::courseId, Collectors.toSet())));
        Map<Long, List<OpenedStage>> opened = paths.openedStages(List.of(path.getId())).stream()
            .collect(Collectors.groupingBy(OpenedStage::pathMemberId));

        for (LearningPathMember member : members) {
            Set<Long> done = completed.getOrDefault(member.getUserId(), Set.of());
            Map<Long, Instant> recorded = new HashMap<>();
            opened.getOrDefault(member.getId(), List.of())
                .forEach(stage -> recorded.put(stage.stageId(), stage.completedAt()));
            Set<Long> finished = current.stream().filter(stage -> recorded.containsKey(stage.stageId())
                && (recorded.get(stage.stageId()) != null || stage.isDone(done)))
                .map(StageTerms::stageId).collect(Collectors.toSet());

            List<StageTerms> remaining = remaining(current, finished, done);
            if (remaining.isEmpty() || finished.stream().anyMatch(stageId -> recorded.get(stageId) == null)) {
                settling.add(member.getUserId());
            }
            // Không còn gì phải học nghĩa là đã xong lộ trình, và lộ trình đã xong thì không bị sửa ảnh hưởng.
            if (!remaining.isEmpty() && !remaining.equals(remaining(proposed, finished, done))) {
                affected.add(member.getUserId());
            }
        }
    }

    /** Những chặng còn phải học, theo thứ tự; chặng đã xong sẵn sẽ được đi qua nên không tính. */
    private static List<StageTerms> remaining(List<StageTerms> stages, Set<Long> finished, Set<Long> completed) {
        return stages.stream().filter(stage -> !finished.contains(stage.stageId()) && !stage.isDone(completed))
            .map(stage -> stage.without(completed)).toList();
    }

    /** Người đang theo mà tác vụ nền sẽ xử lý: còn ở trong nhóm và đủ điều kiện học. */
    private List<LearningPathMember> activeLearners(LearningPath path) {
        List<LearningPathMember> members = paths.members(List.of(path.getId()), Set.of(PathMemberState.ACTIVE));
        if (members.isEmpty()) {
            return members;
        }
        Set<String> learners = identity.learners(TargetType.TEAM, Set.of(), Set.of(path.getOwnerOrgId()),
            path.getOwnerTeamId()).stream().map(Person::id).collect(Collectors.toSet());
        return members.stream().filter(member -> learners.contains(member.getUserId())).toList();
    }

    private static Set<Long> required(List<StageTerms> stages) {
        return stages.stream().flatMap(stage -> stage.courses().entrySet().stream()).filter(Map.Entry::getValue)
            .map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    private static int countOutside(Collection<Long> courses, Set<Long> others) {
        return (int) courses.stream().filter(course -> !others.contains(course)).count();
    }
}
