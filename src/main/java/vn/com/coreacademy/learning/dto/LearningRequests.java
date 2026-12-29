package vn.com.coreacademy.learning.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;
import vn.com.coreacademy.learning.constants.LearningCodes.AssetUsage;
import vn.com.coreacademy.learning.constants.LearningCodes.BlockType;
import vn.com.coreacademy.learning.constants.LearningCodes.BodyFormat;
import vn.com.coreacademy.learning.constants.LearningCodes.CatalogStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CompletionMode;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.EnrollmentMode;
import vn.com.coreacademy.learning.constants.LearningCodes.LessonType;
import vn.com.coreacademy.learning.constants.LearningCodes.Level;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressEvent;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionChangeMode;
import vn.com.coreacademy.learning.constants.LearningCodes.ScormCompletion;
import vn.com.coreacademy.learning.constants.LearningCodes.TargetType;
import vn.com.coreacademy.learning.constants.LearningLimits;

/** Payload chỉ chứa trường được phép sửa; actor và tổng tiến độ luôn do backend xác định. */
public final class LearningRequests {
    private LearningRequests() {
    }

    public record CatalogRequest(
        @NotNull @Positive Long ownerOrgId,
        @Positive Long fieldId,
        @NotBlank @Size(max = 50) String code,
        @NotBlank @Size(max = 255) String name,
        @Size(max = 10000) String description,
        @NotNull @Pattern(regexp = CatalogStatus.PATTERN) String status,
        @Min(0) int sortNo) {
    }

    /** modules bỏ trống giữ nguyên; mỗi dòng gửi thao tác cụ thể, không xóa ngầm các dòng không có trong request. */
    public record FieldSaveRequest(
        @NotNull @Positive Long ownerOrgId,
        @Positive Long fieldId,
        @NotBlank @Size(max = 50) String code,
        @NotBlank @Size(max = 255) String name,
        @Size(max = 10000) String description,
        @NotNull @Pattern(regexp = CatalogStatus.PATTERN) String status,
        @Min(0) int sortNo,
        @Size(max = 200) List<@Valid @NotNull ModuleChange> modules) {

        public CatalogRequest catalog() {
            return new CatalogRequest(ownerOrgId, fieldId, code, name, description, status, sortNo);
        }
    }

    public record ModuleChange(
        @Positive Long id,
        @Min(0) Long expectedVersion,
        @NotBlank @Size(max = 50) String code,
        @NotBlank @Size(max = 255) String name,
        @NotNull @Pattern(regexp = CatalogStatus.PATTERN) String status,
        @Min(0) int sortNo,
        boolean deleted) {
    }

    /** {@code draft} (tùy chọn) là nội dung nháp ghi cùng lúc với khóa mới; bỏ trống thì tạo bản nháp rỗng. */
    public record CreateCourse(
        @NotNull @Positive Long ownerOrgId,
        @Positive Long ownerTeamId,
        @NotBlank @Size(max = 50) String code,
        @Size(max = 255) String title,
        @Valid DraftContent draft) {
    }

    public record VersionRequest(@NotNull @Min(0) Long expectedVersion) {
    }

    /**
     * Xuất bản kèm đối tượng giao và đơn vị được chia sẻ; hai danh sách bỏ trống hoặc null nghĩa là không có.
     * Mỗi dòng giao chỉ có một đối tượng; các giá trị còn lại của lượt giao lấy từ bản vừa xuất bản.
     */
    public record PublishRequest(
        @NotNull @Min(0) Long expectedVersion,
        @Size(max = LearningLimits.MAX_PUBLISH_ASSIGNMENTS) List<@Valid @NotNull PublishAssignment> assignments,
        @Size(max = LearningLimits.MAX_PUBLISH_SHARES) List<@NotNull @Positive Long> shareOrgIds,
        @Schema(description = "Bắt buộc là true khi bản có nội dung do AI tạo (revision.aiGenerated): người xuất bản xác nhận "
            + "đã rà soát. Bỏ qua với bản không do AI tạo.") Boolean reviewConfirmed) {
        public PublishRequest {
            assignments = assignments == null ? List.of() : assignments;
            shareOrgIds = shareOrgIds == null ? List.of() : shareOrgIds;
        }
    }

    public record PublishAssignment(
        @NotNull Instant startAt,
        Instant dueAt,
        boolean reminderEnabled,
        @Min(0) @Max(365) int reminderDaysBefore,
        @NotNull @Valid TargetInput target) {
    }

