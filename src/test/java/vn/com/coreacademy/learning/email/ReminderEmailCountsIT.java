package vn.com.coreacademy.learning.email;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;

/** Quản lý thấy bao nhiêu người được nhắc qua email và bao nhiêu người chưa có email. */
class ReminderEmailCountsIT extends EmailReminderTestSupport {
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final Instant DUE = endOf(MONDAY.plusDays(4));

    private void assertSummary(long assignment, int emailed, int withoutEmail, int notAllowed, int failed) {
        JsonNode summary = assignment(assignment).path("emailSummary");
        assertThat(json.convertValue(summary, Map.class)).isEqualTo(Map.of("emailed", emailed,
            "withoutEmail", withoutEmail, "notAllowed", notAllowed, "failed", failed));
    }

    @Test
    void remindingTellsHowManyWillGetAnEmail() {
        String reached = learner("Trần Bình");
        String missing = learner("Lê Chi");
        setEmail(missing, null);
        String broken = learner("Phạm Dũng");
        setEmail(broken, "khong-phai-email");
        String outside = learner("Vũ Em");
        setEmail(outside, "em@outside.test");
        long assignment = assign(course("Khóa một", 1), DUE, reached, missing, broken, outside);

        JsonNode first = remind(assignment, at(MONDAY, "09:00"));

        assertThat(first.path("reminded").asInt()).isEqualTo(4);
        assertThat(first.path("emailExpected").asInt()).isEqualTo(1);
        assertThat(first.path("withoutEmail").asInt()).isEqualTo(2);
        JsonNode again = remind(assignment, at(MONDAY, "09:00"));
        assertThat(again.path("reminded").asInt()).isZero();
        assertThat(again.path("emailExpected").asInt()).isZero();
        assertThat(again.path("withoutEmail").asInt()).isZero();
    }

    @Test
    void theDetailCountsEachPersonOnceAcrossDays() {
        String reached = learner("Trần Bình");
        String missing = learner("Lê Chi");
        setEmail(missing, "");
        String outside = learner("Vũ Em");
        setEmail(outside, "em@outside.test");
        String revoked = learner("Đỗ Giang");
        setEmail(revoked, null);
        long assignment = assign(course("Khóa một", 1), DUE, reached, missing, outside, revoked);
        jdbc.update("""
            update learning_hub.assignment_recipients set status = 'revoked' where user_id = ? and assignment_id = ?
            """, revoked, assignment);
        assertSummary(assignment, 0, 1, 1, 0);

        remind(assignment, at(MONDAY, "09:00"));
        emails.run(at(MONDAY, "09:05"));
        jdbc.update("update learning_hub.learning_reminders set idempotency_key = idempotency_key || ':old'");
        remind(assignment, at(TUESDAY, "09:00"));
        emails.run(at(TUESDAY, "09:05"));

        assertThat(inbox()).hasSize(2);
        assertSummary(assignment, 1, 1, 1, 0);
        assertThat(assignment(assignment).toString()).as("không lộ địa chỉ").doesNotContain("@" + DOMAIN, "outside.test");
    }

    @Test
    void aFailedEmailIsCountedUntilOneArrives() {
        String user = learner("Trần Bình");
        long assignment = assign(course("Khóa một", 1), DUE, user);
        remind(assignment, at(MONDAY, "09:00"));
        emails.run(at(MONDAY, "09:05"));
        jdbc.update("update learning_hub.email_deliveries set status = 'failed', sent_at = null");
        jdbc.update("update learning_hub.email_delivery_items set status = 'failed'");
        assertSummary(assignment, 0, 0, 0, 1);

        jdbc.update("update learning_hub.learning_reminders set idempotency_key = idempotency_key || ':old'");
        remind(assignment, at(TUESDAY, "09:00"));
        emails.run(at(TUESDAY, "09:05"));

        assertSummary(assignment, 1, 0, 0, 0);
    }

    @Test
    void anEmailSentToTheTestMailboxIsNotCounted() {
        String user = learner("Trần Bình");
        long assignment = assign(course("Khóa một", 1), DUE, user);
        remind(assignment, at(MONDAY, "09:00"));
        emails.run(at(MONDAY, "09:05"));
        jdbc.update("update learning_hub.email_deliveries set redirected = true");

        assertSummary(assignment, 0, 0, 0, 0);
    }

    @Test
    void anAssignmentOfALearningPathIsCounted() {
        String user = learner("Trần Bình");
        Course course = course("Khóa một", 1);
        long assignment = assign(course, at(MONDAY, "08:00"), 1, user);
        jdbc.update("update learning_hub.course_assignments set path_id = 999, reminder_enabled = false "
            + "where assignment_id = ?", assignment);

        emails.run(at(MONDAY, "09:00"));

        assertSummary(assignment, 1, 0, 0, 0);
    }

    @Test
    void whoeverTurnedEmailsOffIsNotRevealed() {
        String user = learner("Trần Bình");
        long assignment = assign(course("Khóa một", 1), at(MONDAY, "08:00"), 1, user);
        api.ok(user, api.put(Map.of("emailReminders", false), "/api/v1/me/learning/preferences"));

        emails.run(at(MONDAY, "09:00"));

        assertThat(deliveries(user)).containsExactly("skipped OPTED_OUT");
        assertSummary(assignment, 0, 0, 0, 0);
    }

    @Test
    void onlyAManagerSeesTheCounts() {
        String user = learner("Trần Bình");
        long assignment = assign(course("Khóa một", 1), DUE, user);

        api.http(user, get("/api/v1/learning-assignments/{a}", assignment), 403, "CORE-ACCESS_DENIED");
    }
}
