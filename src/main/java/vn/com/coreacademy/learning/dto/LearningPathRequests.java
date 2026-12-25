package vn.com.coreacademy.learning.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;
import vn.com.coreacademy.learning.constants.LearningLimits;

/** Payload soạn lộ trình của nhóm; đơn vị, mã, trạng thái và người thao tác do backend xác định. */
public final class LearningPathRequests {
    private LearningPathRequests() {
    }

    public record CreatePath(
        @NotNull @Positive Long teamId,
        @NotBlank @Size(max = 255) String name,
        @Size(max = LearningLimits.MAX_PATH_DESCRIPTION_LENGTH) String description) {
    }

    public record SavePath(
        @NotNull @Min(0) Long expectedVersion,
        @NotBlank @Size(max = 255) String name,
        @Size(max = LearningLimits.MAX_PATH_DESCRIPTION_LENGTH) String description,
        @Schema(description = "Toàn bộ chặng theo thứ tự; chặng cũ không có trong danh sách bị xóa.")
        @NotNull @Size(max = LearningLimits.MAX_PATH_STAGES) List<@Valid @NotNull StageInput> stages) {
    }

    public record StageInput(
        @Schema(description = "ID của chặng đã lưu; null với chặng mới.") @Positive Long stageId,
        @NotBlank @Size(max = 255) String name,
        @Size(max = LearningLimits.MAX_PATH_DESCRIPTION_LENGTH) String description,
        @Schema(description = "Số ngày của chặng; null là chặng không có hạn.")
        @Min(1) @Max(LearningLimits.MAX_PATH_STAGE_DAYS) Integer dueDays,
        @Schema(description = "Toàn bộ khóa của chặng theo thứ tự; mỗi khóa chỉ một lần trong cả lộ trình.")
        @NotNull @Size(max = LearningLimits.MAX_PATH_STAGE_COURSES) List<@Valid @NotNull CourseInput> courses) {
    }

    public record CourseInput(
        @NotNull @Positive Long courseId,
        @Schema(description = "true: phải xong khóa này thì chặng mới xong.") @NotNull Boolean required) {
    }

    public record ChangePathStatus(@NotNull @Min(0) Long expectedVersion) {
    }

    public record GivePath(
        @Schema(description = "Mã cán bộ của những người trong nhóm được giao.")
        @NotEmpty @Size(max = LearningLimits.MAX_PATH_LEARNERS_PER_REQUEST) List<@NotBlank String> userIds) {
    }

    public record WithdrawPath(
        @NotBlank @Size(max = LearningLimits.MAX_PATH_END_REASON_LENGTH) String reason) {
    }
}
