package vn.com.coreacademy.learning.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** Lộ trình học của nhóm dưới góc nhìn của người quản lý. */
public final class LearningPathAdminViews {
    private LearningPathAdminViews() {
    }

    public record TeamPath(
        Long teamId,
        String teamName,
        Long orgId,
        String orgName,
        @Schema(description = "Lộ trình nháp hoặc đang dùng, không có thì lộ trình ngừng dùng gần nhất; có thể null.")
        TeamPathSummary path) {
    }

    public record TeamPathSummary(
        Long pathId,
        String name,
        @Schema(description = "draft, published hoặc archived.") String status) {
    }

    public record ManagedPath(
        Long pathId,
        Long teamId,
        String teamName,
        String orgName,
        String name,
        String description,
        @Schema(description = "draft, published hoặc archived.") String status,
        @Schema(description = "Gửi lại làm expectedVersion khi lưu.") Long rowVersion,
        List<ManagedStage> stages) {
    }

    public record ManagedStage(
        Long stageId,
        String name,
        String description,
        @Schema(description = "Số ngày của chặng; null là chặng không có hạn.") Integer dueDays,
        List<ManagedCourse> courses) {
    }

    public record ManagedCourse(
        Long courseId,
        String code,
        String title,
        @Schema(description = "true: phải xong khóa này thì chặng mới xong.") boolean required,
        @Schema(description = """
            Lý do không giao được: other_org, paused, archived, unpublished, catalog_unavailable; null khi dùng được.
            """) String issue) {
    }

    public record CourseOption(
        Long courseId,
        String code,
        String title,
        String programName) {
    }
}
