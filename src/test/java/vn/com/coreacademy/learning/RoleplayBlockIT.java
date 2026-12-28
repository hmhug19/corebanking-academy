package vn.com.coreacademy.learning;

import java.util.Map;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.learning.RoleplayFixtures.Draft;
import vn.com.coreacademy.learning.index.CourseContentChunkRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;
import static vn.com.coreacademy.learning.RoleplayFixtures.COURSE;
import static vn.com.coreacademy.learning.RoleplayFixtures.SECRET;
import static vn.com.coreacademy.learning.RoleplayFixtures.at;
import static vn.com.coreacademy.learning.RoleplayFixtures.block;
import static vn.com.coreacademy.learning.RoleplayFixtures.firstBlock;
import static vn.com.coreacademy.learning.RoleplayFixtures.items;
import static vn.com.coreacademy.learning.RoleplayFixtures.roleplay;

/** Kịch bản Nhập vai: lưu cùng khối flow, giữ qua bản nháp mới và bản sao, không bao giờ tới tay học viên. */
class RoleplayBlockIT extends AssessmentIntegrationTest {
    private static final String KEY = "kich-ban-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private CourseContentChunkRepository index;

    private ApiClient api;
    private RoleplayFixtures roleplays;

    @BeforeAll
    void setUp() {
        api = new ApiClient(mvc, json);
        roleplays = new RoleplayFixtures(api, jdbc);
    }

    private static Map<String, Object> changed(Consumer<Map<String, Object>> change) {
        Map<String, Object> roleplay = roleplay(KEY);
        change.accept(roleplay);
        return block(roleplay);
    }

    private static void assertSample(JsonNode block) {
        assertThat(block.path("hasRoleplay").asBoolean()).isTrue();
        JsonNode roleplay = block.path("roleplay");
        assertThat(roleplay.path("key").asText()).isEqualTo(KEY);
        assertThat(roleplay.path("role").asText()).isEqualTo("core");
        assertThat(roleplay.path("decisions")).hasSize(2);
        JsonNode option = roleplay.path("decisions").get(0).path("options").get(1);
        assertThat(option.path("right").asBoolean()).isTrue();
        assertThat(option.path("target").isNull()).isTrue();
        assertThat(option.path("why").asText()).isEqualTo(SECRET + "VS-d1b");
    }

    @Test
    void theAuthorsTreeKeepsTheScenario() {
        Draft draft = roleplays.draft();
        assertSample(firstBlock(roleplays.save(draft, block(roleplay(KEY)))));
        assertSample(firstBlock(roleplays.authorTree(draft)));
    }

    @Test
    void aLearnerOnlyLearnsThatAScenarioExists() {
        Draft draft = roleplays.published(roleplay(KEY), LEARNER);
        JsonNode course = roleplays.learnerCourse(LEARNER, draft);
        JsonNode block = firstBlock(course.path("content"));
        assertThat(block.path("hasRoleplay").asBoolean()).isTrue();
        assertThat(block.path("roleplay").isNull()).isTrue();
        assertThat(course.toString()).doesNotContain(SECRET).doesNotContain(KEY);

        long enrollment = course.path("card").path("enrollmentId").asLong();
        JsonNode detail = api.ok(LEARNER, get("/api/v1/me/learning/enrollments/{e}", enrollment));
        assertThat(firstBlock(detail.path("content")).path("hasRoleplay").asBoolean()).isTrue();
        assertThat(detail.toString()).doesNotContain(SECRET).doesNotContain(KEY);
    }

    @Test
    void theTextTheAssistantReadsHasNoScenario() {
        Draft draft = roleplays.published(roleplay(KEY));
        long lesson = roleplays.authorTree(draft).path("chapters").get(0).path("lessons").get(0).path("lesson")
            .path("id").asLong();
        var blocks = index.lessonBlocks(draft.revisionId, lesson);
        assertThat(blocks).hasSize(1);
        assertThat(blocks.toString()).contains("Kiểm tra số dư").doesNotContain(SECRET).doesNotContain(KEY);
    }

    @Test
    void aNewRevisionAndACopyKeepTheScenario() {
        Draft draft = roleplays.published(roleplay(KEY));
        JsonNode next = roleplays.nextDraft(draft.courseId);
        assertThat(next.path("revision").path("id").asLong()).isNotEqualTo(draft.revisionId);
        assertSample(firstBlock(next));
        assertSample(firstBlock(api.ok(INSTRUCTOR, api.post(Map.of("code", AssessmentFixtures.unique("ROLE")),
            COURSE + "/copy", draft.courseId))));
    }

