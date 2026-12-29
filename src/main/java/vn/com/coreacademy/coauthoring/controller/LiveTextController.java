package vn.com.coreacademy.coauthoring.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.coauthoring.dto.LiveText;
import vn.com.coreacademy.coauthoring.service.LiveTexts;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;

@RestController
@RequestMapping(value = "/api/v1/courses/{courseId}/revisions/{revisionId}",
    produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Co-authoring", description = "Đồng biên soạn bản nháp khóa học")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class LiveTextController {
    private final LiveTexts texts;

    @GetMapping("/blocks/{blockId}/text")
    @Operation(summary = "Mở văn bản gõ chung của một khối chữ", description = """
        live=false: gõ chung đang tắt cho khóa này, khối lưu theo version như trước. document=null: chưa ai mở; trang
        tạo văn bản từ body rồi POST lên. Thay đổi sau đó đi qua kênh trực tiếp.
        """)
    public BaseResponse<LiveText.Opened> open(@PathVariable @Positive Long courseId,
        @PathVariable @Positive Long revisionId, @PathVariable @Positive Long blockId) {
        return BaseResponse.ok(texts.open(courseId, revisionId, blockId));
    }

    @PostMapping("/blocks/{blockId}/text")
    @Operation(summary = "Tạo văn bản gõ chung từ nội dung đã lưu", description = """
        DB giữ đúng một văn bản: trang khác tạo trước thì trả bản đó, trang bỏ bản của mình. LEARNING-CONFLICT khi nội
        dung đã đổi từ lúc đọc.
        """)
    public BaseResponse<LiveText.Opened> create(@PathVariable @Positive Long courseId,
        @PathVariable @Positive Long revisionId, @PathVariable @Positive Long blockId,
        @Valid @RequestBody LiveText.CreateRequest request) {
        return BaseResponse.ok(texts.create(courseId, revisionId, blockId, request));
    }

    @PutMapping("/blocks/{blockId}/text/html")
    @Operation(summary = "Lưu HTML của văn bản gõ chung tới một số thay đổi", description = """
        Số cũ hơn số đã lưu bị bỏ qua. Quá 100.000 ký tự hoặc 20 ảnh thì không lưu, trả problem và mọi trang đang mở
        cùng thấy. Không đổi version của bài.
        """)
    public BaseResponse<LiveText.HtmlSaved> saveHtml(@PathVariable @Positive Long courseId,
        @PathVariable @Positive Long revisionId, @PathVariable @Positive Long blockId,
        @Valid @RequestBody LiveText.HtmlRequest request) {
        return BaseResponse.ok(texts.saveHtml(courseId, revisionId, blockId, request));
    }

    @PostMapping("/publish/prepare")
    @Operation(summary = "Ngừng nhận thay đổi văn bản để xuất bản", description = """
        Tối đa 25 giây, tự hết. Trả các văn bản chưa lưu xong HTML để trang lưu nốt rồi gọi publish. Chỉ người quản lý
        khóa; LEARNING-CONFLICT khi người khác đang xuất bản.
        """)
    public BaseResponse<LiveText.Prepared> prepare(@PathVariable @Positive Long courseId,
                                                   @PathVariable @Positive Long revisionId) {
        return BaseResponse.ok(texts.prepare(courseId, revisionId));
    }

    @DeleteMapping("/publish/prepare")
    @Operation(summary = "Cho gõ tiếp khi không xuất bản nữa")
    public BaseResponse<Void> resume(@PathVariable @Positive Long courseId, @PathVariable @Positive Long revisionId) {
        texts.resume(courseId, revisionId);
        return BaseResponse.ok();
    }
}
