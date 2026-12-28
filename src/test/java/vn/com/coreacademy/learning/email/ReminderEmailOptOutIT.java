package vn.com.coreacademy.learning.email;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;

/** Người học tắt email tự động trong hồ sơ; email do quản lý nhắc vẫn đến. */
class ReminderEmailOptOutIT extends EmailReminderTestSupport {
    private static final String PREFERENCES = "/api/v1/me/learning/preferences";
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);

    private JsonNode preferences(String user) {
        return api.ok(user, get(PREFERENCES));
    }

    private JsonNode save(String user, Map<String, Object> change) {
        return api.ok(user, api.put(change, PREFERENCES));
    }

    @Test
    void emailsAreOnUntilTheLearnerTurnsThemOff() {
        String user = learner("Trần Bình");
        String other = learner("Lê Chi");
        assertThat(preferences(user).path("emailReminders").asBoolean()).isTrue();

        JsonNode saved = save(user, Map.of("emailReminders", false));

        assertThat(saved.path("emailReminders").isBoolean()).isTrue();
        assertThat(saved.path("emailReminders").asBoolean()).isFalse();
        assertThat(preferences(user).path("emailReminders").asBoolean()).isFalse();
        assertThat(preferences(other).path("emailReminders").asBoolean()).as("của người khác không đổi").isTrue();
    }

    @Test
    void eachPreferenceIsSavedOnItsOwn() {
        String user = learner("Trần Bình");

        save(user, Map.of("showOnLeaderboard", false));
        save(user, Map.of("emailReminders", false));
        assertThat(preferences(user).path("showOnLeaderboard").asBoolean()).isFalse();
        save(user, Map.of("showOnLeaderboard", true));

        assertThat(preferences(user).path("showOnLeaderboard").asBoolean()).isTrue();
        assertThat(preferences(user).path("emailReminders").asBoolean()).isFalse();
    }

    @Test
    void anEmptyChangeAndANonLearnerAreRefused() {
        api.error(learner("Trần Bình"), api.put(Map.of(), PREFERENCES), "CORE-VALIDATION_FAILED");
        api.http(ADMIN, api.put(Map.of("emailReminders", false), PREFERENCES), 403, "CORE-ACCESS_DENIED");
    }

    @Test
    void noAutomaticEmailIsSentAndTurningItBackOnDoesNotCatchUp() {
        String user = learner("Trần Bình");
        assign(course("Sắp đến hạn", 1), endOf(WEDNESDAY), 2, user);
        assign(course("Đã quá hạn", 1), at(MONDAY, "08:00"), 1, user);
        save(user, Map.of("emailReminders", false));

        emails.run(at(MONDAY, "09:00"));
        assertThat(inbox()).isEmpty();
        assertThat(items(user)).allMatch(item -> item.endsWith("skipped OPTED_OUT")).hasSize(2);

        save(user, Map.of("emailReminders", true));
        emails.run(at(MONDAY, "10:00"));
        emails.run(at(TUESDAY, "09:00"));
        assertThat(inbox()).as("nhắc hạn đã bỏ qua không được gửi bù").isEmpty();

        assign(course("Khóa mới", 1), endOf(WEDNESDAY), 1, user);
        emails.run(at(TUESDAY, "09:30"));
        assertThat(onlyMail().text()).contains("Khóa mới").doesNotContain("Sắp đến hạn", "Đã quá hạn");
    }

    @Test
    void anEmailAlreadyWaitingIsDroppedToo() {
        String user = learner("Trần Bình");
        assign(course("Sắp đến hạn", 1), endOf(WEDNESDAY), 2, user);
        SMTP.stop();
        try {
            emails.run(at(MONDAY, "09:00"));
        } finally {
            SMTP.start();
        }
        assertThat(deliveries(user)).containsExactly("pending SMTP_UNAVAILABLE");
        save(user, Map.of("emailReminders", false));

        emails.run(at(MONDAY, "09:30"));

        assertThat(inbox()).isEmpty();
        assertThat(deliveries(user)).isEqualTo(List.of("skipped OPTED_OUT"));
    }

    @Test
    void aManagersReminderStillArrives() {
        String user = learner("Trần Bình");
        Course course = course("Khóa một", 1);
        long assignment = assign(course, endOf(WEDNESDAY), user);
        save(user, Map.of("emailReminders", false));
        remind(assignment, at(MONDAY, "09:00"));

        emails.run(at(MONDAY, "09:05"));

        assertThat(onlyMail().to()).isEqualTo(address(user));
    }
}
