package vn.com.coreacademy.learning.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** Lộ trình học dưới góc nhìn của một học viên. Mọi trạng thái tính khi đọc từ các lần học, không lưu riêng. */
public final class LearningPathViews {
    private LearningPathViews() {
    }

    public record PathSummary(
        Long pathId,
        String name,
        @Schema(description = "Vị trí mà lộ trình hướng tới, chỉ để hiển thị; null khi chưa ghi.") String audience,
        @Schema(description = "not_started, in_progress hoặc completed.") String state,
        @Schema(description = "Số khóa bắt buộc đã xong.") int requiredDone,
        int requiredTotal,
        @Schema(description = "Tên chặng đang mở; null khi đã xong mọi chặng.") String currentStageName) {
    }

    public record PathDetail(
        Long pathId,
        String name,
        String description,
        String audience,
        @Schema(description = "not_started, in_progress hoặc completed.") String state,
        int requiredDone,
        int requiredTotal,
        @Schema(description = "Khóa nên học tiếp trong chặng đang mở; null khi không có khóa nào học được ngay.")
        Long nextCourseId,
        List<PathStage> stages) {
    }

    public record PathStage(
        Long stageId,
        String name,
        String description,
        @Schema(description = "Số ngày dự kiến, chưa phải hạn học; null khi không đặt.") Integer dueDays,
        @Schema(description = "locked, open hoặc completed. locked không chặn khóa mà học viên học được bằng nguồn khác.")
        String state,
        int requiredDone,
        int requiredTotal,
        @Schema(description = "Số khóa bắt buộc còn lại ở chặng đang mở; chỉ có ở chặng chưa mở đầu tiên sau nó.")
        Integer remainingToUnlock,
        List<PathCourse> courses) {
    }

    public record PathCourse(
        Long courseId,
        String title,
        @Schema(description = "Bắt buộc trong lộ trình; độc lập với yêu cầu mặc định của khóa.") boolean required,
        @Schema(description = "not_started, in_progress hoặc completed; từng hoàn thành ở bất kỳ lần học nào là completed.")
        String state,
        @Schema(description = "Phần trăm nội dung; null khi chưa bắt đầu.") BigDecimal progressPercent,
        @Schema(description = "Lần hoàn thành đầu tiên; null khi chưa hoàn thành.") Instant completedAt,
        @Schema(description = "study: vào học được; enroll: tự đăng ký được; null: chưa làm được gì.") String action,
        @Schema(description = "awaiting_assignment, not_started_yet hoặc unavailable; null khi có action.")
        String blockedReason) {
    }
}
