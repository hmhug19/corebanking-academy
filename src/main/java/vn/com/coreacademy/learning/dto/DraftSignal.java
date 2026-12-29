package vn.com.coreacademy.learning.dto;

import java.util.Optional;

/**
 * Tin giữa các instance về một bản nháp, gửi qua pg_notify. Chỉ mang ID và số: nội dung luôn được đọc lại từ bảng, nên
 * quyền và hình dạng dữ liệu chỉ có một nơi.
 */
public record DraftSignal(Kind kind, long revisionId, long number) {
    public static final String CHANNEL = "draft_editing";

    public enum Kind {
        /** Có người vừa lưu; number là version mới của bản nháp. */
        SAVED,
        /** Danh sách người đang mở bản nháp vừa đổi. */
        PEOPLE,
        /** Ai đang sửa khối Mô phỏng luồng nào vừa đổi. */
        MARKS,
        /** Văn bản gõ chung của một khối vừa đổi; number là ID khối. */
        TEXT,
        /** Bản nháp vừa được xuất bản. */
        PUBLISHED
    }

    public String encode() {
        return kind + ":" + revisionId + ":" + number;
    }

    /** Rỗng khi tin do bản backend khác gửi mà bản này chưa hiểu: bỏ qua an toàn vì trang vẫn đọc lại khi nối lại. */
    public static Optional<DraftSignal> decode(String payload) {
        String[] parts = payload.split(":");
        try {
            return Optional.of(new DraftSignal(Kind.valueOf(parts[0]), Long.parseLong(parts[1]),
                Long.parseLong(parts[2])));
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }
}
