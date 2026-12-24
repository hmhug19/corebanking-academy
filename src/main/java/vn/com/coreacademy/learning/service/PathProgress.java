package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import vn.com.coreacademy.learning.constants.LearningCodes.PathStageState;
import vn.com.coreacademy.learning.repository.LearningPathRepository.StageRow;

/**
 * Quy tắc tính trạng thái chặng và trễ hạn, dùng chung cho bản đồ của học viên và bảng theo dõi của người quản lý để
 * hai bên luôn thấy cùng một số.
 */
final class PathProgress {
    private PathProgress() {
    }

    /** Khóa bắt buộc đã xong trên tổng số khóa bắt buộc của một chặng. */
    record RequiredCount(int done, int total) {
        static final RequiredCount NONE = new RequiredCount(0, 0);

        private int remaining() {
            return total - done;
        }
    }

    /**
     * Quan hệ của một người với lộ trình. own: đang theo hoặc đã xong, nên trạng thái chặng lấy từ chặng đã lưu; ngược
     * lại lộ trình chỉ để tham khảo và trạng thái chặng tính từ khóa đã xong.
     */
    record Following(boolean own, boolean completed) {
    }

    /** remainingToUnlock và openingSoon chỉ có ở chặng chưa mở đầu tiên. */
    record StageStanding(StageRow stage, String state, RequiredCount required, Integer remainingToUnlock,
                         boolean openingSoon, boolean overdue) {
    }

    /**
     * Khóa có tính vào số khóa bắt buộc của người này không: khóa bắt buộc thêm vào chặng đã ghi xong chỉ là tự chọn với
     * họ, vì chặng đã xong thì giữ xong.
     */
    static boolean counts(StageRow stage, boolean required, boolean completed) {
        return required && (completed || stage.completedAt() == null);
    }

    /**
     * Chặng đầu tiên chưa mở cho biết còn bao nhiêu khóa bắt buộc, hoặc sắp mở khi các chặng đang mở đã học xong mà tác
     * vụ nền chưa chạy tới. Người đã xong lộ trình chỉ thấy những chặng họ đã đi qua: chặng thêm sau đó không thuộc
     * lộ trình của họ.
     */
    static List<StageStanding> stages(List<StageRow> all, Map<Long, RequiredCount> counts, Following following,
                                      Instant now) {
        List<StageRow> rows = following.completed() ? all.stream().filter(row -> row.openedAt() != null).toList() : all;
        List<String> states = following.own() ? storedStates(rows) : computedStates(rows, counts);
        int remaining = 0;
        for (int i = 0; i < rows.size(); i++) {
            if (PathStageState.OPEN.equals(states.get(i))) {
                remaining += count(rows.get(i), counts).remaining();
            }
        }

        List<StageStanding> stages = new ArrayList<>();
        int next = states.indexOf(PathStageState.LOCKED);
        for (int i = 0; i < rows.size(); i++) {
            StageRow row = rows.get(i);
            RequiredCount count = count(row, counts);
            boolean overdue = PathStageState.OPEN.equals(states.get(i)) && count.remaining() > 0
                && row.dueAt() != null && now.isAfter(row.dueAt());
            stages.add(new StageStanding(row, states.get(i), count, i == next && remaining > 0 ? remaining : null,
                i == next && remaining == 0 && following.own() && !following.completed(), overdue));
        }
        return stages;
    }

    /** Chặng đang mở đầu tiên. */
    static Optional<StageStanding> open(List<StageStanding> stages) {
        return stages.stream().filter(stage -> PathStageState.OPEN.equals(stage.state())).findFirst();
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
    private static List<String> computedStates(List<StageRow> rows, Map<Long, RequiredCount> counts) {
        List<String> states = new ArrayList<>();
        for (StageRow row : rows) {
            if (count(row, counts).remaining() == 0) {
                states.add(PathStageState.COMPLETED);
            } else {
                states.add(states.contains(PathStageState.OPEN) ? PathStageState.LOCKED : PathStageState.OPEN);
            }
        }
        return states;
    }

    private static RequiredCount count(StageRow row, Map<Long, RequiredCount> counts) {
        return counts.getOrDefault(row.stageId(), RequiredCount.NONE);
    }
}
