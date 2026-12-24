package vn.com.coreacademy.learning.controller;

import java.util.List;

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
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathDetail;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathSummary;
import vn.com.coreacademy.learning.service.LearningPathService;

@RestController
@RequestMapping(value = "/api/v1/me/learning/paths", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "LearningPathController")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class LearningPathController {
    private final LearningPathService paths;

    @GetMapping
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Lộ trình học của đơn vị tôi",
        description = """
            Các lộ trình đã phát hành của đúng đơn vị người gọi, kèm tiến độ của người gọi.
            - Chỉ học viên (LEARNER, OWN); vai trò khác nhận 403.
            - Khóa từng hoàn thành ở bất kỳ lần học hoặc phiên bản nào đều được tính.
            """
    )
    public BaseResponse<List<PathSummary>> list() {
        return BaseResponse.ok(paths.mine());
    }

    @GetMapping("/{pathId}")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Bản đồ một lộ trình học",
        description = """
            Chặng và khóa theo thứ tự, trạng thái của người gọi và việc làm được ngay với từng khóa.
            - Chỉ đọc: không ghi danh, không giao học, không đặt hạn.
            - Lộ trình nháp, của đơn vị khác, không tồn tại, hoặc đã ngừng mà người gọi không theo và chưa hoàn thành:
              LEARNING-NOT_FOUND.
            """
    )
    public BaseResponse<PathDetail> get(@PathVariable @Positive Long pathId) {
        return BaseResponse.ok(paths.get(pathId));
    }
}