    @Test
    void aFlowWithoutAScenarioIsUnchanged() {
        Draft draft = roleplays.published(null, LEARNER);
        JsonNode authored = firstBlock(roleplays.authorTree(draft));
        assertThat(authored.path("hasRoleplay").asBoolean(true)).isFalse();
        assertThat(authored.path("roleplay").isNull()).isTrue();
        assertThat(authored.path("flow").path("version").asInt()).isEqualTo(1);
        JsonNode learned = firstBlock(roleplays.learnerCourse(LEARNER, draft).path("content"));
        assertThat(learned.path("hasRoleplay").asBoolean(true)).isFalse();
        assertThat(learned.path("flow").path("steps")).hasSize(4);
    }

    @Test
    void anUnfinishedScenarioIsSaved() {
        Draft draft = roleplays.draft();
        JsonNode saved = firstBlock(roleplays.save(draft, changed(r -> {
            r.put("role", null);
            r.put("context", "   ");
            at(r, "decisions", 0).put("step", "s99");
            at(at(r, "decisions", 1), "options", 1).put("right", false);
            at(at(r, "decisions", 1), "options", 0).put("why", null);
        }))).path("roleplay");
        assertThat(saved.path("role").isNull()).isTrue();
        assertThat(saved.path("context").asText("?")).isEmpty();
        assertThat(saved.path("decisions").get(0).path("step").asText()).isEqualTo("s99");
        assertThat(saved.path("decisions").get(1).path("options").get(0).path("why").asText("?")).isEmpty();
    }

    @Test
    void textIsTrimmed() {
        Draft draft = roleplays.draft();
        JsonNode saved = firstBlock(roleplays.save(draft, changed(r -> {
            r.put("context", "  Khách chuyển tiền.\nHạn mức còn đủ.  ");
            at(at(r, "decisions", 0), "options", 0).put("label", " Ghi\nnợ ");
        }))).path("roleplay");
        assertThat(saved.path("context").asText()).isEqualTo("Khách chuyển tiền.\nHạn mức còn đủ.");
        assertThat(saved.path("decisions").get(0).path("options").get(0).path("label").asText()).isEqualTo("Ghi nợ");
    }

    @Test
    void refusesAScenarioThatBreaksItsShape() {
        Draft draft = roleplays.draft();
        refused(draft, r -> r.put("version", 2), "roleplay.version");
        refused(draft, r -> r.put("key", "x"), "roleplay.key");
        refused(draft, r -> r.put("context", "a".repeat(1001)), "roleplay.context");
        refused(draft, r -> at(r, "decisions", 1).put("id", "d1"), "roleplay.decisions[1].id");
        refused(draft, r -> at(r, "decisions", 1).put("step", "s3"), "roleplay.decisions[1].step");
        refused(draft, r -> at(r, "decisions", 0).put("prompt", "a".repeat(301)), "roleplay.decisions[0].prompt");
        refused(draft, r -> at(r, "decisions", 0).put("situation",
            RoleplayFixtures.map("title", "a".repeat(121), "text", "")), "roleplay.decisions[0].situation.title");
        refused(draft, r -> at(at(r, "decisions", 0), "options", 1).put("id", "d1a"),
            "roleplay.decisions[0].options[1].id");
        refused(draft, r -> at(at(r, "decisions", 0), "options", 0).put("label", "a".repeat(201)),
            "roleplay.decisions[0].options[0].label");
        refused(draft, r -> at(at(r, "decisions", 0), "options", 0).put("why", "a" + (char) 0x202E + "b"),
            "roleplay.decisions[0].options[0].why");
        refused(draft, r -> at(at(r, "decisions", 0), "options", 0).put("right", true),
            "roleplay.decisions[0].options");
        refused(draft, r -> {
            for (int i = 0; i < 4; i++) {
                items(at(r, "decisions", 0), "options").add(RoleplayFixtures.option("x" + i, "Khác", null, false));
            }
        }, "roleplay.decisions[0].options");
        refused(draft, r -> {
            for (int i = 0; i < 29; i++) {
                items(r, "decisions").add(RoleplayFixtures.decision("x" + i, "t" + i));
            }
        }, "roleplay.decisions");
    }

    private void refused(Draft draft, Consumer<Map<String, Object>> change, String field) {
        assertThat(roleplays.refusedField(draft, changed(change))).isEqualTo(field);
    }

    @Test
    void refusesAScenarioOnAnotherBlockTypeAndAKeyUsedTwice() {
        Draft draft = roleplays.draft();
        Map<String, Object> text = block(roleplay(KEY));
        text.putAll(RoleplayFixtures.map("blockType", "text", "body", "Nội dung.", "bodyFormat", "markdown"));
        text.remove("flow");
        assertThat(roleplays.refusedField(draft, text)).isEqualTo("roleplay");
        assertThat(roleplays.refusedField(draft, block(roleplay(KEY)), block(roleplay(KEY))))
            .isEqualTo("roleplay.key");
    }
}
