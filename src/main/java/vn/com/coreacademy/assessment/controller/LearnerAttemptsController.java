package vn.com.coreacademy.assessment.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.assessment.dto.AssessmentViews;
import vn.com.coreacademy.assessment.service.AssessmentReportService;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.dto.PageResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;

/** Phần lịch sử thi của Hồ sơ học tập; các phần còn lại do module Learning cung cấp. */
@RestController
@RequestMapping(value = "/api/v1/reports/learners/{userId}/attempts", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "LearnerAttemptsController")
@StandardApiErrors
@RequiredArgsConstructor
public class LearnerAttemptsController {
    private final AssessmentReportService reports;

    @GetMapping
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Các lần thi của một người",
        description = """
            Mọi lượt thi của người đó, bắt đầu gần nhất trước, gồm cả lượt thi khi còn ở nhóm cũ.
            - Quyền xem và lỗi như API hồ sơ học tập.
            - Lượt đang làm hoặc đã hủy chỉ có trạng thái; số câu đúng, điểm và kết quả là null.
            - Không trả bài làm, đáp án, địa chỉ IP hay thiết bị.
            """
    )
    public BaseResponse<PageResponse<AssessmentViews.LearnerAttempt>> attempts(
        @PathVariable String userId, @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {
        return BaseResponse.ok(reports.attemptsOf(userId, page, size));
    }
}