    public record CopyRequest(@NotBlank @Size(max = 50) String code) {
    }

    public record CourseState(@NotNull @Min(0) Long expectedVersion,
                              @NotNull @Pattern(regexp = CourseStatus.PATTERN) String status) {
    }

    /**
     * Nội dung bản nháp (mọi trường của {@link DraftRequest} trừ expectedVersion); dùng chung khi lưu nháp và
     * khi tạo khóa.
     * {@code finalQuizId} là bài kiểm tra cuối khóa (loại FINAL_EXAM của chính khóa); bỏ trống nghĩa là không yêu cầu
     * và xóa lựa chọn cũ của bản nháp, như mọi trường khác của cây.
     */
    public record DraftContent(
        @Positive Long programId,
        @Positive Long moduleId,
        @Size(max = 255) String title,
        @Size(max = 30000) String summary,
        @Pattern(regexp = Level.PATTERN) String level,
        @NotNull @Pattern(regexp = Requirement.PATTERN) String defaultRequirement,
        @Positive Long coverAssetId,
        @Size(max = 50) String coverIcon,
        @Pattern(regexp = "#[0-9A-Fa-f]{6}") String coverColor,
        @NotNull @Size(max = 100) List<@NotBlank @Size(max = 2000) String> objectives,
        @NotNull @Size(max = 100) List<@Valid ChapterInput> chapters,
        @Min(0) @Max(100000) int rewardPoints,
        @Positive Long finalQuizId) {
        public DraftContent(Long programId, Long moduleId, String title, String summary, String level,
                            String defaultRequirement, Long coverAssetId, String coverIcon, String coverColor,
                            List<String> objectives, List<ChapterInput> chapters, int rewardPoints) {
            this(programId, moduleId, title, summary, level, defaultRequirement, coverAssetId, coverIcon, coverColor,
                objectives, chapters, rewardPoints, null);
        }

        /** Bản sao với tiêu đề khác; dùng khi tiêu đề của khóa lấy từ trường ngoài nội dung nháp. */
        public DraftContent withTitle(String newTitle) {
            return new DraftContent(programId, moduleId, newTitle, summary, level, defaultRequirement, coverAssetId,
                coverIcon, coverColor, objectives, chapters, rewardPoints, finalQuizId);
        }
    }

    public record DraftRequest(
        @NotNull @Min(0) Long expectedVersion,
        @Positive Long programId,
        @Positive Long moduleId,
        @Size(max = 255) String title,
        @Size(max = 30000) String summary,
        @Pattern(regexp = Level.PATTERN) String level,
        @NotNull @Pattern(regexp = Requirement.PATTERN) String defaultRequirement,
        @Positive Long coverAssetId,
        @Size(max = 50) String coverIcon,
        @Pattern(regexp = "#[0-9A-Fa-f]{6}") String coverColor,
        @NotNull @Size(max = 100) List<@NotBlank @Size(max = 2000) String> objectives,
        @NotNull @Size(max = 100) List<@Valid ChapterInput> chapters,
        @Min(0) @Max(100000) int rewardPoints,
        @Positive Long finalQuizId) {
        public DraftRequest(Long expectedVersion, Long programId, Long moduleId, String title, String summary,
                            String level, String defaultRequirement, Long coverAssetId, String coverIcon,
                            String coverColor, List<String> objectives, List<ChapterInput> chapters, int rewardPoints) {
            this(expectedVersion, programId, moduleId, title, summary, level, defaultRequirement, coverAssetId,
                coverIcon, coverColor, objectives, chapters, rewardPoints, null);
        }

        /** Phần nội dung của payload, bỏ expectedVersion. */
        public DraftContent content() {
            return new DraftContent(programId, moduleId, title, summary, level, defaultRequirement, coverAssetId,
                coverIcon, coverColor, objectives, chapters, rewardPoints, finalQuizId);
        }
    }

    /** Lưu một bài theo version của chính bài; phần còn lại của khóa không đi kèm và không bị đụng tới. */
    public record LessonRequest(
        @Schema(description = "lesson.rowVersion mà trang đang hiện.")
        @NotNull @Min(0) Long expectedVersion,
        @NotNull @Valid LessonInput lesson) {
    }

