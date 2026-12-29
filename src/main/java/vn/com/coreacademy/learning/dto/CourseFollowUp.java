package vn.com.coreacademy.learning.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;
import vn.com.coreacademy.learning.constants.LearningLimits;

/** Theo dõi một khóa học dành cho người quản lý khóa. */
public final class CourseFollowUp {
    private CourseFollowUp() {
    }

    public record Overview(Instant dataAsOf, Long courseId, String courseCode, String courseTitle,
                           @Schema(description = "null khi khóa chưa xuất bản.") Long publishedRevisionId,
                           Integer publishedRevisionNo,
                           @Schema(description = "false khi khóa tạm dừng, lưu trữ hoặc chưa xuất bản: không nhắc và "
                               + "không gia hạn được cho ai.") boolean open,
                           @Schema(description = "Số ngày không hoạt động để tính là chậm và đang dừng.") int idleDays,
                           Counts counts,
                           @Schema(description = "Câu hỏi và báo nội dung chưa trả lời của khóa.") long waitingQuestions,
                           @Schema(description = "Các nhóm có học viên trong khóa.") List<Team> teams) {
    }

    /** notStarted và overdue có thể trùng người; notStarted không gồm người chưa đến ngày mở. */
    public record Counts(Long learners, Long notStarted, Long notOpen, Long slow, Long overdue, Long completed,
                         BigDecimal averageProgress) {
    }

    public record Team(Long id, String name) {
    }

    public record Learner(String userId, String fullName, String orgName, String teamName, Long revisionId,
                          Integer revisionNo,
                          @Schema(description = "Đang học phiên bản khác phiên bản đã xuất bản.") boolean olderRevision,
                          @Schema(description = "completed | overdue | slow | not_open | not_started | in_progress")
                          String state,
                          @Schema(description = "Trạng thái học của báo cáo, độc lập với quá hạn.") String status,
                          BigDecimal progressPercent, Instant dueAt,
                          @Schema(description = "Ngày mở khi state = not_open.") Instant opensAt, Instant lastActivityAt,
                          @Schema(description = "null là nhắc được; khác null là mã lý do không nhắc được.")
                          String remindBlockedBy,
                          @Schema(description = "null là gia hạn được; khác null là mã lý do.") String extendBlockedBy) {
    }

    public record LessonStops(Instant dataAsOf, Long revisionId, Integer revisionNo,
                              @Schema(description = "Phiên bản đã xuất bản và các phiên bản còn người đang học.")
                              List<Revision> revisions, List<LessonStop> lessons,
                              @Schema(description = "null khi phiên bản không có bài kiểm tra cuối khóa.")
                              Long stoppedAtFinalExam,
                              @Schema(description = "Đang dừng nhưng không xác định được bài.") long unknownPosition) {
    }

    public record Revision(Long id, Integer revisionNo, boolean published, long inProgress,
                           @Schema(description = "Số người đang dừng, mọi vị trí.") long stopped) {
    }

    public record LessonStop(Long lessonId, String title, String chapterTitle, String lessonType, boolean required,
                             @Schema(description = "Tổng của ba số sau.") long stopped, long opened, long notOpened,
                             long failed, @Schema(description = "Số người đã hoàn thành bài.") long completed) {
    }

    public record RemindRequest(
        @NotEmpty @Size(max = LearningLimits.MAX_FOLLOW_UP_LEARNERS) List<@NotBlank @Size(max = 20) String> userIds) {
    }

    public record ExtendRequest(
        @NotEmpty @Size(max = LearningLimits.MAX_FOLLOW_UP_LEARNERS) List<@Valid @NotNull ExtendLearner> learners,
        @NotNull Instant dueAt,
        @NotBlank @Size(max = LearningLimits.MAX_EXTEND_REASON_LENGTH) String reason) {
    }

    public record ExtendLearner(
        @NotBlank @Size(max = 20) String userId,
        @Schema(description = "Hạn người gọi đang thấy; khác hạn hiện tại thì người đó nhận CHANGED.")
        Instant shownDueAt) {
    }

    public record PersonResult(String userId, String fullName,
                               @Schema(description = "DONE hoặc mã lý do không thực hiện.") String code) {
    }

    /** Hai số về email null khi hệ thống chưa bật email nhắc học. */
    public record RemindResult(List<PersonResult> results, Integer emailExpected, Integer withoutEmail) {
    }

    public record ExtendResult(List<PersonResult> results) {
    }
}
