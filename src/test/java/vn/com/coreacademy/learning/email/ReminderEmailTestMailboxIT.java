package vn.com.coreacademy.learning.email;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** Chế độ thử: mọi thư về một hộp thư test, không thư nào tới người học. */
class ReminderEmailTestMailboxIT extends EmailReminderTestSupport {
    private static final String MAILBOX = "hop.thu.thu@test-mailbox.test";

    @DynamicPropertySource
    static void redirect(DynamicPropertyRegistry registry) {
        registry.add("app.email-reminder.redirect-to", () -> MAILBOX);
    }

    @Test
    void everyEmailGoesToTheTestMailboxAndNoneToTheLearner() throws Exception {
        String listed = learner("Trần Bình");
        String outside = learner("Vũ Em");
        setEmail(outside, "em@outside.test");
        String missing = learner("Lê Chi");
        setEmail(missing, null);
        long assignment = assign(course("Khóa một", 1), endOf(MONDAY.plusDays(4)), listed, outside, missing);
        JsonNode result = remind(assignment, at(MONDAY, "09:00"));
        assign(course("Khóa hai", 1), endOf(MONDAY.plusDays(2)), 2, listed);

        emails.run(at(MONDAY, "09:05"));

        assertThat(inbox()).hasSize(3).allSatisfy(mail -> {
            assertThat(mail.to()).isEqualTo(MAILBOX);
            assertThat(mail.raw().getAllRecipients()).hasSize(1);
            assertThat(mail.subject()).startsWith("[THỬ] ");
        });
        assertThat(deliveries(missing)).containsExactly("skipped NO_EMAIL");
        assertThat(result.path("emailExpected").asInt()).as("người học không nhận được gì").isZero();
        assertThat(result.path("withoutEmail").asInt()).isEqualTo(1);
        JsonNode summary = assignment(assignment).path("emailSummary");
        assertThat(summary.path("emailed").asInt()).isZero();
        assertThat(summary.path("notAllowed").asInt()).isZero();
        assertThat(summary.path("withoutEmail").asInt()).isEqualTo(1);
    }
}
