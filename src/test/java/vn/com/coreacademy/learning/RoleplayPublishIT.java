package vn.com.coreacademy.learning;

import java.util.ArrayList;
import java.util.List;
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
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.assistant.drafting.DraftingPublishCheck;
import vn.com.coreacademy.learning.RoleplayFixtures.Draft;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.learning.RoleplayFixtures.at;
import static vn.com.coreacademy.learning.RoleplayFixtures.block;
import static vn.com.coreacademy.learning.RoleplayFixtures.items;
import static vn.com.coreacademy.learning.RoleplayFixtures.map;
import static vn.com.coreacademy.learning.RoleplayFixtures.roleplay;

/** Xuất bản khóa có Kịch bản chưa hoàn chỉnh bị từ chối, và lỗi chỉ đúng bài, khối, quyết định. */
class RoleplayPublishIT extends AssessmentIntegrationTest {
    private static final String BLOCK = "chapters[0].lessons[0].blocks[0].";
    private static final String NAMED = "Bài “Bài chuyển tiền”, khối “Chuyển tiền”: ";
    private static final String SCENARIO_LABEL = "Kịch bản Nhập vai đã hoàn chỉnh";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DraftingPublishCheck assistantCheck;

    private RoleplayFixtures roleplays;

    @BeforeAll
    void setUp() {
        roleplays = new RoleplayFixtures(new ApiClient(mvc, json), jdbc);
    }

    private static Map<String, Object> firstDecision(Map<String, Object> roleplay) {
        return at(roleplay, "decisions", 0);
    }

    private static Map<String, Object> firstOption(Map<String, Object> roleplay) {
        return at(firstDecision(roleplay), "options", 0);
    }

    /** Lưu được, xuất bản thì không; trả từng lỗi dạng "đường dẫn: thông báo". */
    private List<String> problems(Consumer<Map<String, Object>> change) {
        Map<String, Object> roleplay = roleplay("kich-ban-1");
        change.accept(roleplay);
        Draft draft = roleplays.draft();
        roleplays.save(draft, block(roleplay));
        assertThat(assistantCheck.blockers(draft.revisionId)).containsExactly(SCENARIO_LABEL);

        List<String> problems = new ArrayList<>();
        for (JsonNode error : roleplays.refusedPublish(draft).path("errors")) {
            problems.add(error.path("field").asText() + ": " + error.path("message").asText());
        }
        return problems;
    }

    private void refused(Consumer<Map<String, Object>> change, String field, String message) {
        assertThat(problems(change)).containsExactly(BLOCK + field + ": " + NAMED + message);
    }

    @Test
    void aCompleteScenarioPublishesAndTheAssistantAgrees() {
        Draft draft = roleplays.draft();
        roleplays.save(draft, block(roleplay("kich-ban-1")));
        assertThat(assistantCheck.blockers(draft.revisionId)).isEmpty();
        roleplays.publish(draft);
    }

    /** Bắt hoàn thành Nhập vai mà không có Kịch bản thì học viên không bao giờ học xong khối. */
    @Test
    void aBlockThatRequiresTheRunNeedsAScenario() {
        Map<String, Object> block = block(null);
        block.put("completionMode", "roleplay");
        Draft draft = roleplays.draft();
        roleplays.save(draft, block);
        assertThat(assistantCheck.blockers(draft.revisionId)).containsExactly(SCENARIO_LABEL);

        JsonNode error = roleplays.refusedPublish(draft).path("errors").get(0);
        assertThat(error.path("field").asText()).isEqualTo(BLOCK + "roleplay");
        assertThat(error.path("message").asText())
            .isEqualTo(NAMED + "cần hoàn thành nhập vai nhưng chưa có Kịch bản.");
    }

    @Test
    void theVaiAndTheContextAreRequired() {
        refused(r -> r.put("role", null), "roleplay.role", "chưa chọn Vai cho Nhập vai.");
        refused(r -> r.put("role", "da-xoa"), "roleplay.role", "Vai không còn trong luồng.");
        refused(r -> r.put("context", " "), "roleplay.context", "chưa có bối cảnh cho Nhập vai.");
    }

    @Test
    void aDecisionIsRequiredAndItsStepMustExist() {
        refused(r -> items(r, "decisions").clear(), "roleplay.decisions", "Kịch bản chưa có quyết định nào.");
        refused(r -> firstDecision(r).put("step", "da-xoa"), "roleplay.decisions[0].step",
            "quyết định thứ 1 gắn với một bước không còn trong luồng.");
    }

    @Test
    void aStepTheVaiDoesNotSendNeedsASituation() {
        refused(r -> firstDecision(r).put("step", "s2"), "roleplay.decisions[0].situation",
            "bước 2 không do Vai thực hiện nên quyết định ở bước này cần một Tình huống.");
        refused(r -> firstDecision(r).put("situation", map("title", "NAPAS không phản hồi", "text", "")),
            "roleplay.decisions[0].situation.text", "Tình huống ở bước 3 chưa có nội dung.");
        refused(r -> firstDecision(r).put("situation", map("title", "", "text", "Quá 30 giây.")),
            "roleplay.decisions[0].situation.title", "Tình huống ở bước 3 chưa có tên.");
    }

    @Test
    void everyDecisionNeedsCompleteOptionsAndOneRight() {
        refused(r -> at(firstDecision(r), "options", 1).put("right", false), "roleplay.decisions[0].options",
            "quyết định ở bước 3 chưa có đáp án đúng.");
        refused(r -> items(firstDecision(r), "options").remove(0), "roleplay.decisions[0].options",
            "quyết định ở bước 3 cần ít nhất 2 lựa chọn.");
        refused(r -> firstOption(r).put("label", ""), "roleplay.decisions[0].options[0].label",
            "quyết định ở bước 3, lựa chọn 1 chưa có tên.");
        refused(r -> firstOption(r).put("consequence", ""), "roleplay.decisions[0].options[0].consequence",
            "quyết định ở bước 3, lựa chọn 1 chưa có hậu quả.");
        refused(r -> firstOption(r).put("why", ""), "roleplay.decisions[0].options[0].why",
            "quyết định ở bước 3, lựa chọn 1 chưa có giải thích.");
        refused(r -> firstOption(r).put("target", "da-xoa"), "roleplay.decisions[0].options[0].target",
            "quyết định ở bước 3, lựa chọn 1 gửi tới một đối tượng không còn trong luồng.");
    }

    @Test
    void everyProblemComesBackAtOnce() {
        assertThat(problems(r -> {
            r.put("context", "");
            firstOption(r).put("why", "");
            at(r, "decisions", 1).put("step", "da-xoa");
        })).hasSize(3);
    }
}
