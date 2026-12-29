package vn.com.coreacademy.coauthoring.dto;

import java.util.Optional;
import java.util.regex.Pattern;

import vn.com.coreacademy.coauthoring.constants.EditingLimits;

/**
 * Vị trí con trỏ của một trang, đi thẳng trong thông báo giữa các instance. Chỉ gồm ID và số, không có chữ của bài; mất
 * một tin thì tin sau thay thế nên không cần bảng.
 *
 * @param cursor base64 do trang mã hóa; rỗng khi con trỏ rời khỏi văn bản
 */
public record CursorSignal(long revisionId, long blockId, String connectionId, String userId, String cursor) {
    private static final String PREFIX = "CURSOR";
    private static final Pattern CURSOR = Pattern.compile("[A-Za-z0-9+/=]{0," + EditingLimits.CURSOR_CHARS + "}");

    public static boolean valid(String cursor) {
        return CURSOR.matcher(cursor).matches();
    }

    public String encode() {
        return String.join(":", PREFIX, Long.toString(revisionId), Long.toString(blockId), connectionId, userId,
            cursor);
    }

    public static Optional<CursorSignal> decode(String payload) {
        String[] parts = payload.split(":", -1);
        if (parts.length != 6 || !PREFIX.equals(parts[0])) {
            return Optional.empty();
        }
        try {
            return Optional.of(new CursorSignal(Long.parseLong(parts[1]), Long.parseLong(parts[2]), parts[3],
                parts[4], parts[5]));
        } catch (NumberFormatException exception) {
            return Optional.empty();
        }
    }
}
