package vn.com.coreacademy.learning;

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
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER_2;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.REPORT_VIEWER;
import static vn.com.coreacademy.learning.RoleplayFixtures.block;
import static vn.com.coreacademy.learning.RoleplayFixtures.firstBlock;
import static vn.com.coreacademy.learning.RoleplayFixtures.roleplay;

/** Kết quả Nhập vai cho người có quyền sửa khóa: chỉ số tổng, mỗi người tính một lần theo câu trả lời đầu tiên. */
class RoleplayResultsIT extends AssessmentIntegrationTest {
    private static final String KEY = "kich-ban-1";
    private static final String RESULTS = "/api/v1/courses/{c}/roleplays/{k}/results";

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

    /** Khối hoàn thành bằng lượt chơi, để học viên chơi xong được giao học lại. */
    private Draft published() {
        Map<String, Object> block = block(roleplay(KEY));
        block.put("completionMode", "roleplay");
        Draft draft = roleplays.draft();
        roleplays.save(draft, block);
        roleplays.publish(draft);
        return draft;
    }

    private void answer(Draft draft, String learner, String decision, String... options) {
        JsonNode block = firstBlock(roleplays.learnerCourse(learner, draft).path("content"));
        for (String option : options) {
            api.ok(learner, api.post(Map.of("decisionId", decision, "optionId", option),
                "/api/v1/me/lessons/{l}/blocks/{b}/roleplay/answers", block.path("lessonId").asLong(),
                block.path("id").asLong()));
        }
    }

    private JsonNode results(Draft draft) {
        return api.ok(INSTRUCTOR, get(RESULTS, draft.courseId, KEY));
    }

    private static JsonNode decision(JsonNode results, String id) {
        for (JsonNode decision : results.path("decisions")) {
            if (id.equals(decision.path("decisionId").asText())) {
                return decision;
            }
        }
        throw new AssertionError("no decision " + id + " in " + results);
    }

    @Test
    void eachPersonCountsOnceByTheirVeryFirstAnswer() {
        Draft draft = published();
        roleplays.assign(draft, LEARNER);
        roleplays.assign(draft, LEARNER_2);
        answer(draft, LEARNER, "d1", "d1a", "d1b");
        answer(draft, LEARNER, "d2", "d2b");
        answer(draft, LEARNER_2, "d1", "d1b");

        // Học lại ở phiên bản sau, lần này đúng ngay: vẫn chỉ tính lựa chọn đầu tiên của lần học đầu.
        draft.track(roleplays.nextDraft(draft.courseId));
        roleplays.publish(draft);
        roleplays.assign(draft, LEARNER, "retake");
        answer(draft, LEARNER, "d1", "d1b");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_hub.roleplay_answers WHERE course_id = ? "
            + "AND user_id = ? AND decision_id = 'd1'", Integer.class, draft.courseId, LEARNER)).isEqualTo(2);

        JsonNode results = results(draft);
        JsonNode d1 = decision(results, "d1");
        assertThat(d1.path("answered").asInt()).isEqualTo(2);
        assertThat(d1.path("rightFirstPercent").asInt()).isEqualTo(50);
        assertThat(d1.path("commonWrong").path("optionId").asText()).isEqualTo("d1a");
        assertThat(d1.path("commonWrong").path("people").asInt()).isEqualTo(1);
        JsonNode d2 = decision(results, "d2");
        assertThat(d2.path("answered").asInt()).isEqualTo(1);
        assertThat(d2.path("rightFirstPercent").asInt()).isEqualTo(100);
        assertThat(d2.path("commonWrong").isNull()).isTrue();
        assertThat(results.toString()).doesNotContain(LEARNER, LEARNER_2, "userId", "fullName");
    }

    @Test
    void nobodyAnsweredYetIsAnEmptyList() {
        assertThat(results(published()).path("decisions").isEmpty()).isTrue();
    }

    @Test
    void onlySomeoneWhoMayEditTheCourseReadsThem() {
        Draft draft = published();
        roleplays.assign(draft, LEARNER);
        for (String refused : new String[] {LEARNER, REPORT_VIEWER}) {
            api.http(refused, get(RESULTS, draft.courseId, KEY), 403, "CORE-ACCESS_DENIED");
        }
        assertThat(api.ok(ADMIN, get(RESULTS, draft.courseId, KEY)).path("decisions").isArray()).isTrue();
    }
}
