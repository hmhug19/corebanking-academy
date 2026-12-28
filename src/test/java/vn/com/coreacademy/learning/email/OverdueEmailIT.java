package vn.com.coreacademy.learning.email;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;
import vn.com.coreacademy.learning.service.LearningPathMemberService;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.unique;

/** Email quá hạn: một lần cho mỗi nghĩa vụ học, chung thư với các khóa sắp đến hạn. */
class OverdueEmailIT extends EmailReminderTestSupport {
    private static final Instant LONG_AGO = Instant.parse("2020-01-01T00:00:00Z");
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);
    private static final LocalDate THURSDAY = MONDAY.plusDays(3);
    private static final LocalDate FRIDAY = MONDAY.plusDays(4);

    @Autowired
    private LearningPathMemberService paths;

    @Test
    void overdueCoursesLeadTheDailyEmail() {
        String user = learner("Nguyễn Minh An");
        Course overdue = course("Nghiệp vụ tiền gửi cơ bản", 10);
        Course upcoming = course("Quy trình mở tài khoản khách hàng doanh nghiệp", 8);
        assignWithoutDueSoon(overdue, endOf(MONDAY), user);
        assign(upcoming, endOf(THURSDAY), 2, user);
        progress(user, overdue, 7);
        progress(user, upcoming, 2);

        emails.run(at(TUESDAY, "08:30"));

        Mail mail = onlyMail();
        assertThat(mail.subject()).isEqualTo("Còn 3 bài để hoàn thành Nghiệp vụ tiền gửi cơ bản");
        assertThat(mail.text().strip()).isEqualTo("""
            Chào Nguyễn Minh An,

            Khóa Nghiệp vụ tiền gửi cơ bản đã qua hạn, nhưng bạn vẫn học tiếp được và tiến độ vẫn được giữ. \
            Bạn chỉ còn 3 bài.

            Đã qua hạn

            - Nghiệp vụ tiền gửi cơ bản
              Đã xong 7/10 bài
              Hạn thứ Hai, 07/01/2030
              Học tiếp bài 8: %1$s/lesson/%2$d/%3$d

            Sắp đến hạn

            - Quy trình mở tài khoản khách hàng doanh nghiệp
              Đã xong 2/8 bài
              Hạn thứ Năm, 10/01/2030
              %1$s/lesson/%4$d/%5$d

            --
            CHAN Academy chỉ gửi email quá hạn một lần cho mỗi khóa được giao. \
            Tắt email nhắc hạn trong Hồ sơ cá nhân: %1$s/profile""".formatted(WEB, overdue.id(),
            lessons(overdue).get(7), upcoming.id(), lessons(upcoming).get(2)));
    }

    @Test
    void oneObligationIsReportedOverdueOnlyOnce() {
        String user = learner("Trần Bình");
        long assignment = assignWithoutDueSoon(course("Khóa một", 2), endOf(MONDAY), user);

        emails.run(at(TUESDAY, "09:00"));
        emails.run(at(WEDNESDAY, "09:00"));
        reschedule(assignment, LONG_AGO, endOf(WEDNESDAY), 0);
        dropReminders();
        emails.run(at(THURSDAY, "09:00"));

        assertThat(inbox()).hasSize(1);
    }

    @Test
    void aDueDateMovedBeforeSendingCanStillBeReportedLater() {
        String user = learner("Trần Bình");
        long assignment = assignWithoutDueSoon(course("Khóa một", 2), endOf(MONDAY), user);
        SMTP.stop();
        try {
            emails.run(at(TUESDAY, "08:30"));
        } finally {
            SMTP.start();
        }
        reschedule(assignment, LONG_AGO, endOf(WEDNESDAY), 0);
        dropReminders();

        emails.run(at(TUESDAY, "09:00"));
        assertThat(inbox()).isEmpty();
        assertThat(items(user)).containsExactly("OVERDUE skipped DUE_CHANGED");
        emails.run(at(THURSDAY, "09:00"));
        assertThat(onlyMail().text()).contains("đã qua hạn", "Hạn thứ Tư, 09/01/2030");
    }

    @Test
    void aPathCourseIsReportedByEachLearnersOwnDueDate() {
        long team = jdbc.queryForObject("insert into learning_hub.teams (org_id, name) values (?, ?) returning team_id",
            Long.class, fixtures.orgId(), unique("Nhóm"));
        Course course = course("Khóa của lộ trình", 2);
        publishPath(team, course, 1);
        String early = member(team);
        paths.reconcileAll(at(MONDAY, "07:00"));
        String late = member(team);
        paths.reconcileAll(at(TUESDAY, "07:00"));

        emails.run(at(MONDAY, "09:00"));
        emails.run(at(TUESDAY, "09:00"));
        assertThat(inbox()).as("lộ trình không có email sắp đến hạn").isEmpty();
        emails.run(at(WEDNESDAY, "09:00"));
        assertThat(recipients()).containsExactly(address(early));
        emails.run(at(THURSDAY, "09:00"));
        assertThat(recipients()).containsExactlyInAnyOrder(address(early), address(late));
        assertThat(inbox().get(0).text()).contains("Khóa của lộ trình đã qua hạn");
    }

    @Test
    void anAssignmentWithRemindersOffIsNotReported() {
        String user = learner("Trần Bình");
        assign(course("Tắt nhắc", 1), endOf(MONDAY), user);

        emails.run(at(TUESDAY, "09:00"));

        assertThat(inbox()).isEmpty();
    }

    @Test
    void whatWasOverdueBeforeTurningOnIsNotReported() {
        String user = learner("Trần Bình");
        assignWithoutDueSoon(course("Quá hạn cũ", 1), endOf(MONDAY), user);
        jdbc.update("update learning_hub.email_reminder_state set enabled_at = ?",
            Timestamp.from(at(TUESDAY, "00:00")));

        emails.run(at(TUESDAY, "09:00"));

        assertThat(inbox()).isEmpty();
    }

    @Test
    void onlyTheLastFiveWorkingDaysAreReported() {
        String user = learner("Vừa Kịp");
        assignWithoutDueSoon(course("Đúng năm ngày", 1), endOf(MONDAY), user);
        String tooOld = learner("Quá Cũ");
        assignWithoutDueSoon(course("Hơn năm ngày", 1), endOf(MONDAY.minusDays(1)), tooOld);

        emails.run(at(MONDAY.plusDays(7), "09:00"));

        assertThat(recipients()).containsExactly(address(user));
    }

    @Test
    void aManagersReminderTodayMovesTheOverdueEmailToTheNextWorkingDay() {
        String user = learner("Trần Bình");
        long assignment = assignWithoutDueSoon(course("Khóa một", 2), endOf(THURSDAY), user);
        remind(assignment, at(FRIDAY, "08:10"));

        emails.run(at(FRIDAY, "08:15"));
        emails.run(at(FRIDAY, "08:30"));
        assertThat(inbox()).extracting(Mail::subject).containsExactly("Quản lý nhắc bạn học: Khóa một");
        emails.run(at(MONDAY.plusDays(7), "08:30"));

        assertThat(inbox()).hasSize(2);
        assertThat(inbox().get(1).subject()).isEqualTo("Bạn vẫn có thể hoàn thành Khóa một");
    }

    /** Đợt giao bật nhắc học nhưng nhắc hạn đã bị xóa, để ca test chỉ còn phần quá hạn. */
    private long assignWithoutDueSoon(Course course, Instant due, String user) {
        long assignment = assign(course, due, 0, user);
        jdbc.update("""
            delete from learning_hub.learning_reminders where recipient_id in (
                select recipient_id from learning_hub.assignment_recipients where assignment_id = ?)
            """, assignment);
        return assignment;
    }

    private void dropReminders() {
        jdbc.update("delete from learning_hub.learning_reminders");
    }

    private String member(long team) {
        String user = learner("Thành viên");
        jdbc.update("update learning_hub.users set team_id = ? where user_id = ?", team, user);
        return user;
    }

    private void publishPath(long team, Course course, int dueDays) {
        String url = "/api/v1/learning-paths";
        JsonNode draft = api.ok(ADMIN, api.post(Map.of("teamId", team, "name", unique("Lộ trình")), url));
        long id = draft.path("pathId").asLong();
        Map<String, Object> stage = new HashMap<>();
        stage.put("name", "Chặng một");
        stage.put("dueDays", dueDays);
        stage.put("courses", List.of(Map.of("courseId", course.id(), "required", true)));
        JsonNode saved = api.ok(ADMIN, api.put(Map.of("expectedVersion", draft.path("rowVersion").asLong(), "name",
            draft.path("name").asText(), "stages", List.of(stage)), url + "/{p}", id));
        api.ok(ADMIN, api.post(Map.of("expectedVersion", saved.path("rowVersion").asLong()), url + "/{p}/publish", id));
    }
}