    /**
     * Lưu cấu trúc: thông tin khóa, mục tiêu, chương, thứ tự bài và điều kiện hoàn thành. Không có chỗ cho nội dung
     * bài, nên lưu cấu trúc không thể ghi đè bài người khác đang viết.
     */
    public record StructureRequest(
        @Schema(description = "revision.structureVersion mà trang đang hiện.")
        @NotNull @Min(0) Long expectedStructureVersion,
        @Positive Long programId,
        @Positive Long moduleId,
        @Size(max = 255) String title,
        @Size(max = 30000) String summary,
        @Pattern(regexp = Level.PATTERN) String level,
        @NotNull @Pattern(regexp = Requirement.PATTERN) String defaultRequirement,
        @Positive Long coverAssetId,
        @Size(max = 50) String coverIcon,
        @Pattern(regexp = "#[0-9A-Fa-f]{6}") String coverColor,
        @NotNull @Size(max = 100) List<@NotBlank @Size(max = 2000) String> objectives,
        @NotNull @Size(max = 100) List<@NotNull @Valid StructureChapter> chapters,
        @Min(0) @Max(100000) int rewardPoints,
        @Positive Long finalQuizId,
        @Schema(description = "Mọi bài bị xóa, kèm version người xóa đã xem; thiếu hoặc cũ thì bị từ chối.")
        @Size(max = LearningLimits.MAX_LESSONS_PER_COURSE) List<@NotNull @Valid DeletedLesson> deletedLessons) {
        public StructureRequest {
            deletedLessons = deletedLessons == null ? List.of() : deletedLessons;
        }

        /** Phần thông tin khóa ở dạng dùng chung với lưu cả bản nháp; danh sách chương ở đây chỉ mang ID và tên. */
        public DraftContent content() {
            return new DraftContent(programId, moduleId, title, summary, level, defaultRequirement, coverAssetId,
                coverIcon, coverColor, objectives, chapters.stream().map(StructureChapter::input).toList(),
                rewardPoints, finalQuizId);
        }
    }

    public record StructureChapter(
        @Schema(description = "ID chương đã lưu; null với chương mới.", nullable = true) @Positive Long chapterId,
        @NotBlank @Size(max = 255) String title,
        @NotNull @Size(max = 100) List<@NotNull @Valid StructureLesson> lessons) {

        private ChapterInput input() {
            return new ChapterInput(title, lessons.stream().map(StructureLesson::input).toList(), chapterId);
        }
    }

    /** Bài đã lưu chỉ cần ID; các trường còn lại chỉ dùng khi tạo bài mới, vì chúng thuộc về lần lưu bài. */
    public record StructureLesson(
        @Schema(description = "ID bài đã lưu; null với bài mới.", nullable = true) @Positive Long lessonId,
        @Size(max = 255) String title,
        @Pattern(regexp = LessonType.PATTERN) String lessonType,
        @DecimalMin("0") @DecimalMax(LearningLimits.MAX_MEDIA_DURATION_TEXT) BigDecimal estimatedDurationSeconds) {

        private LessonInput input() {
            return new LessonInput(title, lessonType,
                estimatedDurationSeconds == null ? BigDecimal.ZERO : estimatedDurationSeconds, true, null,
                List.of(), null, null, lessonId);
        }
    }

    public record DeletedLesson(@NotNull @Positive Long lessonId, @NotNull @Min(0) Long expectedVersion) {
    }

    public record ChapterInput(@NotBlank @Size(max = 255) String title,
                               @NotNull @Size(max = 100) List<@Valid LessonInput> lessons,
                               @Schema(description = "ID của chương đã lưu trong bản nháp này; null với chương mới.",
                                   nullable = true)
                               @Positive Long chapterId) {
        public ChapterInput(String title, List<LessonInput> lessons) {
            this(title, lessons, null);
        }
    }

