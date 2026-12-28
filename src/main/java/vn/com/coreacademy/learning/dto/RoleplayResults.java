package vn.com.coreacademy.learning.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** Kết quả của một Kịch bản cho người sửa khóa: chỉ số tổng, không có tên hay mã học viên. */
@Schema(description = "Kết quả Nhập vai theo quyết định; quyết định chưa ai trả lời thì không có mặt.")
public record RoleplayResults(List<DecisionResult> decisions) {

    public record DecisionResult(String decisionId,
                                 @Schema(description = "Số người đã trả lời, mỗi người tính một lần.") int answered,
                                 @Schema(description = "Phần trăm người đúng ngay câu trả lời đầu tiên, 0-100.")
                                 int rightFirstPercent,
                                 @Schema(description = "Lựa chọn sai nhiều người chọn nhất; null khi chưa ai sai.",
                                     nullable = true) WrongChoice commonWrong) {
    }

    @Schema(description = "optionId có thể không còn trong Kịch bản hiện tại.")
    public record WrongChoice(String optionId, int people) {
    }
}
