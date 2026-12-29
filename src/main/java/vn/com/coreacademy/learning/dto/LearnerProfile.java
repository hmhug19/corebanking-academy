package vn.com.coreacademy.learning.dto;

import java.time.Instant;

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
        Counts counts) {
    }

    @Schema(description = "Mỗi khóa đếm một lần, theo lần học hiện hành như báo cáo đào tạo.")
    public record Counts(
        Long courses,
        Long completed,
        Long inProgress,
        Long notStarted,
        @Schema(description = "Trùng với inProgress và notStarted, không cộng thêm vào courses.") Long overdue) {
    }
}
