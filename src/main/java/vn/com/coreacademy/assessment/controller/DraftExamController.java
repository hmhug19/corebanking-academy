package vn.com.coreacademy.assessment.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.assessment.dto.DraftExamRequest;
import vn.com.coreacademy.assessment.service.CourseExamService;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;
import vn.com.coreacademy.learning.dto.LearningDetails;

/** Bài kiểm tra của một bản nháp, lưu riêng với nội dung khóa. */
@RestController
@RequestMapping(value = "/api/v1/courses", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "CourseExamController")
@StandardApiErrors
@RequiredArgsConstructor
public class DraftExamController {
    private final CourseExamService exams;

    @PutMapping("/{courseId}/revisions/{revisionId}/exam")
    @Operation(summary = "Lưu bài kiểm tra của bản nháp",
        description = """
            Lưu nguyên tử đề, bộ câu hỏi và liên kết; không gửi và không đổi nội dung khóa.
            - Có lessonId: đề PRACTICE gắn vào bài theo ID, kể cả khi bài đã đổi chỗ.
            - Bỏ lessonId: bài kiểm tra cuối khóa (FINAL_EXAM).
            """)
    public BaseResponse<LearningDetails.CourseDetail> save(@PathVariable @Positive Long courseId,
        @PathVariable @Positive Long revisionId, @Valid @RequestBody DraftExamRequest request) {
        return BaseResponse.ok(exams.save(courseId, revisionId, request));
    }
}