    public record LessonInput(
        @NotBlank @Size(max = 255) String title,
        @NotNull @Pattern(regexp = LessonType.PATTERN) String lessonType,
        @NotNull @DecimalMin("0") @DecimalMax(LearningLimits.MAX_MEDIA_DURATION_TEXT)
        BigDecimal estimatedDurationSeconds,
        boolean isRequired,
        @Positive Long quizId,
        @NotNull @Size(max = 100) List<@Valid BlockInput> blocks,
        @Positive Long scormPackageId,
        @Schema(description = "Điều kiện SCORM: completed_or_passed (mặc định khi bỏ trống) hoặc passed. "
            + "Chỉ gửi cho bài SCORM; trạng thái do SCO cung cấp, không suy từ điểm raw.")
        @Pattern(regexp = ScormCompletion.PATTERN)
        String scormCompletionRule,
        @Schema(description = "ID của bài đã lưu trong bản nháp này; null với bài mới. Bài giữ ID qua mọi lần lưu.",
            nullable = true)
        @Positive Long lessonId) {
        public LessonInput(String title, String lessonType, BigDecimal estimatedDurationSeconds,
                           boolean isRequired, Long quizId, List<BlockInput> blocks, Long scormPackageId,
                           String scormCompletionRule) {
            this(title, lessonType, estimatedDurationSeconds, isRequired, quizId, blocks, scormPackageId,
                scormCompletionRule, null);
        }

        public LessonInput(String title, String lessonType, BigDecimal estimatedDurationSeconds,
                           boolean isRequired, Long quizId, List<BlockInput> blocks, Long scormPackageId) {
            this(title, lessonType, estimatedDurationSeconds, isRequired, quizId, blocks, scormPackageId, null);
        }

        public LessonInput(String title, String lessonType, BigDecimal estimatedDurationSeconds,
                           boolean isRequired, Long quizId, List<BlockInput> blocks) {
            this(title, lessonType, estimatedDurationSeconds, isRequired, quizId, blocks, null);
        }
    }

    public record BlockInput(
        @NotNull @Pattern(regexp = BlockType.PATTERN) String blockType,
        @NotBlank @Size(max = 255) String title,
        @Size(max = 100000) String body,
        @Pattern(regexp = BodyFormat.PATTERN) String bodyFormat,
        @NotNull @Pattern(regexp = CompletionMode.PATTERN) String completionMode,
        @DecimalMin("1") @DecimalMax("100") BigDecimal completionThreshold,
        boolean isRequired,
        @NotNull @Size(max = 20) List<@Valid AssetUse> assets,
        @NotNull @Size(max = 200) List<@Valid StepInput> steps,
        List<VideoChapterInput> videoChapters,
        List<TranscriptLineInput> transcript,
        boolean allowSeeking,
        @Schema(description = "Chỉ khối flow (Mô phỏng luồng): đối tượng và bước chuyển; null với loại khác.",
            nullable = true)
        FlowModel flow,
        @Schema(description = "Chỉ khối flow: Kịch bản Nhập vai, gồm cả đáp án; null khi khối chỉ để xem.",
            nullable = true)
        RoleplayModel roleplay,
        @Schema(description = "ID của khối đã lưu trong bản nháp này; null với khối mới.", nullable = true)
        @Positive Long blockId,
        @Schema(description = "Khối chữ mà trang không sửa: giữ nguyên chữ đang lưu, có thể người khác đang gõ. "
            + "Chỉ dùng khi lưu từng bài.")
        boolean keepText) {

        public BlockInput(String blockType, String title, String body, String bodyFormat, String completionMode,
                          BigDecimal completionThreshold, boolean isRequired, List<AssetUse> assets,
                          List<StepInput> steps, List<VideoChapterInput> videoChapters,
                          List<TranscriptLineInput> transcript, boolean allowSeeking, FlowModel flow,
                          RoleplayModel roleplay, Long blockId) {
            this(blockType, title, body, bodyFormat, completionMode, completionThreshold, isRequired, assets, steps,
                videoChapters, transcript, allowSeeking, flow, roleplay, blockId, false);
        }

        public BlockInput(String blockType, String title, String body, String bodyFormat, String completionMode,
                          BigDecimal completionThreshold, boolean isRequired, List<AssetUse> assets,
                          List<StepInput> steps, List<VideoChapterInput> videoChapters,
                          List<TranscriptLineInput> transcript, boolean allowSeeking, FlowModel flow,
                          RoleplayModel roleplay) {
            this(blockType, title, body, bodyFormat, completionMode, completionThreshold, isRequired, assets, steps,
                videoChapters, transcript, allowSeeking, flow, roleplay, null);
        }

        public BlockInput(String blockType, String title, String body, String bodyFormat, String completionMode,
                          BigDecimal completionThreshold, boolean isRequired, List<AssetUse> assets,
                          List<StepInput> steps, List<VideoChapterInput> videoChapters,
                          List<TranscriptLineInput> transcript, boolean allowSeeking) {
            this(blockType, title, body, bodyFormat, completionMode, completionThreshold, isRequired, assets, steps,
                videoChapters, transcript, allowSeeking, null, null);
        }
    }

    /** Mốc của khối video; service kiểm tra số lượng, độ dài, thứ tự và giới hạn thời lượng. */
    public record VideoChapterInput(BigDecimal startSeconds, String title) {
    }

