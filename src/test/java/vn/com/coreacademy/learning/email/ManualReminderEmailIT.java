package vn.com.coreacademy.learning.email;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static vn.com.coreacademy.assessment.support.ApiClient.delete;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.unique;

/** Quản lý bấm "Nhắc học" thì người học nhận email, trong giờ làm việc và chỉ khi còn cần nhắc. */
class ManualReminderEmailIT extends EmailReminderTestSupport {
    private static final LocalDate FRIDAY = LocalDate.of(2030, 1, 11);
    private static final Instant DUE = endOf(FRIDAY);

    @Autowired
    private MeterRegistry meters;

    @Test
    void aReminderReachesTheLearnerWithTheApprovedContent() throws Exception {
        String user = learner("Nguyễn Minh An");
        Course course = course("Nghiệp vụ tiền gửi cơ bản", 10);
        long assignment = assign(course, DUE, user);
        progress(user, course, 7);
        remind(assignment, at(MONDAY, "09:00"));

        emails.run(at(MONDAY, "09:05"));

        Mail mail = onlyMail();
        String lesson = WEB + "/lesson/" + course.id() + "/" + lessons(course).get(7);
        assertThat(mail.to()).isEqualTo(address(user));
        assertThat(mail.subject()).isEqualTo("Quản lý nhắc bạn học tiếp: Nghiệp vụ tiền gửi cơ bản");
        assertThat(mail.text().strip()).isEqualTo("""
            Chào Nguyễn Minh An,

            Quản lý vừa nhắc bạn hoàn thành khóa học dưới đây. Bạn chỉ còn 3 bài nữa là xong.

            - Nghiệp vụ tiền gửi cơ bản
              Đã xong 7/10 bài
              Hạn thứ Sáu, 11/01/2030
              Học tiếp bài 8: %s

            --
            Bạn nhận email này vì quản lý đã bấm nhắc học cho khóa bạn được giao trên CHAN Academy.""".formatted(lesson));
        assertThat(mail.html()).contains("Chào Nguyễn Minh An,", "Đã xong 7/10 bài", "Hạn thứ Sáu, 11/01/2030",
            "href=\"" + lesson + "\"", ">Học tiếp bài 8</a>").doesNotContain("/profile");
        assertThat(mail.raw().getFrom()[0].toString()).isEqualTo("CHAN Academy <academy@chan.test>");
        assertThat(mail.raw().getHeader("Auto-Submitted")).containsExactly("auto-generated");
        assertThat(mail.raw().getMessageID()).endsWith("@chan.test>");
        assertThat(deliveries(user)).containsExactly("sent");

        emails.run(at(MONDAY, "09:06"));
        assertThat(inbox()).hasSize(1);
    }

    @Test
    void finishedEmailsAreCountedByKindAndResultOnly() {
        String user = learner("Trần Bình");
        String missing = learner("Lê Chi");
        setEmail(missing, null);
        double sent = counted("sent", "none");
        double skipped = counted("skipped", "NO_EMAIL");
        remind(assign(course("Khóa một", 1), DUE, user, missing), at(MONDAY, "09:00"));

        emails.run(at(MONDAY, "09:05"));

        assertThat(counted("sent", "none") - sent).isEqualTo(1);
        assertThat(counted("skipped", "NO_EMAIL") - skipped).isEqualTo(1);
    }

