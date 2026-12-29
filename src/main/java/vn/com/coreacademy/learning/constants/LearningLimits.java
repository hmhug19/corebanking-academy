package vn.com.coreacademy.learning.constants;

import java.math.BigDecimal;

/** Giới hạn nghiệp vụ dùng chung DTO/service; số byte là hệ thập phân, riêng part là 8 MiB. */
public final class LearningLimits {
    public static final int DASHBOARD_DEADLINES = 5;
    public static final int MAX_LESSONS_PER_COURSE = 500;
    public static final int MAX_BLOCKS_PER_COURSE = 2_000;
    public static final int MAX_TEXT_BODY_CHARS = 100_000;
    public static final int MAX_ASSETS_PER_BLOCK = 20;
    public static final int MAX_LEARNERS_PER_ASSIGNMENT = 500;
    public static final int MAX_GROUP_MEMBERS = 500;
    public static final int MAX_COLLABORATORS_PER_COURSE = 50;
    public static final int MAX_LEADERBOARD_LEARNERS = 5_000;
    public static final int LEADERBOARD_TOP = 10;
    public static final int LEADERBOARD_ABOVE = 2;
    public static final int UNIT_LEADERBOARD_MIN_LEARNERS = 5;
    public static final int MAX_LEADERBOARD_OFFSET = 520;
    public static final int MAX_ASSIGNMENT_TARGETS = 100;
    public static final int MAX_PUBLISH_ASSIGNMENTS = 20;
    public static final int MAX_PUBLISH_SHARES = 50;
    public static final int MAX_PATH_STAGES = 50;
    public static final int MAX_PATH_STAGE_COURSES = 50;
    public static final int MAX_PATH_STAGE_DAYS = 365;
    public static final int MAX_PATH_DESCRIPTION_LENGTH = 2_000;
    /** Số người giao thêm trong một lần; cả lần giao giữ khóa ghi học tập trong một transaction. */
    public static final int MAX_PATH_LEARNERS_PER_REQUEST = 100;
    public static final int MAX_PATH_END_REASON_LENGTH = 500;
    /** Số ngày không có hoạt động để một học viên được coi là chậm và đang dừng ở một bài. */
    public static final int FOLLOW_UP_IDLE_DAYS = 7;
    /** Số người nhắc hoặc gia hạn trong một lần; cả lần giữ khóa ghi học tập trong một transaction. */
    public static final int MAX_FOLLOW_UP_LEARNERS = 100;
    public static final int MAX_EXTEND_REASON_LENGTH = 500;
    public static final int MAX_NOTES_PER_LESSON = 500;
    public static final int MAX_BOOKMARKS_PER_LESSON = 500;
    public static final int MAX_VIDEO_CHAPTERS = 50;
    public static final int MAX_CHAPTER_TITLE_LENGTH = 120;
    public static final int MAX_TRANSCRIPT_LINES = 2_000;
    public static final int MAX_TRANSCRIPT_TEXT_LENGTH = 1_000;
    public static final int MAX_NOTE_LENGTH = 4_000;
    public static final int MAX_BOOKMARK_LABEL_LENGTH = 200;
    public static final int MAX_SAVED_PAGE_SIZE = 100;
    public static final int MAX_CERTIFICATE_PAGE_SIZE = 100;
    public static final int MIN_STARS = 1;
    public static final int MAX_STARS = 5;
    public static final int MIN_FEEDBACK_LENGTH = 5;
    public static final int MAX_FEEDBACK_LENGTH = 1_000;
    public static final int MAX_FEEDBACK_PER_LESSON_PER_DAY = 20;
    public static final int FEEDBACK_PAGE_SIZE = 20;
    public static final int MAX_COMMENT_PAGE_SIZE = 100;
    public static final int MAX_EXPORT_ROWS = 10_000;
    public static final int MAX_UPLOAD_PARTS = 10_000;
    public static final int UPLOAD_PART_BYTES = 8 * 1024 * 1024;
    public static final long MAX_VIDEO_BYTES = 500_000_000L;
    public static final long MAX_PDF_BYTES = 20_000_000L;
    public static final long MAX_IMAGE_BYTES = 5_000_000L;
    public static final long MAX_ATTACHMENT_BYTES = 10_000_000L;
    public static final long MAX_RENDITION_BYTES = 550_000_000L;
    public static final int MAX_MEDIA_DURATION_SECONDS = 86_400;
    public static final String MAX_MEDIA_DURATION_TEXT = "" + MAX_MEDIA_DURATION_SECONDS;
    public static final long MAX_PROBE_OUTPUT_BYTES = 1_000_000L;
    public static final BigDecimal MAX_PLAYBACK_RATE = new BigDecimal("2");
    public static final BigDecimal COVERAGE_GRACE_SECONDS = new BigDecimal("0.5");
    public static final BigDecimal DEFAULT_VIDEO_THRESHOLD = new BigDecimal("80");

    private LearningLimits() {
    }
}
