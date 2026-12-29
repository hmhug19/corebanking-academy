package vn.com.coreacademy.assessment.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import io.swagger.v3.oas.annotations.media.Schema;

/** Lưu riêng một bài kiểm tra của bản nháp; không mang theo nội dung khóa. */
public record DraftExamRequest(
    @Schema(description = "ID bài loại quiz nhận đề; null là bài kiểm tra cuối khóa.", nullable = true)
    @Positive Long lessonId,
    @Schema(description = "Đề còn nháp được sửa tại chỗ; null để tạo đề mới.", nullable = true)
    @Positive Long quizId,
    @Schema(description = "rowVersion của đề; bắt buộc khi có quizId.", nullable = true)
    @Min(0) Long expectedQuizVersion,
    @Schema(description = "Đề mà trang đang thấy ở chỗ đó; null khi chưa có. Khác đề đang lưu thì LEARNING-CONFLICT.",
        nullable = true)
    @Positive Long replacedQuizId,
    @NotNull @Valid AssessmentRequests.QuizRequest quiz,
    @NotNull @Valid AssessmentRequests.PoolRequest pool) {
}
