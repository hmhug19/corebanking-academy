package vn.com.coreacademy.learning.controller;

import java.util.List;

import jakarta.validation.Valid;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.ManagedPath;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.TeamPath;
import vn.com.coreacademy.learning.dto.LearningPathRequests.CreatePath;
import vn.com.coreacademy.learning.dto.LearningPathRequests.SavePath;
import vn.com.coreacademy.learning.service.LearningPathAdminService;

@RestController
@RequestMapping(value = "/api/v1/learning-paths", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "LearningPathAdminController")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class LearningPathAdminController {
    private final LearningPathAdminService paths;

    @GetMapping("/teams")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Các nhóm người gọi quản lý và lộ trình của từng nhóm",
        description = """
            Gồm cả nhóm chưa có lộ trình (path = null). Người chỉ có phạm vi OWN bị từ chối.
            """
    )
    public BaseResponse<List<TeamPath>> teams() {
        return BaseResponse.ok(paths.teams());
    }

    @GetMapping("/{pathId}")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Lộ trình của nhóm để soạn",
        description = """
            Lộ trình của cả đơn vị hoặc không tồn tại đều là LEARNING-NOT_FOUND.
            """
    )
    public BaseResponse<ManagedPath> get(@PathVariable @Positive Long pathId) {
        return BaseResponse.ok(paths.get(pathId));
    }

    @PostMapping
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Tạo lộ trình nháp cho một nhóm",
        description = """
            Mã do backend sinh. Nhóm đã có lộ trình nháp hoặc đang dùng trả LEARNING-DUPLICATE.
            """
    )
    public BaseResponse<ManagedPath> create(@Valid @RequestBody CreatePath request) {
        return BaseResponse.ok(paths.create(request));
    }

    @PutMapping("/{pathId}")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Lưu toàn bộ lộ trình nháp",
        description = """
            Thứ tự chặng lấy từ mảng; chặng có stageId giữ nguyên ID, chặng cũ không gửi lại bị xóa.
            expectedVersion đã cũ trả LEARNING-CONFLICT và không đổi gì.
            """
    )
    public BaseResponse<ManagedPath> save(@PathVariable @Positive Long pathId, @Valid @RequestBody SavePath request) {
        return BaseResponse.ok(paths.save(pathId, request));
    }
}
