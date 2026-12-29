package vn.com.coreacademy.assistant.drafting;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.assistant.agent.AssistantGate;
import vn.com.coreacademy.assistant.drafting.DraftingViews.SessionView;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;

@RestController
@RequestMapping(value = "/api/v1/assistant/drafting-sessions", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Assistant course drafting")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class CourseDraftingController {
    private final AssistantGate gate;
    private final CourseDraftingService sessions;

    @GetMapping("/{sessionId}")
    @Operation(
        summary = "Chi tiết một phiên soạn của Trợ lý ngoài",
        description = """
            Trạng thái, bước hiện tại, tên tài liệu và các bước đã tới cùng đề xuất của từng bước.
            - Phiên của người khác trả not found.
            """
    )
    public BaseResponse<SessionView> get(@PathVariable @Positive Long sessionId) {
        gate.requireAccess();
        return BaseResponse.ok(sessions.get(sessionId));
    }

    @GetMapping("/course/{courseId}")
    @Operation(
        summary = "Phiên soạn của Trợ lý ngoài cho một khóa học",
        description = """
            Phiên mới nhất của người gọi đã tạo bản nháp khóa học này, để trang sửa khóa học mở đúng bước hiện tại.
            - Không có phiên (hoặc phiên của người khác) trả data null.
            """
    )
    public BaseResponse<SessionView> forCourse(@PathVariable @Positive Long courseId) {
        gate.requireAccess();
        return BaseResponse.ok(sessions.forCourse(courseId));
    }

    @PostMapping(value = "/{sessionId}/steps/{step}/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(
        summary = "Chốt một bước với giá trị hiện có trên trang",
        description = """
            Lưu bước với giá trị hiện có trên trang rồi chuyển sang bước sau; thân theo bước.
            - Chỉ chốt được bước hiện tại khi đã đề xuất xong (proposed) hoặc tự điền (manual); khác đi \
            trả CORE-VALIDATION_FAILED trường step mã INVALID_STATE.
            - Bước 1 ({ course: CreateCourse }) tạo bản nháp khóa học qua đường tạo khóa học thông thường, gắn vào \
            phiên rồi chuyển sang bước 2 (proposing). Chốt lại bước 1 khi đã có khóa học trả phiên như hiện tại.
            - course.ownerOrgId phải là đơn vị của phiên; đơn vị khác trả CORE-VALIDATION_FAILED trường \
            course.ownerOrgId mã OWNER_MISMATCH.
            - Mã khóa học đã có trả LEARNING-DUPLICATE trường course.code; phiên đề xuất mã mới ở bước 1.
            - Bước 2 ({ draft }) lưu chương và bài như trên trang, kể cả nội dung bài người dùng đã viết.
            - Bước 3 ({ draft, competencyId, questions }) tạo bài kiểm tra cuối khóa từ các câu hỏi được giữ.
            - Bước 4 ({}) chỉ kết thúc phiên (status finished): không giao, không chia sẻ, không xuất bản gì.
            """
    )
    public BaseResponse<SessionView> confirm(@PathVariable @Positive Long sessionId,
                                             @PathVariable @Min(1) @Max(4) Integer step,
                                             @RequestBody JsonNode body) {
        gate.requireAccess();
        return BaseResponse.ok(sessions.confirm(sessionId, step, body));
    }

    @PostMapping("/{sessionId}/steps/{step}/propose-again")
    @Operation(
        summary = "Đề xuất lại một bước",
        description = """
            Không có thân. Bước quay về proposing, bỏ đề xuất cũ và chờ Trợ lý ngoài đề xuất lại.
            - Chỉ bước hiện tại của phiên khi đã đề xuất (proposed). Bước khác (kể cả bước đã chốt), bước đang chờ, tự \
            điền hoặc phiên finished/manual trả CORE-VALIDATION_FAILED trường step mã INVALID_STATE.
            - Không đổi các bước khác hay khóa học nháp.
            - Bước đã dùng hết số lần thử trả CORE-VALIDATION_FAILED mã REPROPOSE_LIMIT.
            """
    )
    public BaseResponse<SessionView> proposeAgain(@PathVariable @Positive Long sessionId,
                                                  @PathVariable @Min(1) @Max(4) Integer step) {
        gate.requireAccess();
        return BaseResponse.ok(sessions.proposeAgain(sessionId, step));
    }

    @PostMapping("/{sessionId}/stop")
    @Operation(
        summary = "Thôi chờ Trợ lý ngoài ở bước này",
        description = """
            Không có thân. Bước đang proposing dừng; phiên vẫn active.
            - Còn đề xuất thì giữ (proposed), chưa có gì thì người dùng tự điền (manual) và chốt như thường.
            - Đề xuất gửi tới sau đó bị từ chối. Không có bước nào đang soạn thì không đổi gì.
            """
    )
    public BaseResponse<SessionView> stop(@PathVariable @Positive Long sessionId) {
        gate.requireAccess();
        return BaseResponse.ok(sessions.stop(sessionId));
    }
}