    /** Một đoạn transcript của khối video; startSeconds null = không có thời điểm (đều null hoặc đều có, xem service). */
    public record TranscriptLineInput(
        @Schema(description = "Giây bắt đầu của đoạn. null = đoạn không có thời điểm; một transcript hoặc đều có "
            + "thời điểm (không âm, tăng ngặt), hoặc đều null; trộn hai loại bị từ chối.", nullable = true)
        BigDecimal startSeconds,
        String text) {
    }

    public record AssetUse(
        @NotNull @Positive Long assetId,
        @NotNull @Pattern(regexp = AssetUsage.PATTERN) String usage,
        @Size(max = 5000) String caption,
        @Size(max = 255) String altText) {
    }

    public record StepInput(@NotBlank @Size(max = 255) String title,
                            @Size(max = 10000) String description) {
    }

    public record GroupRequest(
        @NotNull @Positive Long ownerOrgId,
        @NotBlank @Size(max = 50) String code,
        @NotBlank @Size(max = 255) String name,
        @Size(max = 10000) String description) {
    }

    public record MembersRequest(@NotNull @Min(0) Long expectedVersion,
                                  @NotNull @Size(max =
                                      LearningLimits.MAX_GROUP_MEMBERS) List<@NotBlank @Size(max =
                                          20) String> userIds) {
    }

    public record ShareRequest(@NotNull @Positive Long orgId, boolean includeDescendants,
                               boolean canAssign, boolean canSelfEnroll, boolean active) {
    }

    public record AssignmentRequest(
        @NotNull @Positive Long revisionId,
        @NotNull @Positive Long assigningOrgId,
        @Size(max = 255) String title,
        @NotNull Instant startAt,
        Instant dueAt,
        @NotNull @Pattern(regexp = Requirement.PATTERN) String requirement,
        @NotNull @Pattern(regexp = EnrollmentMode.PATTERN) String enrollmentMode,
        boolean reminderEnabled,
        @Min(0) @Max(365) int reminderDaysBefore,
        @NotBlank @Size(max = 100) String idempotencyKey,
        @NotEmpty @Size(max = LearningLimits.MAX_ASSIGNMENT_TARGETS) List<@Valid TargetInput> targets) {
    }

    public record TargetInput(
        @NotNull @Pattern(regexp = TargetType.PATTERN) String targetType,
        @Size(max = 20) String userId,
        @Positive Long teamId,
        @Positive Long orgId,
        @Positive Long groupId,
        boolean includeDescendants) {
    }

    public record RevisionChangeRequest(
        @NotBlank @Size(max = 64) String impactToken,
        @NotNull @Positive Long enrollmentId,
        @NotNull @Min(0) Long expectedVersion,
        @NotNull @Positive Long targetRevisionId,
        @NotNull @Pattern(regexp = RevisionChangeMode.PATTERN)
        String mode,
        @NotBlank @Size(max = 2000) String reason,
        Instant dueAt,
        @NotBlank @Size(max = 100) String idempotencyKey) { }

    public record RevokeRequest(@NotBlank @Size(max = 2000) String reason) {
    }

    /** Lịch mới của đợt giao; thay toàn bộ các trường lịch, dueAt null nghĩa là không có hạn. */
    public record AssignmentScheduleRequest(
        @NotNull @Min(0) Long expectedVersion,
        @NotNull Instant startAt,
        Instant dueAt,
        boolean reminderEnabled,
        @Min(0) @Max(365) int reminderDaysBefore) {
    }

    public record ProgressRequest(
        @NotNull UUID sessionId,
        @NotNull @Min(1) Long sessionFence,
        @NotNull @Pattern(regexp = ProgressEvent.PATTERN)
        String eventType,
        @Positive Long assetId,
        boolean playing,
        @NotNull @Min(0) Long expectedVersion,
        @Min(1) long sequence,
        boolean complete,
        @DecimalMin("0") BigDecimal videoPositionSeconds,
        @DecimalMin("0") BigDecimal watchedFromSeconds,
        @DecimalMin("0") BigDecimal watchedToSeconds,
        @Min(1) Integer pdfPage) {
    }

    /** Trường vắng giữ nguyên giá trị đang có; phải có ít nhất một trường. */
    public record LearnerPreferencesRequest(
        @Schema(description = "Hiện tên trên bảng xếp hạng của người khác.") Boolean showOnLeaderboard,
        @Schema(description = "Nhận email nhắc hạn tự động; chỉ gửi khi máy chủ bật email nhắc học.")
        Boolean emailReminders) {
    }
}
