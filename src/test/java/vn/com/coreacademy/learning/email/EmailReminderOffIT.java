package vn.com.coreacademy.learning.email;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;

/** Mặc định tính năng tắt: "Nhắc học" chạy như trước và không có gì liên quan tới email xảy ra. */
class EmailReminderOffIT extends AssessmentIntegrationTest {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EmailReminderService emails;

    @Autowired
    private EmailReminderTask task;

    @Test
    void remindingStaysInTheApp() {
        ApiClient api = new ApiClient(mvc, json);
        AssessmentFixtures fixtures = new AssessmentFixtures(api, jdbc);
        AssessmentFixtures.Course course = fixtures.course(LEARNER);
        long assignment = jdbc.queryForObject(
            "select assignment_id from learning_hub.course_assignments where course_id = ?", Long.class, course.id());
        long before = deliveries();

        JsonNode result = api.ok(INSTRUCTOR, api.post(Map.of(), "/api/v1/learning-assignments/{a}/remind", assignment));
        emails.run(Instant.now());

        assertThat(result.path("reminded").asInt()).isEqualTo(1);
        assertThat(result.path("emailExpected").isIntegralNumber()).isFalse();
        assertThat(api.ok(INSTRUCTOR, get("/api/v1/learning-assignments/{a}", assignment)).path("emailSummary")
            .isObject()).isFalse();
        assertThat(api.ok(LEARNER, get("/api/v1/me/learning/reminders")).findValuesAsText("courseId"))
            .contains(String.valueOf(course.id()));
        assertThat(deliveries()).isEqualTo(before);
    }

    @Test
    void startingWithTheFeatureOffForgetsWhenItWasOn() {
        jdbc.update("update learning_hub.email_reminder_state set enabled_at = ?", Timestamp.from(Instant.now()));

        task.start();

        assertThat(jdbc.queryForObject("select enabled_at from learning_hub.email_reminder_state", Timestamp.class))
            .isNull();
    }

    @Test
    void theEmailPreferenceDoesNotExist() {
        ApiClient api = new ApiClient(mvc, json);
        String preferences = "/api/v1/me/learning/preferences";

        assertThat(api.ok(LEARNER, get(preferences)).path("emailReminders").asText("")).isIn("", "null");
        api.error(LEARNER, api.put(Map.of("emailReminders", false), preferences), "CORE-VALIDATION_FAILED");
    }

    private long deliveries() {
        return jdbc.queryForObject("select count(*) from learning_hub.email_deliveries", Long.class);
    }
}
