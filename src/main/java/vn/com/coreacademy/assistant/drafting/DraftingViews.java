package vn.com.coreacademy.assistant.drafting;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.Difficulty;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.QuestionType;
import vn.com.coreacademy.assessment.constants.AssessmentLimits;
import vn.com.coreacademy.assistant.course.GenerationSchemas;
import vn.com.coreacademy.learning.dto.LearningRequests;

/** What the drafting endpoints receive and send. */
public final class DraftingViews {
    private DraftingViews() {
    }

    @Schema(description = """
        Một bước đã tới của phiên; proposal theo từng bước.
        - Bước 1: BasicsProposal; bước 2: OutlineProposal; bước 3: RulesProposal.
        - Bước 4: AudienceProposal gồm targets và publishBlockers.
        - lessonNotes chỉ có ở bước 2 đã chốt: mô tả và phần nguồn của từng bài theo id bài đã lưu.
        """)
    public record StepView(int step, String state, JsonNode proposal, List<String> notes,
                           OffsetDateTime updateTime,
                           @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode lessonNotes) {
        /** Always null; a page opened before the in-house assistant stopped drafting still requires it. */
        @JsonProperty
        public String error() {
            return null;
        }
    }

    /** A page opened before the in-house assistant stopped drafting still requires the fields added as methods. */
    @Schema(description = """
        Phiên soạn khóa học của Trợ lý ngoài; steps chỉ gồm các bước đã tới, tăng dần.
        - sourceName là tên tài liệu mà Trợ lý ngoài đọc trên máy tác giả.
        - proposer luôn là external; conversationId, source và error luôn null, chỉ giữ cho trang mở từ bản trước.
        """)
    public record SessionView(long id, String status, int currentStep, Long courseId, Long revisionId,
                              List<StepView> steps, OffsetDateTime createTime, OffsetDateTime updateTime,
                              String sourceName) {
        @JsonProperty
        public String proposer() {
            return DraftingStates.EXTERNAL;
        }

        @JsonProperty
        public Long conversationId() {
            return null;
        }

        @JsonProperty
        public Object source() {
            return null;
        }

        @JsonProperty
        public String error() {
            return null;
        }
    }

    /** Chốt bước 1: the course create command built from the page's current values. */
    @Schema(description = "Chốt bước 1: lệnh tạo khóa học từ giá trị hiện có trên trang.")
    public record BasicsConfirm(@NotNull @Valid LearningRequests.CreateCourse course) {
    }

    /** Chốt bước 2: the draft (chapters and lessons) as the page holds it now. */
    @Schema(description = "Chốt bước 2: cấu trúc (thông tin khóa, chương, thứ tự bài) như trên trang, không có nội dung "
        + "bài. Trang mở từ bản phát hành trước gửi draft thay cho structure; chỉ gửi một trong hai.")
    public record OutlineConfirm(@Valid LearningRequests.DraftRequest draft,
                                 @Valid LearningRequests.StructureRequest structure) {
        @AssertTrue(message = "Gửi cấu trúc của khóa học để chốt bước này.")
        @Schema(hidden = true)
        public boolean isOnePart() {
            return draft == null ^ structure == null;
        }
    }

    /**
     * Chốt bước 3: the draft (rules and bonus points) as the page holds it, the competency of the questions and the
     * questions the author kept, as edited. Removed questions are simply not sent.
     */
    @Schema(description = "Chốt bước 3: bản nháp (điều kiện, điểm thưởng), năng lực của câu hỏi (bắt buộc khi còn câu "
        + "hỏi) và các câu hỏi được giữ lại, đã sửa; tạo bài kiểm tra cuối khóa mới từ các câu này.")
    public record RulesConfirm(@Valid LearningRequests.DraftRequest draft, @Positive Long competencyId,
                               @NotNull @Size(max = AssessmentLimits.MAX_QUESTION_COUNT)
                               List<@NotNull @Valid DraftQuestion> questions,
                               @Valid LearningRequests.StructureRequest structure) {
        @AssertTrue(message = "Gửi cấu trúc của khóa học để chốt bước này.")
        @Schema(hidden = true)
        public boolean isOnePart() {
            return draft == null ^ structure == null;
        }

        /** Thông tin khóa mà trang gửi, dù ở dạng cấu trúc hay cả bản nháp. */
        LearningRequests.DraftContent content() {
            return structure == null ? draft.content() : structure.content();
        }
    }

    /** A draft question as the page holds it: the step 3 proposal's shape. */
    public record DraftQuestion(
        @NotNull @Pattern(regexp = QuestionType.PATTERN) String type,
        @NotBlank @Size(max = AssessmentLimits.MAX_QUESTION_TEXT) String content,
        @Size(max = AssessmentLimits.MAX_QUESTION_TEXT) String explanation,
        @NotNull @Pattern(regexp = Difficulty.PATTERN) String difficulty,
        @NotNull @Size(min = AssessmentLimits.MIN_OPTIONS, max = AssessmentLimits.MAX_OPTIONS)
        List<@NotNull @Valid DraftOption> options,
        @Size(max = GenerationSchemas.MAX_TITLE) String sourceSection) {
    }

    public record DraftOption(@NotBlank @Size(max = AssessmentLimits.MAX_QUESTION_TEXT) String content,
                              boolean correct) {
    }
}
