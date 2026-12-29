package vn.com.coreacademy.coauthoring.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** Ai đang sửa một khối Mô phỏng luồng, theo cách nhìn của người nhận. */
public final class BlockMark {
    private BlockMark() {
    }

    public record Request(
        @Schema(description = "Tiếp quản từ người đang sửa; chỉ người quản lý khóa.") boolean takeOver) {
    }

    /** Trả lời khi nhận hoặc gia hạn: mine = false là người khác đang sửa, name là tên người đó. */
    public record Answer(boolean mine, String name,
        @Schema(description = "Dấu tự hết lúc này nếu không gia hạn.") Instant expiresAt,
        @Schema(description = "Người gọi được phép tiếp quản.") boolean canTakeOver) {
    }

    /** Một dấu trên kênh trực tiếp. */
    public record Seen(Long block, Long lesson, String name, boolean me) {
    }
}
