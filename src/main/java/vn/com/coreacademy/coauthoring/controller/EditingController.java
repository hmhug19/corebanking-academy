package vn.com.coreacademy.coauthoring.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.coauthoring.dto.BlockMark;
import vn.com.coreacademy.coauthoring.dto.EditingTicket;
import vn.com.coreacademy.coauthoring.service.BlockMarks;
import vn.com.coreacademy.coauthoring.service.EditingTickets;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;

@RestController
@RequestMapping(value = "/api/v1/courses/{courseId}/revisions/{revisionId}",
    produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Co-authoring", description = "Đồng biên soạn bản nháp khóa học")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class EditingController {
    private final EditingTickets tickets;
    private final BlockMarks marks;

    @PostMapping("/editing/tickets")
    @Operation(summary = "Cấp vé mở kênh trực tiếp của bản nháp", description = """
        Vé ngắn hạn, dùng đúng một lần, cho đúng bản nháp này; mở tại GET /api/v1/courses/editing/socket?ticket=….
        - Chỉ người có quyền soạn khóa; bản đã xuất bản trả LEARNING-CONFLICT.
        - Quá 20 người đang mở bản nháp trả CORE-TOO_MANY_REQUESTS; trình soạn vẫn dùng được khi không có kênh.
        """)
    public BaseResponse<EditingTicket> ticket(@PathVariable @Positive Long courseId,
                                              @PathVariable @Positive Long revisionId) {
        return BaseResponse.ok(tickets.issue(courseId, revisionId));
    }

    @PostMapping("/blocks/{blockId}/editing")
    @Operation(summary = "Nhận, gia hạn hoặc tiếp quản một Mô phỏng luồng để sửa", description = """
        Gọi lại mỗi phút để giữ; không gọi trong 3 phút thì tự hết. Người khác đang sửa thì trả mine=false kèm tên,
        không phải lỗi. takeOver=true chỉ dành cho người quản lý khóa. Dấu không chặn lưu: version của bài bảo vệ
        dữ liệu.
        """)
    public BaseResponse<BlockMark.Answer> take(@PathVariable @Positive Long courseId,
        @PathVariable @Positive Long revisionId, @PathVariable @Positive Long blockId,
        @Valid @RequestBody BlockMark.Request request) {
        return BaseResponse.ok(marks.take(courseId, revisionId, blockId, request.takeOver()));
    }

    @DeleteMapping("/blocks/{blockId}/editing")
    @Operation(summary = "Thôi sửa một Mô phỏng luồng")
    public BaseResponse<Void> giveUp(@PathVariable @Positive Long courseId, @PathVariable @Positive Long revisionId,
                                     @PathVariable @Positive Long blockId) {
        marks.giveUp(courseId, revisionId, blockId);
        return BaseResponse.ok();
    }
}
