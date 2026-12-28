package vn.com.coreacademy.assessment.controller;

import jakarta.validation.constraints.Positive;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.assessment.dto.AssessmentViews;
import vn.com.coreacademy.assessment.service.AssessmentReportService;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;

/** Phần câu hỏi của trang theo dõi khóa; ở module assessment vì số liệu thuộc Quiz Engine. */
@RestController
@RequestMapping(value = "/api/v1/instructor/courses/{courseId}/follow-up/questions",
    produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "CourseQuestionStatsController")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class CourseQuestionStatsController {
    private final AssessmentReportService reports;

    @GetMapping
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Câu hỏi hay sai của khóa",
        description = """
            Cách tính như báo cáo câu hỏi (bỏ trống là sai), chỉ liệt kê câu có từ minAnswers lượt; sai nhiều nhất trước.
            - Chỉ người quản lý khóa gọi được. quizId của khóa khác cho danh sách rỗng.
            """
    )
    public BaseResponse<AssessmentViews.CourseQuestionStats> questions(@PathVariable @Positive Long courseId,
        @RequestParam(required = false) @Positive Long quizId, @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "10") int size) {
        return BaseResponse.ok(reports.courseQuestions(courseId, quizId, page, size));
    }
}
