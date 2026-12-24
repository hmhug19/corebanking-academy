package vn.com.coreacademy.learning.dto;

import java.time.Instant;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import vn.com.coreacademy.common.dto.FieldViolation;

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
        @Schema(description = "draft, published hoặc archived.") String status,
        @Schema(description = "Số người đang theo lộ trình.") int activeLearners,
        @Schema(description = "Trong số đang theo, số người có chặng quá hạn.") int overdueLearners) {
    }

    /** Tiến độ và quá hạn cùng quy tắc với bản đồ mà người học thấy. */
    public record PathLearner(
        String userId,
        String fullName,
        @Schema(description = "existing, active, completed, left hoặc withdrawn.") String state,
        @Schema(description = "Chặng đang học; null khi đã xong mọi chặng hoặc không theo lộ trình.")
        String currentStageName,
        @Schema(description = "Số khóa bắt buộc đã xong.") int requiredDone,
        int requiredTotal,
        @Schema(description = "Hạn của chặng đang học; null khi không có hạn hoặc chưa mở.") Instant dueAt,
        @Schema(description = "Đã học xong chặng đang mở, chặng tiếp theo sẽ mở trong ít phút.") boolean openingSoon,
        @Schema(description = "Có chặng quá hạn mà chưa xong.") boolean overdue,
        @Schema(description = "Lý do kết thúc, ví dụ lý do thu hồi; null khi không có.") String endReason) {
    }

    public record GivePathResult(
        @Schema(description = "Số người vừa được giao; người đang theo hoặc đã xong không tính.") int given) {
    }

    public record PathEditPreview(
        @Schema(description = "Số người đang theo có phần chưa học xong bị thay đổi.") int affectedLearners,
        @Schema(description = "Số khóa bắt buộc thêm vào lộ trình, kể cả khóa tự chọn chuyển thành bắt buộc.")
        int requiredAdded,
        @Schema(description = "Số khóa thôi bắt buộc hoặc bị bỏ khỏi lộ trình.") int requiredRemoved,
        @Schema(description = "Mọi lỗi chặn việc lưu, field theo cây gửi lên; rỗng khi lưu được.")
        List<FieldViolation> problems) {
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
