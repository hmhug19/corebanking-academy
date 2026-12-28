package vn.com.coreacademy.learning.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.dto.PageResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;
import vn.com.coreacademy.learning.constants.LearningCodes.FollowUpFilter;
import vn.com.coreacademy.learning.dto.CourseFollowUp;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository.LearnerFilter;
import vn.com.coreacademy.learning.service.CourseFollowUpService;

@RestController
@RequestMapping(value = "/api/v1/instructor/courses/{courseId}/follow-up",
    produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "CourseFollowUpController")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class CourseFollowUpController {
    private final CourseFollowUpService followUp;

    @GetMapping
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Số liệu theo dõi một khóa",
        description = """
            Mọi học viên của khóa, kể cả người của đơn vị được chia sẻ; chỉ người quản lý khóa gọi được.
            - Lần học hiện hành, hạn và quá hạn tính như báo cáo đào tạo. notStarted và overdue có thể trùng người.
            - Khác báo cáo: người có nghĩa vụ chưa đến ngày mở nằm ở notOpen, không nằm ở notStarted.
            """
    )
    public BaseResponse<CourseFollowUp.Overview> overview(@PathVariable @Positive Long courseId) {
        return BaseResponse.ok(followUp.overview(courseId));
    }

    @GetMapping("/learners")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Học viên của khóa",
        description = """
            - state = attention gồm quá hạn, chậm và chưa học. q tìm trong mã cán bộ, tên đăng nhập và họ tên.
            - stoppedLessonId hoặc stoppedAtFinalExam trả đúng những người đã được đếm ở /lessons.
            - sort: id | dueAt | lastActivityAt | progressPercent, kèm ,asc hoặc ,desc; giá trị trống ở cuối.
            """
    )
    public BaseResponse<PageResponse<CourseFollowUp.Learner>> learners(@PathVariable @Positive Long courseId,
        @RequestParam(required = false) @Pattern(regexp = FollowUpFilter.PATTERN) String state,
        @RequestParam(required = false) String q, @RequestParam(required = false) @Positive Long teamId,
        @RequestParam(required = false) @Positive Long revisionId,
        @RequestParam(required = false) @Positive Long stoppedLessonId,
        @RequestParam(defaultValue = "false") boolean stoppedAtFinalExam,
        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
        @RequestParam(defaultValue = "dueAt") String sort) {
        return BaseResponse.ok(followUp.learners(courseId, new LearnerFilter(state, q, teamId, revisionId,
            stoppedLessonId, stoppedAtFinalExam), page, size, sort));
    }

    @GetMapping("/lessons")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Bài học viên đang dừng",
        description = """
            Người đang học, không hoạt động từ idleDays ngày, đếm một lần tại bài đang đứng của một phiên bản.
            - revisionId bỏ trống là phiên bản đã xuất bản; không cộng các phiên bản với nhau.
            - Là vị trí hiện tại, không phải lịch sử: người đã học tiếp không còn được đếm.
            """
    )
    public BaseResponse<CourseFollowUp.LessonStops> lessons(@PathVariable @Positive Long courseId,
        @RequestParam(required = false) @Positive Long revisionId) {
        return BaseResponse.ok(followUp.lessons(courseId, revisionId));
    }

    @PostMapping("/remind")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Nhắc các học viên được chọn",
        description = """
            Tối đa 100 người; mỗi người một kết quả, một người bị từ chối không ảnh hưởng người khác.
            - Một nghĩa vụ được nhắc tối đa một lần mỗi ngày, tính chung với "Nhắc học" của Giao học.
            - Khóa tạm dừng, lưu trữ hoặc chưa xuất bản trả LEARNING-NOT_AVAILABLE.
            """
    )
    public BaseResponse<CourseFollowUp.RemindResult> remind(@PathVariable @Positive Long courseId,
        @RequestBody @Valid CourseFollowUp.RemindRequest request) {
        return BaseResponse.ok(followUp.remind(courseId, request));
    }

    @PostMapping("/extend")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Gia hạn cho các học viên được chọn",
        description = """
            Chỉ đổi hạn của người được chọn, không đổi hạn của đợt giao; mỗi người một kết quả.
            - dueAt phải ở tương lai và sau hạn hiện tại của từng người.
            - Cần quản lý khóa, và với từng nghĩa vụ phải dời: quản lý được đợt giao hoặc chính mình đã giao.
            - Hạn của lộ trình trả MANAGED_BY_PATH; hãy đổi trong lộ trình.
            """
    )
    public BaseResponse<CourseFollowUp.ExtendResult> extend(@PathVariable @Positive Long courseId,
        @RequestBody @Valid CourseFollowUp.ExtendRequest request) {
        return BaseResponse.ok(followUp.extend(courseId, request));
    }
}
