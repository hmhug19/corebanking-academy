package vn.com.coreacademy.coauthoring.constants;

import java.time.Duration;

/** Giới hạn của kênh đồng biên soạn. */
public final class EditingLimits {
    public static final String SOCKET_PATH = "/api/v1/courses/editing/socket";

    /** Số người khác nhau cùng mở một bản nháp. */
    public static final int MAX_PEOPLE = 20;

    /** Vé chưa dùng của một người; mở lại nhiều tab cùng lúc vẫn đủ. */
    public static final int MAX_WAITING_TICKETS = 10;

    /** Một thay đổi văn bản: dán 100.000 ký tự tiếng Việt chiếm khoảng 300 KB. */
    public static final int CHANGE_BYTES = 512 * 1024;

    /** Một tin từ trang: thay đổi ở dạng base64 (dài hơn một phần ba) và lớp bọc. */
    public static final int MESSAGE_BYTES = CHANGE_BYTES / 3 * 4 + 4 * 1024;

    /** Mọi tin không mang văn bản. */
    public static final int SMALL_MESSAGE_BYTES = 4 * 1024;

    /** Trạng thái và các thay đổi chưa gộp của một văn bản. */
    public static final int TEXT_BYTES = 2 * 1024 * 1024;

    /** HTML trang gửi lên; dài hơn mức một bài được chứa để backend còn trả lời được vì sao chưa lưu. */
    public static final int HTML_CHARS = 1_000_000;

    /** Vị trí con trỏ ở dạng base64; đi thẳng trong thông báo của PostgreSQL (tối đa 8000 byte). */
    public static final int CURSOR_CHARS = 1_000;

    // 25 giây: cộng 3 giây trang chờ trước khi gửi lại vẫn mở trong 30 giây như đã hứa với người soạn.
    public static final Duration PUBLISH_STOP = Duration.ofSeconds(25);

    public static final int MESSAGES_PER_SECOND = 20;

    /** Trang nhận chậm hơn mức này bị ngắt để không giữ bộ nhớ; nó tự nối lại và đọc phần thiếu. */
    public static final int OUTBOUND_CHARS = 4 * 1024 * 1024;

    private EditingLimits() {
    }
}
