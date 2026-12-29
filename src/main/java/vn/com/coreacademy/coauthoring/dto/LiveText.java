package vn.com.coreacademy.coauthoring.dto;

import java.time.Instant;
import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;
import vn.com.coreacademy.coauthoring.constants.EditingLimits;

/** Văn bản gõ chung của một khối chữ. Trạng thái và thay đổi là dữ liệu Yjs; backend chỉ cất và chuyển, không đọc. */
public final class LiveText {
    private LiveText() {
    }

    /** Những gì một trang cần để bắt đầu gõ. */
    public record Opened(
        @Schema(description = "false: khối này lưu theo version như trước, mọi trường khác bỏ trống.") boolean live,
        @Schema(description = "Văn bản đã có; null thì trang tạo từ body rồi gửi lên.", nullable = true)
        Document document,
        @Schema(description = "Nội dung đã lưu, chỉ khi document null.", nullable = true) String body,
        @Schema(nullable = true) String bodyFormat,
        @Schema(description = "Version của khối; gửi lại khi tạo văn bản.", nullable = true) Long blockVersion) {
    }

    public record Document(
        @Schema(description = "Gửi kèm mọi thay đổi; văn bản bị xóa rồi tạo lại có ID khác.") String documentId,
        int schemaVersion,
        @Schema(description = "Số của thay đổi cuối trong tin này.") long number,
        @Schema(description = "HTML đã lưu chứa mọi thay đổi tới số này.") long htmlNumber,
        @Schema(description = "long | images: vì sao chưa lưu được HTML.", nullable = true) String problem,
        byte[] state, List<byte[]> changes) {
    }

    public record CreateRequest(@Positive int schemaVersion, @PositiveOrZero long blockVersion,
        @NotNull @Size(min = 1, max = EditingLimits.TEXT_BYTES) byte[] state) {
    }

    public record HtmlRequest(@Positive int schemaVersion,
        @Schema(description = "HTML chứa mọi thay đổi tới số này.") @PositiveOrZero long number,
        @NotNull @Size(max = EditingLimits.HTML_CHARS) String html,
        @Schema(description = "Trạng thái đã gộp tới number; gửi khi có nhiều thay đổi chưa gộp.", nullable = true)
        @Size(min = 1, max = EditingLimits.TEXT_BYTES) byte[] state) {
    }

    public record HtmlSaved(long htmlNumber,
        @Schema(description = "long | images khi HTML này không được lưu.", nullable = true) String problem) {
    }

    /** Đã ngừng nhận thay đổi: các văn bản phải lưu xong HTML trước khi xuất bản được. */
    public record Prepared(Instant stopsUntil, List<Late> late) {
    }

    public record Late(Long blockId, Long lessonId, String lessonTitle, long number,
        @Schema(nullable = true) String problem) {
    }
}
