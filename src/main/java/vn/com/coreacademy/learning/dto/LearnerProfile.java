package vn.com.coreacademy.learning.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** Hồ sơ học tập của một người dưới góc nhìn của người phụ trách; không có email, canStudy hay nội dung bài làm. */
public final class LearnerProfile {
    private LearnerProfile() {
    }

    public record Overview(
        Instant generatedAt,
        String userId,
        String fullName,
        @Schema(description = "Đơn vị hiện tại; null khi chưa có.") String orgName,
        @Schema(description = "Nhóm hiện tại; null khi chưa có.") String teamName,
        @Schema(description = "active, locked hoặc inactive.") String accountStatus,
        Counts counts,
        @Schema(description = "Lộ trình người này đang theo hoặc đã xong; rỗng khi không có.")
        List<Path> paths) {
    }

    @Schema(description = "Mỗi khóa đếm một lần, theo lần học hiện hành như báo cáo đào tạo.")
    public record Counts(
        Long courses,
        Long completed,
        Long inProgress,
        Long notStarted,
        @Schema(description = "Trùng với inProgress và notStarted, không cộng thêm vào courses.") Long overdue) {
    }

    /** Tiến độ một lộ trình, đúng như học viên thấy ở lộ trình của mình. */
    public record Path(
        Long pathId,
        String name,
        @Schema(description = "not_started, in_progress hoặc completed.") String state,
        Integer stagesDone,
        Integer stagesTotal,
        @Schema(description = "Chặng đang mở; null khi đã xong hoặc chặng kế tiếp chưa mở.") String currentStageName,
        Instant currentStageDueAt,
        Boolean overdue,
        Integer requiredDone,
        Integer requiredTotal) {
    }

    public record Course(
        Long courseId,
        String courseCode,
        String courseTitle,
        String programName,
        @Schema(description = "not_started, in_progress hoặc completed.") String status,
        BigDecimal progressPercent,
        Boolean assigned,
        Boolean mandatory,
        Instant enrolledAt,
        Instant lastAccessAt,
        Instant completedAt,
        Instant dueAt,
        Boolean overdue,
        @Schema(description = "Nhóm lúc ghi danh; null khi trùng nhóm hiện tại hoặc không được ghi lại.")
        String enrolledTeamName) {
    }
}