    private double counted(String status, String reason) {
        Counter counter = meters.find("learning.reminder.email").tags("kind", "MANUAL", "status", status, "reason",
            reason).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void aCourseNotStartedLinksToTheCoursePage() {
        String user = learner("Trần Bình");
        Course course = course("An toàn thông tin", 6);
        remind(assign(course, DUE, user), at(MONDAY, "09:00"));

        emails.run(at(MONDAY, "09:05"));

        assertThat(onlyMail().text()).contains("Chưa bắt đầu, khóa có 6 bài",
            "Bắt đầu học: " + WEB + "/course/" + course.id());
    }

    @Test
    void finishedLessonsButNotTheCourseSaysWhatIsLeft() {
        String user = learner("Trần Bình");
        Course course = course("An toàn thông tin", 2);
        long assignment = assign(course, DUE, user);
        progress(user, course, 2);
        remind(assignment, at(MONDAY, "09:00"));

        emails.run(at(MONDAY, "09:05"));

        assertThat(onlyMail().text()).contains("Đã xong 2/2 bài, còn bước hoàn thành khóa",
            "Học tiếp: " + WEB + "/course/" + course.id());
    }

    @Test
    void anOverdueCourseIsSaidToBeStillOpen() {
        String user = learner("Trần Bình");
        Course course = course("An toàn thông tin", 6);
        remind(assign(course, at(MONDAY, "08:00"), user), at(MONDAY, "09:00"));

        emails.run(at(MONDAY, "09:05"));

        assertThat(onlyMail().text()).contains("Quản lý vừa nhắc bạn", "đã qua hạn, nhưng bạn vẫn học tiếp được");
    }

    @Test
    void remindersOfOnePersonWithinFiveMinutesShareOneEmail() {
        String user = learner("Trần Bình");
        Course first = course("Khóa một", 2);
        Course second = course("Khóa hai", 2);
        remind(assign(first, DUE, user), at(MONDAY, "09:00"));
        remind(assign(second, endOf(MONDAY), user), at(MONDAY, "09:04"));

        emails.run(at(MONDAY, "09:04"));
        assertThat(inbox()).as("chờ đủ 5 phút để gộp").isEmpty();
        emails.run(at(MONDAY, "09:05"));
        emails.run(at(MONDAY, "09:10"));

        Mail mail = onlyMail();
        assertThat(mail.subject()).isEqualTo("Quản lý nhắc bạn học 2 khóa học");
        assertThat(mail.text().indexOf("- Khóa hai")).as("hạn gần nhất đứng đầu")
            .isPositive().isLessThan(mail.text().indexOf("- Khóa một"));
    }

    @Test
    void clicksOutsideWorkingHoursWaitForTheNextWindow() {
        String user = learner("Trần Bình");
        remind(assign(course("Khóa một", 1), endOf(LocalDate.of(2030, 1, 31)), user), at(FRIDAY, "17:30"));

        emails.run(at(FRIDAY, "17:40"));
        emails.run(at(FRIDAY.plusDays(1), "09:00"));
        calendar(FRIDAY.plusDays(3), "HOLIDAY");
        emails.run(at(FRIDAY.plusDays(3), "09:00"));
        emails.run(at(FRIDAY.plusDays(4), "07:59"));
        assertThat(inbox()).isEmpty();

        emails.run(at(FRIDAY.plusDays(4), "08:00"));
        assertThat(recipients()).containsExactly(address(user));
    }

    @Test
    void aReminderOlderThanTheNextWorkingDayExpires() {
        String user = learner("Trần Bình");
        remind(assign(course("Khóa một", 1), DUE, user), at(MONDAY, "09:00"));

        emails.run(at(MONDAY.plusDays(1), "17:00"));
        emails.run(at(MONDAY.plusDays(2), "09:00"));

        assertThat(inbox()).isEmpty();
        assertThat(deliveries(user)).containsExactly("expired");
    }

    static Stream<Arguments> noLongerNeeded() {
        return Stream.of(
            change("COMPLETED", (test, given) -> test.complete(given.user(), given.course())),
            change("REVOKED", (test, given) -> test.api.ok(INSTRUCTOR, test.api.post(Map.of("reason", "Test"),
                "/api/v1/learning-assignments/{a}/revoke", given.assignment()))),
            change("DUE_CHANGED", (test, given) -> test.reschedule(given.assignment(),
                Instant.parse("2020-01-01T00:00:00Z"), DUE.plusSeconds(86400), null)),
            change("COURSE_UNAVAILABLE", (test, given) -> test.jdbc.update(
                "update learning_hub.courses set lifecycle_status = 'paused' where course_id = ?", given.course().id())),
            change("READ_IN_APP", (test, given) -> test.api.ok(given.user(), test.api.post(Map.of(),
                "/api/v1/me/learning/reminders/{r}/read", test.reminder(given.user())))),
            change("READ_IN_APP", (test, given) -> test.api.ok(given.user(),
                delete("/api/v1/me/learning/reminders/{r}", test.reminder(given.user())))),
            change("ACCOUNT_INACTIVE", (test, given) -> test.jdbc.update(
                "update learning_hub.users set status = 'locked' where user_id = ?", given.user())),
            change("NO_EMAIL", (test, given) -> test.setEmail(given.user(), null)),
            change("NO_EMAIL", (test, given) -> test.setEmail(given.user(), "khong phai email")),
            change("ADDRESS_NOT_ALLOWED", (test, given) -> test.setEmail(given.user(), "ai.do@outside.test")),
            change("ADDRESS_NOT_ALLOWED", (test, given) -> test.setEmail(given.user(), "ai.do@sub." + DOMAIN)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("noLongerNeeded")
    void whatChangedAfterTheClickIsCheckedBeforeSending(String reason, BiConsumer<ManualReminderEmailIT, Given> change) {
        String user = learner("Trần Bình");
        Course course = course("Khóa một", 2);
        long assignment = assign(course, DUE, user);
        remind(assignment, at(MONDAY, "09:00"));
        change.accept(this, new Given(user, course, assignment));

        emails.run(at(MONDAY, "09:05"));

        assertThat(inbox()).isEmpty();
        assertThat(deliveries(user)).containsExactly("skipped " + reason);
    }

    @Test
    void anAddressOnTheListIsAllowedWhateverItsCase() {
        String user = learner(unique("E").replaceAll("[^A-Za-z0-9]", ""), "Trần Bình", "Duoc.Nhan@Outside.test");
        try {
            remind(assign(course("Khóa một", 2), DUE, user), at(MONDAY, "09:00"));
            emails.run(at(MONDAY, "09:05"));
            assertThat(recipients()).singleElement().asString().isEqualToIgnoringCase(LISTED_ADDRESS);
        } finally {
            setEmail(user, null);
        }
    }

    @Test
    void userTextCannotBreakTheMessage() throws Exception {
        String user = learner("<b>An</b> & \"Bình\"");
        Course course = course("Tiền <script>alert(1)</script>\r\nBcc: ai.do@chan.test", 2);
        remind(assign(course, DUE, user), at(MONDAY, "09:00"));

        emails.run(at(MONDAY, "09:05"));

        Mail mail = onlyMail();
        assertThat(mail.html()).doesNotContain("<script>", "<b>An")
            .contains("&lt;script&gt;", "&lt;b&gt;An&lt;/b&gt; &amp; &quot;Bình&quot;");
        assertThat(mail.subject()).doesNotContain("\n", "\r").startsWith("Quản lý nhắc bạn học: Tiền <script>");
        assertThat(mail.raw().getHeader("Bcc")).isNull();
        assertThat(mail.raw().getAllRecipients()).hasSize(1);
    }

    @Test
    void theInAppReminderStaysAsItWas() {
        String user = learner("Trần Bình");
        long assignment = assign(course("Khóa một", 2), DUE, user);
        remind(assignment, at(MONDAY, "09:00"));
        Map<String, Object> before = reminderRow(user);

        emails.run(at(MONDAY, "09:05"));

        assertThat(inbox()).hasSize(1);
        assertThat(reminderRow(user)).isEqualTo(before).containsEntry("status", "pending").containsEntry("sent_at", null);
        // Giờ thật còn trước 2030: đưa nhắc về quá khứ để chuông của app hiện nó như bình thường.
        jdbc.update("update learning_hub.learning_reminders set scheduled_at = now() - interval '1 minute'");
        JsonNode bell = api.ok(user, get("/api/v1/me/learning/reminders"));
        assertThat(bell.size()).isEqualTo(1);
    }

    @Test
    void theLogHoldsNoAddressAndNoContent() {
        List<String> lines = logOf(() -> {
            String user = learner("Người Trong Thư");
            String refused = learner("Người Bị Chặn");
            setEmail(refused, "ai.do@outside.test");
            Course course = course("Khóa trong thư", 2);
            remind(assign(course, DUE, user, refused), at(MONDAY, "09:00"));
            emails.run(at(MONDAY, "09:05"));
        });

        assertThat(lines).anyMatch(line -> line.contains("Reminder email deliveryId=") && line.contains("status=sent"))
            .anyMatch(line -> line.contains("reason=ADDRESS_NOT_ALLOWED"))
            .noneMatch(line -> line.contains("@") && line.contains(".test"))
            .noneMatch(line -> line.contains("Người Trong Thư") || line.contains("Khóa trong thư"));
    }

    @Test
    void healthStaysUpWithoutTheMailServer() throws Exception {
        SMTP.stop();
        try {
            assertThat(api.raw(null, get("/actuator/health")).getStatus()).isEqualTo(200);
        } finally {
            SMTP.start();
        }
    }

    private record Given(String user, Course course, long assignment) {
    }

    private static Arguments change(String reason, BiConsumer<ManualReminderEmailIT, Given> change) {
        return arguments(reason, change);
    }

    private long reminder(String user) {
        return ((Number) reminderRow(user).get("reminder_id")).longValue();
    }

    private Map<String, Object> reminderRow(String user) {
        return jdbc.queryForMap("""
            select m.* from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id where r.user_id = ?
            """, user);
    }
}
