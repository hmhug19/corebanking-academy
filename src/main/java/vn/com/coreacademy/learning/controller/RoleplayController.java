package vn.com.coreacademy.learning.controller;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;
import vn.com.coreacademy.learning.dto.RoleplayPlay.AnswerInput;
import vn.com.coreacademy.learning.dto.RoleplayPlay.AnswerView;
import vn.com.coreacademy.learning.dto.RoleplayPlay.PlayView;
import vn.com.coreacademy.learning.service.RoleplayPlayService;

@RestController
@RequestMapping(value = "/api/v1/me/lessons/{lessonId}/blocks/{blockId}/roleplay",
    produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "RoleplayController")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class RoleplayController {
    private final RoleplayPlayService service;

    @GetMapping
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Kịch bản Nhập vai của khối Mô phỏng luồng",
        description = """
            Vai, bối cảnh và các quyết định để học viên đang học khóa chơi.
            - Không kèm lựa chọn nào là đúng, hậu quả hay giải thích.
            - Khối không có Kịch bản, hoặc không thuộc phiên bản đang học, trả LEARNING-NOT_FOUND.
            """
    )
    public BaseResponse<PlayView> play(@PathVariable @Positive long lessonId, @PathVariable @Positive long blockId) {
        return BaseResponse.ok(service.play(lessonId, blockId));
    }

    @PostMapping("/answers")
    @ApiResponse(responseCode = "200",
        description = "Kết quả xử lý; kiểm tra status=SUCCESS hoặc ERROR.", useReturnTypeSchema = true)
    @Operation(
        summary = "Trả lời một quyết định của Vai",
        description = """
            Chấm trên server, trả hậu quả và giải thích của lựa chọn đã gửi.
            - Gửi lại an toàn: lựa chọn đầu tiên của mỗi quyết định được giữ nguyên.
            - finished=true khi mọi quyết định đã được giải trong lần học này.
            """
    )
    public BaseResponse<AnswerView> answer(@PathVariable @Positive long lessonId,
                                           @PathVariable @Positive long blockId,
                                           @Valid @RequestBody AnswerInput input) {
        return BaseResponse.ok(service.answer(lessonId, blockId, input));
    }
}
