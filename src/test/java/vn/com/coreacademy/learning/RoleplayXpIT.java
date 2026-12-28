package vn.com.coreacademy.learning;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.learning.RoleplayFixtures.Draft;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;
import static vn.com.coreacademy.learning.RoleplayFixtures.block;
import static vn.com.coreacademy.learning.RoleplayFixtures.firstBlock;
import static vn.com.coreacademy.learning.RoleplayFixtures.map;
import static vn.com.coreacademy.learning.RoleplayFixtures.roleplay;

/** XP nhập vai: trọng số riêng mặc định 0, mỗi người nhận một lần cho mỗi Kịch bản của một khóa. */
class RoleplayXpIT extends AssessmentIntegrationTest {
    private static final String CONFIG = "/api/v1/admin/learning/gamification/config";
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

    @AfterEach
    void backToZero() {
        weight(0);
    }

    private static Map<String, Object> config(Object... more) {
        Map<String, Object> config = map("lessonXp", 5, "quizPassXp", 30, "firstTryBonusXp", 20,
            "firstTryThresholdPercent", 90, "communityXp", 10, "communityDailyCap", 30, "levels",
            List.of(map("name", "Cấp 1", "minXp", 0), map("name", "Cấp 2", "minXp", 100_000)));
        config.putAll(map(more));
        return config;
    }

    private void weight(int xp) {
        api.ok(ADMIN, api.post(config("roleplayXp", xp), CONFIG));
    }

    /** Chơi tới hết: giải cả hai quyết định, câu thứ hai chọn sai trước. */
    private void play(Draft draft) {
        JsonNode block = firstBlock(roleplays.learnerCourse(LEARNER, draft).path("content"));
        for (String[] choice : new String[][] {{"d1", "d1b"}, {"d2", "d2a"}, {"d2", "d2b"}}) {
            api.ok(LEARNER, api.post(Map.of("decisionId", choice[0], "optionId", choice[1]),
                "/api/v1/me/lessons/{l}/blocks/{b}/roleplay/answers", block.path("lessonId").asLong(),
                block.path("id").asLong()));
        }
    }

    private List<Integer> earned(long courseId) {
        return jdbc.queryForList("SELECT amount FROM learning_hub.xp_ledger WHERE user_id = ? "
            + "AND source_kind = 'ROLEPLAY' AND source_ref = ?", Integer.class, LEARNER, courseId + ":" + KEY);
    }

    private JsonNode points() {
        return api.ok(LEARNER, get("/api/v1/me/learning/points"));
    }

    @Test
    void finishingEarnsTheWeightOnceAndShowsAsItsOwnPart() {
        weight(15);
        Draft draft = roleplays.published(roleplay(KEY), LEARNER);
        JsonNode before = points();
        play(draft);
        play(draft);
        assertThat(earned(draft.courseId)).containsExactly(15);

        JsonNode after = points();
        assertThat(after.path("parts").path("roleplay").asLong() - before.path("parts").path("roleplay").asLong())
            .isEqualTo(15);
        assertThat(after.path("total").asLong() - before.path("total").asLong()).isEqualTo(15);
        JsonNode sources = api.ok(ADMIN, get("/api/v1/reports/learning/gamification-impact")).path("xpBySource");
        assertThat(sources.findValuesAsText("source")).contains("ROLEPLAY");
    }

    @Test
    void weightZeroWritesNothingUntilAReplayAfterItIsSet() {
        weight(0);
        Draft draft = roleplays.published(roleplay(KEY), LEARNER);
        play(draft);
        assertThat(earned(draft.courseId)).isEmpty();
        weight(8);
        play(draft);
        assertThat(earned(draft.courseId)).containsExactly(8);
    }

    @Test
    void aNewRevisionEarnsNothingMoreButACopiedCourseDoes() {
        weight(15);
        // Học lại chỉ được giao sau khi đã học xong, nên khối này hoàn thành bằng chính lượt chơi.
        Map<String, Object> block = block(roleplay(KEY));
        block.put("completionMode", "roleplay");
        Draft draft = roleplays.draft();
        roleplays.save(draft, block);
        roleplays.publish(draft);
        roleplays.assign(draft, LEARNER);
        play(draft);

        draft.track(roleplays.nextDraft(draft.courseId));
        roleplays.publish(draft);
        roleplays.assign(draft, LEARNER, "retake");
        long revision = roleplays.learnerCourse(LEARNER, draft).path("content").path("revision").path("id").asLong();
        assertThat(revision).isEqualTo(draft.revisionId);
        play(draft);
        assertThat(earned(draft.courseId)).containsExactly(15);

        JsonNode copied = api.ok(INSTRUCTOR, api.post(Map.of("code", AssessmentFixtures.unique("ROLE")),
            RoleplayFixtures.COURSE + "/copy", draft.courseId));
        Draft copy = new Draft(copied.path("course").path("id").asLong(), draft.orgId, copied);
        roleplays.publish(copy);
        roleplays.assign(copy, LEARNER);
        play(copy);
        assertThat(earned(copy.courseId)).containsExactly(15);
    }

    @Test
    void aSaveWithoutTheFieldKeepsTheWeight() {
        weight(12);
        JsonNode saved = api.ok(ADMIN, api.post(config("lessonXp", 6), CONFIG));
        assertThat(saved.path("lessonXp").asInt()).isEqualTo(6);
        assertThat(saved.path("roleplayXp").asInt()).isEqualTo(12);

        JsonNode versions = api.ok(ADMIN, get(CONFIG + "/versions"));
        assertThat(versions.get(0).path("roleplayXp").asInt()).isEqualTo(12);
        assertThat(versions.get(versions.size() - 1).path("roleplayXp").asInt(-1)).isZero();
        assertThat(jdbc.queryForObject("SELECT details ->> 'roleplayXp' FROM learning_hub.audit_log WHERE action = "
            + "'GAMIFICATION_CONFIG_SAVED' AND entity_id = ?", String.class, saved.path("versionNo").asText()))
            .isEqualTo("12");
        for (int refused : new int[] {-1, 10_001}) {
            api.error(ADMIN, api.post(config("roleplayXp", refused), CONFIG), "CORE-VALIDATION_FAILED");
        }
    }
}
