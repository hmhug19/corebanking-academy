package vn.com.coreacademy.learning.dto;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;
import vn.com.coreacademy.learning.dto.RoleplayModel.Situation;

/** Phần Kịch bản học viên được thấy khi chơi và kết quả của một lựa chọn. */
public final class RoleplayPlay {
    private RoleplayPlay() {
    }

    @Schema(description = "Kịch bản để chơi; không có dấu hiệu nào cho biết lựa chọn đúng.")
    public record PlayView(String role, String context, List<PlayDecision> decisions) {
    }

    public record PlayDecision(String id, String step, @Schema(nullable = true) Situation situation, String prompt,
                               List<PlayOption> options) {
    }

    public record PlayOption(String id, String label,
                             @Schema(description = "Đối tượng nhận việc; null = Vai tự xử lý.", nullable = true)
                             String target) {
    }

    public record AnswerInput(@NotBlank @Size(max = 20) String decisionId, @NotBlank @Size(max = 20) String optionId) {
    }

    @Schema(description = "Kết quả của lựa chọn vừa gửi, không nói lựa chọn nào khác là đúng.")
    public record AnswerView(boolean right, String consequence, String why,
                             @Schema(description = "Mọi quyết định đã được giải trong lần học này.")
                             boolean finished) {
    }
}
