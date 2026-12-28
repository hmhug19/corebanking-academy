package vn.com.coreacademy.learning;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.learning.RoleplayFixtures.Draft;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;
import static vn.com.coreacademy.learning.RoleplayFixtures.SECRET;
import static vn.com.coreacademy.learning.RoleplayFixtures.block;
import static vn.com.coreacademy.learning.RoleplayFixtures.firstBlock;
import static vn.com.coreacademy.learning.RoleplayFixtures.roleplay;

/** Học viên chơi Nhập vai: câu hỏi không lộ đáp án, trả lời được chấm trên server, lựa chọn đầu tiên giữ nguyên. */
class RoleplayPlayIT extends AssessmentIntegrationTest {
    private static final String PLAY = "/api/v1/me/lessons/{l}/blocks/{b}/roleplay";
    private static final String KEY = "kich-ban-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    private ApiClient api;
    private RoleplayFixtures roleplays;

    @BeforeAll
    void setUp() {
        api = new ApiClient(mvc, json);
        roleplays = new RoleplayFixtures(api, jdbc);
    }

    private record Place(long lesson, long block) {
    }

    private Place place(Draft draft) {
        JsonNode block = firstBlock(roleplays.authorTree(draft));
        return new Place(block.path("lessonId").asLong(), block.path("id").asLong());
    }

    private JsonNode answer(Place at, String decision, String option) {
        return api.ok(LEARNER, api.post(Map.of("decisionId", decision, "optionId", option), PLAY + "/answers",
            at.lesson(), at.block()));
    }

    private Map<String, Object> stored(Draft draft, String decision) {
        return jdbc.queryForMap("""
            SELECT first_option_id, first_right, solved_at IS NOT NULL AS solved
              FROM learning_hub.roleplay_answers
             WHERE course_id = ? AND roleplay_key = ? AND decision_id = ? AND user_id = ?
            """, draft.courseId, KEY, decision, LEARNER);
    }

    @Test
    void thePlayShowsTheQuestionsWithoutTheKey() {
        Place at = place(roleplays.published(roleplay(KEY), LEARNER));
        JsonNode play = api.ok(LEARNER, get(PLAY, at.lesson(), at.block()));

        assertThat(play.path("role").asText()).isEqualTo("core");
        assertThat(play.path("context").asText()).isEqualTo("Khách chuyển 50 triệu.");
        assertThat(play.path("decisions")).hasSize(2);
        JsonNode first = play.path("decisions").get(0);
        assertThat(first.path("step").asText()).isEqualTo("s3");
        JsonNode option = first.path("options").get(0);
        assertThat(option.path("target").asText()).isEqualTo("so-cai");
        assertThat(names(option)).containsExactlyInAnyOrder("id", "label", "target");
        assertThat(play.toString()).doesNotContain(SECRET);
    }

    private static List<String> names(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /** Tình huống đặt ở bước của Đối tượng khác vẫn xuất bản được và học viên đọc được nội dung. */
    @Test
    void aSituationOnAnotherObjectsStepReachesTheLearner() {
        Map<String, Object> roleplay = roleplay(KEY);
        Map<String, Object> first = RoleplayFixtures.at(roleplay, "decisions", 0);
        first.put("step", "s2");
        first.put("situation", RoleplayFixtures.map("title", "Ứng dụng gửi hai lần", "text", "Hai yêu cầu giống nhau."));
        Place at = place(roleplays.published(roleplay, LEARNER));
        JsonNode situation = api.ok(LEARNER, get(PLAY, at.lesson(), at.block())).path("decisions").get(0)
            .path("situation");
        assertThat(situation.path("title").asText()).isEqualTo("Ứng dụng gửi hai lần");
        assertThat(situation.path("text").asText()).isEqualTo("Hai yêu cầu giống nhau.");
        assertThat(answer(at, "d1", "d1b").path("right").asBoolean()).isTrue();
    }

    @Test
    void anAnswerExplainsOnlyTheChosenOption() {
        Place at = place(roleplays.published(roleplay(KEY), LEARNER));
        JsonNode wrong = answer(at, "d1", "d1a");
        assertThat(wrong.path("right").asBoolean(true)).isFalse();
        assertThat(wrong.path("consequence").asText()).startsWith(SECRET).endsWith("d1a");
        assertThat(wrong.path("why").asText()).startsWith(SECRET).endsWith("d1a");
        assertThat(wrong.toString()).doesNotContain("d1b").doesNotContain("d2");
        assertThat(wrong.path("finished").asBoolean(true)).isFalse();

        JsonNode right = answer(at, "d1", "d1b");
        assertThat(right.path("right").asBoolean()).isTrue();
        assertThat(right.path("why").asText()).endsWith("d1b");
    }

    @Test
    void theFirstAnswerStaysAndTheLastSolvedDecisionFinishes() {
        Draft draft = roleplays.published(roleplay(KEY), LEARNER);
        Place at = place(draft);
        answer(at, "d1", "d1a");
        assertThat(stored(draft, "d1")).containsEntry("first_option_id", "d1a").containsEntry("first_right", false)
            .containsEntry("solved", false);

        answer(at, "d1", "d1b");
        answer(at, "d1", "d1a");
        assertThat(stored(draft, "d1")).containsEntry("first_option_id", "d1a").containsEntry("first_right", false)
            .containsEntry("solved", true);

        assertThat(answer(at, "d2", "d2b").path("finished").asBoolean()).isTrue();
        assertThat(stored(draft, "d2")).containsEntry("first_right", true).containsEntry("solved", true);
        // Chơi lại không mất kết quả đã có.
        assertThat(answer(at, "d2", "d2a").path("finished").asBoolean()).isTrue();
        assertThat(stored(draft, "d2")).containsEntry("first_option_id", "d2b");
    }

    @Test
    void someoneWithoutACurrentEnrolmentFindsNothing() {
        Place other = place(roleplays.published(roleplay(KEY)));
        api.error(LEARNER, get(PLAY, other.lesson(), other.block()), "LEARNING-NOT_FOUND");
        api.error(LEARNER, api.post(Map.of("decisionId", "d1", "optionId", "d1b"), PLAY + "/answers", other.lesson(),
            other.block()), "LEARNING-NOT_FOUND");

        Draft draft = roleplays.published(roleplay(KEY), LEARNER);
        Place at = place(draft);
        // Khối của khóa khác dưới bài của mình.
        api.error(LEARNER, get(PLAY, at.lesson(), other.block()), "LEARNING-NOT_FOUND");
        jdbc.update("UPDATE learning_hub.course_enrollments SET status = 'withdrawn' WHERE course_id = ? "
            + "AND user_id = ?", draft.courseId, LEARNER);
        api.error(LEARNER, get(PLAY, at.lesson(), at.block()), "LEARNING-NOT_FOUND");
    }

    @Test
    void aBlockWithoutAScenarioHasNoPlay() {
        Draft draft = roleplays.draft();
        roleplays.save(draft, block(null));
        roleplays.publish(draft);
        roleplays.assign(draft, LEARNER);
        Place at = place(draft);
        api.error(LEARNER, get(PLAY, at.lesson(), at.block()), "LEARNING-NOT_FOUND");
    }

    @Test
    void anUnknownDecisionOrOptionIsRefused() {
        Place at = place(roleplays.published(roleplay(KEY), LEARNER));
        for (var body : List.of(Map.of("decisionId", "dx", "optionId", "d1b"),
            Map.of("decisionId", "d1", "optionId", "d2b"))) {
            api.error(LEARNER, api.post(body, PLAY + "/answers", at.lesson(), at.block()), "CORE-VALIDATION_FAILED");
        }
    }
}
