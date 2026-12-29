package vn.com.coreacademy.learning.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;
import vn.com.coreacademy.learning.dto.LearnerProfile;
import vn.com.coreacademy.learning.service.LearnerProfileService;

@RestController
@RequestMapping(value = "/api/v1/reports/learners/{userId}", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "LearnerProfileController")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class LearnerProfileController {
    private final LearnerProfileService profiles;

    @GetMapping
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Hồ sơ học tập của một người",
        description = """
            Người đó là ai và số khóa theo trạng thái, gồm cả khóa học khi còn ở nhóm hoặc đơn vị cũ.
            - Mở được khi đơn vị hoặc nhóm hiện tại của người đó thuộc phạm vi báo cáo của caller; không có quyền
              báo cáo trả 403.
            - Người ngoài phạm vi và mã không tồn tại cùng trả LEARNING-NOT_FOUND.
            """
    )
    public BaseResponse<LearnerProfile.Overview> overview(@PathVariable String userId) {
        return BaseResponse.ok(profiles.overview(userId));
    }
}
