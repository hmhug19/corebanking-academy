package vn.com.coreacademy.learning;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.learning.RoleplayFixtures.Draft;
import vn.com.coreacademy.security.SecurityConstants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;
import static vn.com.coreacademy.learning.RoleplayFixtures.block;
import static vn.com.coreacademy.learning.RoleplayFixtures.firstBlock;
import static vn.com.coreacademy.learning.RoleplayFixtures.roleplay;

/** Khối đặt "Cần hoàn thành nhập vai" chỉ xong khi mọi quyết định đã được giải, và kéo theo bài học, khóa học. */
class RoleplayCompletionIT extends AssessmentIntegrationTest {
    private static final String KEY = "kich-ban-1";
    private static final String MODE = "roleplay";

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

    private record Place(long lesson, long block, long enrollment) {
    }

    private static Map<String, Object> withMode(Map<String, Object> block, String mode) {
        block.put("completionMode", mode);
        return block;
    }

    /** Khóa một bài một khối đã giao cho học viên. */
    private Place place(String mode) {
        Draft draft = roleplays.draft();
        roleplays.save(draft, withMode(block(roleplay(KEY)), mode));
        roleplays.publish(draft);
        roleplays.assign(draft, LEARNER);
        JsonNode block = firstBlock(roleplays.authorTree(draft));
        assertThat(block.path("completionMode").asText()).isEqualTo(mode);
        long enrollment = roleplays.learnerCourse(LEARNER, draft).path("card").path("enrollmentId").asLong();
        return new Place(block.path("lessonId").asLong(), block.path("id").asLong(), enrollment);
    }

    private boolean answer(Place at, String decision, String option) {
        return api.ok(LEARNER, api.post(Map.of("decisionId", decision, "optionId", option),
            "/api/v1/me/lessons/{l}/blocks/{b}/roleplay/answers", at.lesson(), at.block())).path("finished")
            .asBoolean();
    }

    private JsonNode detail(Place at) {
        return api.ok(LEARNER, get("/api/v1/me/learning/enrollments/{e}", at.enrollment()));
    }

    /** Trạng thái khối, bài và khóa như trang bài học đọc được; chưa có dòng tiến độ thì là not_started. */
    private List<String> statuses(Place at) {
        JsonNode detail = detail(at);
        return Stream.of(detail.path("blocks").path(0), detail.path("lessons").path(0), detail.path("enrollment"))
            .map(row -> row.path("status").asText("not_started")).toList();
    }

    /** "Đánh dấu hoàn thành" như trang bài học gửi. */
    private void markDone(Place at) {
        JsonNode session = learningCall(api.post(Map.of("enrollmentId", at.enrollment(), "blockId", at.block(),
            "takeover", true), "/api/v1/me/learning/sessions"));
        learningCall(api.put(Map.of("sessionId", session.path("sessionId").asText(),
            "sessionFence", session.path("sessionFence").asLong(), "expectedVersion",
            session.path("expectedVersion").asLong(), "sequence", session.path("lastAcceptedSequence").asLong() + 1,
            "eventType", "COMPLETE", "complete", true),
            "/api/v1/me/learning/enrollments/{e}/blocks/{b}/progress", at.enrollment(), at.block()));
    }

    /** Cookie media của phiên học yêu cầu claim auth-version như access token thật. */
    private JsonNode learningCall(MockHttpServletRequestBuilder request) {
        var response = api.raw(null, request.with(jwt().jwt(token -> token.subject(LEARNER)
            .claim(SecurityConstants.AUTH_VERSION_CLAIM, 0L))));
        try {
            JsonNode body = json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
            assertThat(body.path("status").asText()).as(body.toPrettyString()).isEqualTo("SUCCESS");
            return body.path("data");
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Test
    void solvingTheLastDecisionCompletesTheBlockTheLessonAndTheCourse() {
        Place at = place(MODE);
        assertThat(answer(at, "d1", "d1b")).isFalse();
        assertThat(answer(at, "d2", "d2a")).isFalse();
        assertThat(statuses(at)).doesNotContain("completed");

        assertThat(answer(at, "d2", "d2b")).isTrue();
        assertThat(statuses(at)).containsOnly("completed");
        String completedAt = detail(at).path("blocks").get(0).path("completedAt").asText();

        // Chơi lại không đổi gì.
        answer(at, "d1", "d1a");
        assertThat(statuses(at)).containsOnly("completed");
        assertThat(detail(at).path("blocks").get(0).path("completedAt").asText()).isEqualTo(completedAt);
    }

    @Test
    void markingItDoneDoesNotCompleteIt() {
        Place at = place(MODE);
        markDone(at);
        assertThat(statuses(at)).containsOnly("in_progress");

        answer(at, "d1", "d1b");
        answer(at, "d2", "d2b");
        assertThat(statuses(at)).containsOnly("completed");
    }

    @Test
    void aManualBlockIsStillCompletedByTheLearnerNotByTheRun() {
        Place at = place("manual");
        answer(at, "d1", "d1b");
        assertThat(answer(at, "d2", "d2b")).isTrue();
        assertThat(statuses(at)).doesNotContain("completed");
        markDone(at);
        assertThat(statuses(at)).containsOnly("completed");
    }

    /** Hai câu cuối gửi cùng lúc: không câu nào được phép bỏ sót câu kia. */
    @Test
    void twoLastAnswersAtOnceStillCompleteIt() {
        Place at = place(MODE);
        var first = CompletableFuture.supplyAsync(() -> answer(at, "d1", "d1b"));
        var second = CompletableFuture.supplyAsync(() -> answer(at, "d2", "d2b"));
        assertThat(List.of(first.join(), second.join())).contains(true);
        assertThat(statuses(at)).containsOnly("completed");
    }

    @Test
    void onlyAFlowBlockCanAskForIt() {
        Draft draft = roleplays.draft();
        Map<String, Object> text = withMode(block(null), MODE);
        text.put("blockType", "text");
        text.put("body", "Nội dung");
        text.put("bodyFormat", "plain");
        text.remove("flow");
        assertThat(roleplays.refusedField(draft, text)).isEqualTo("chapters");
    }
}
