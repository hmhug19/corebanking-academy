package vn.com.coreacademy.learning.email;

/** Mã lưu ở email_deliveries và email_delivery_items. */
public final class EmailReminderCodes {
    private EmailReminderCodes() {
    }

    /** Loại thư. */
    public static final class Kind {
        public static final String AUTO = "AUTO";
        public static final String MANUAL = "MANUAL";

        private Kind() {
        }
    }

    /** Vì sao một nghĩa vụ học có mặt trong thư. */
    public static final class ItemKind {
        public static final String DUE_SOON = "DUE_SOON";
        public static final String OVERDUE = "OVERDUE";
        public static final String MANUAL = "MANUAL";

        private ItemKind() {
        }
    }

    public static final class Status {
        public static final String PENDING = "pending";
        public static final String SENDING = "sending";
        public static final String SENT = "sent";
        public static final String FAILED = "failed";
        /** Không biết máy chủ mail đã nhận thư hay chưa; không gửi lại để tránh thư trùng. */
        public static final String UNCERTAIN = "uncertain";
        public static final String SKIPPED = "skipped";
        public static final String EXPIRED = "expired";

        private Status() {
        }
    }

    public static final class Reason {
        public static final String COMPLETED = "COMPLETED";
        public static final String REVOKED = "REVOKED";
        public static final String COURSE_UNAVAILABLE = "COURSE_UNAVAILABLE";
        public static final String DUE_CHANGED = "DUE_CHANGED";
        public static final String READ_IN_APP = "READ_IN_APP";
        public static final String ACCOUNT_INACTIVE = "ACCOUNT_INACTIVE";
        public static final String NO_EMAIL = "NO_EMAIL";
        public static final String ADDRESS_NOT_ALLOWED = "ADDRESS_NOT_ALLOWED";
        /** Người học đã tắt email tự động; không áp dụng cho email do quản lý nhắc. */
        public static final String OPTED_OUT = "OPTED_OUT";
        /** Trong ngày đã có email do quản lý nhắc cho khóa này. */
        public static final String ALREADY_REMINDED = "ALREADY_REMINDED";
        /** Máy chủ mail từ chối hẳn thư này. */
        public static final String SMTP_REJECTED = "SMTP_REJECTED";
        /** Máy chủ mail hẹn thử lại; ở thư failed nghĩa là đã hết lượt thử. */
        public static final String SMTP_TEMPORARY = "SMTP_TEMPORARY";
        /** Không kết nối hoặc không đăng nhập được, hoặc tài khoản gửi bị từ chối. */
        public static final String SMTP_UNAVAILABLE = "SMTP_UNAVAILABLE";
        /** Mất kết nối khi đã truyền nội dung. */
        public static final String SMTP_NO_ANSWER = "SMTP_NO_ANSWER";
        /** Tiến trình gửi dừng giữa chừng. */
        public static final String WORKER_LOST = "WORKER_LOST";

        private Reason() {
        }
    }
}
