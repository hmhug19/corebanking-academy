package vn.com.coreacademy.learning.email;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;

import static org.assertj.core.api.Assertions.assertThat;

/** Email sắp đến hạn: đúng ngày nhắc của đợt giao, mỗi người tối đa một thư mỗi ngày. */
class DueSoonReminderEmailIT extends EmailReminderTestSupport {
    private static final Instant LONG_AGO = Instant.parse("2020-01-01T00:00:00Z");
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);
    private static final LocalDate FRIDAY = MONDAY.plusDays(4);

    @Autowired
    private EmailReminderTask task;

    @Test
    void coursesOfOneDayShareOneEmailNearestFirst() {
        String user = learner("Nguyễn Minh An");
        Course later = course("An toàn thông tin cho cán bộ Core Banking", 6);
        Course nearest = course("Nghiệp vụ tiền gửi cơ bản", 10);
        assign(later, endOf(FRIDAY), 4, user);
        assign(nearest, endOf(WEDNESDAY), 2, user);
        progress(user, nearest, 7);

        emails.run(at(MONDAY, "08:29"));
        assertThat(inbox()).as("trước khung giờ tự động").isEmpty();
        emails.run(at(MONDAY, "08:30"));
        emails.run(at(MONDAY, "08:31"));
        emails.run(at(MONDAY, "11:00"));

        Mail mail = onlyMail();
        assertThat(mail.subject()).isEqualTo("2 khóa học sắp đến hạn, gần nhất là thứ Tư 09/01");
        assertThat(mail.text().strip()).isEqualTo("""
            Chào Nguyễn Minh An,

            Bạn có 2 khóa học sắp đến hạn. Khóa gần nhất chỉ còn 3 bài.

            - Nghiệp vụ tiền gửi cơ bản
              Đã xong 7/10 bài
              Hạn thứ Tư, 09/01/2030
              Học tiếp bài 8: %1$s/lesson/%2$d/%3$d

            - An toàn thông tin cho cán bộ Core Banking
              Chưa bắt đầu, khóa có 6 bài
              Hạn thứ Sáu, 11/01/2030
              %1$s/course/%4$d

            --
            Bạn nhận email này vì được giao khóa học có hạn trên CHAN Academy. \
            Tắt email nhắc hạn trong Hồ sơ cá nhân: %1$s/profile""".formatted(WEB, nearest.id(),
            lessons(nearest).get(7), later.id()));
        assertThat(mail.html()).contains("href=\"" + WEB + "/profile\"");
    }

    @Test
    void twoAssignmentsOfOneEnrollmentAreOneLine() {
        String user = learner("Trần Bình");
        Course course = course("Khóa một", 2);
        assign(course, endOf(FRIDAY), 4, user);
        assign(course, endOf(WEDNESDAY), 2, user);

        emails.run(at(MONDAY, "09:00"));

        assertThat(onlyMail().text()).containsOnlyOnce("- Khóa một").contains("Hạn thứ Tư, 09/01/2030")
            .doesNotContain("thứ Sáu");
        assertThat(items(user)).containsExactly("DUE_SOON sent", "DUE_SOON sent");
    }

    @Test
    void aReminderOnADayOffIsSentTheWorkingDayBefore() {
        String weekend = learner("Cuối Tuần");
        assign(course("Nhắc thứ Bảy", 1), endOf(FRIDAY.plusDays(4)), 3, weekend);
        String holiday = learner("Ngày Lễ");
        calendar(WEDNESDAY, "HOLIDAY");
        assign(course("Nhắc ngày lễ", 1), endOf(FRIDAY), 2, holiday);

        emails.run(at(MONDAY, "09:00"));
        assertThat(inbox()).isEmpty();
        emails.run(at(TUESDAY, "09:00"));
        assertThat(recipients()).containsExactly(address(holiday));
        emails.run(at(WEDNESDAY, "09:00"));
        emails.run(at(FRIDAY, "09:00"));
        assertThat(recipients()).containsExactlyInAnyOrder(address(holiday), address(weekend));
    }

    @Test
    void aMakeupSaturdayIsAWorkingDay() {
        LocalDate saturday = FRIDAY.plusDays(1);
        calendar(saturday, "MAKEUP_WORKDAY");
        String user = learner("Làm Bù");
        assign(course("Nhắc thứ Bảy", 1), endOf(FRIDAY.plusDays(4)), 3, user);

        emails.run(at(FRIDAY, "09:00"));
        assertThat(inbox()).isEmpty();
        emails.run(at(saturday, "09:00"));
        assertThat(recipients()).containsExactly(address(user));
    }

    @Test
    void aCourseThatHasNotOpenedIsNotMentioned() {
        String user = learner("Trần Bình");
        long assignment = assign(course("Chưa mở", 1), endOf(FRIDAY), 4, user);
        reschedule(assignment, at(TUESDAY, "10:00"), endOf(FRIDAY), 4);

        emails.run(at(MONDAY, "09:00"));
        emails.run(at(TUESDAY, "09:00"));
        assertThat(inbox()).isEmpty();
        emails.run(at(WEDNESDAY, "09:00"));
        assertThat(inbox()).hasSize(1);
    }

    @Test
    void turningTheFeatureOnDoesNotSendOldReminders() {
        String user = learner("Trần Bình");
        assign(course("Nhắc cũ", 1), endOf(FRIDAY), 5, user);
        enabledAt(at(MONDAY, "00:00"));

        emails.run(at(MONDAY, "09:00"));
        assertThat(inbox()).as("nhắc hạn của Chủ nhật có trước lúc bật").isEmpty();
        assertThat(deliveries(user)).isEmpty();
    }

    @Test
    void restartingKeepsTheMarkAndTurningOnAgainDropsWaitingEmails() {
        task.start();
        assertThat(jdbc.queryForObject("select enabled_at from learning_hub.email_reminder_state", Timestamp.class)
            .toInstant()).isEqualTo(ENABLED_AT);

        String user = learner("Trần Bình");
        assign(course("Khóa một", 1), endOf(WEDNESDAY), 2, user);
        SMTP.stop();
        try {
            emails.run(at(MONDAY, "09:00"));
        } finally {
            SMTP.start();
        }
        enabledAt(at(MONDAY, "10:00"));
        emails.run(at(MONDAY, "10:30"));

        assertThat(inbox()).isEmpty();
        assertThat(deliveries(user)).containsExactly("expired");
    }

    @Test
    void aNewDueDateReplacesTheOldReminder() {
        String user = learner("Trần Bình");
        long assignment = assign(course("Khóa một", 1), endOf(WEDNESDAY), 2, user);
        SMTP.stop();
        try {
            emails.run(at(MONDAY, "08:30"));
        } finally {
            SMTP.start();
        }
        reschedule(assignment, LONG_AGO, endOf(FRIDAY), 2);

        emails.run(at(MONDAY, "09:00"));
        assertThat(inbox()).isEmpty();
        assertThat(items(user)).containsExactly("DUE_SOON skipped DUE_CHANGED");
        emails.run(at(WEDNESDAY, "09:00"));
        assertThat(onlyMail().text()).contains("Hạn thứ Sáu, 11/01/2030");
    }

    @Test
    void finishedAndReadCoursesLeaveTheEmailTheOthersStay() {
        String user = learner("Trần Bình");
        Course done = course("Đã xong", 1);
        Course read = course("Đã đọc", 1);
        Course open = course("Còn học", 1);
        for (Course course : List.of(done, read, open)) {
            assign(course, endOf(WEDNESDAY), 2, user);
        }
        SMTP.stop();
        try {
            emails.run(at(MONDAY, "08:30"));
        } finally {
            SMTP.start();
        }
        complete(user, done);
        long reminder = jdbc.queryForObject("""
            select m.reminder_id from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id
            join learning_hub.course_assignments a on a.assignment_id = r.assignment_id where a.course_id = ?
            """, Long.class, read.id());
        api.ok(user, api.post(Map.of(), "/api/v1/me/learning/reminders/{r}/read", reminder));

        emails.run(at(MONDAY, "09:00"));

        assertThat(onlyMail().text()).contains("Còn học").doesNotContain("Đã xong\n", "Đã đọc");
        assertThat(items(user)).containsExactlyInAnyOrder("DUE_SOON skipped COMPLETED",
            "DUE_SOON skipped READ_IN_APP", "DUE_SOON sent");
    }

    @Test
    void aFinishedLearnerGetsNothing() {
        String user = learner("Trần Bình");
        Course course = course("Đã xong", 1);
        assign(course, endOf(WEDNESDAY), 2, user);
        complete(user, course);

        emails.run(at(MONDAY, "09:00"));

        assertThat(inbox()).isEmpty();
    }

    @Test
    void aCourseTheManagerRemindedOfTodayIsNotRepeated() {
        String user = learner("Trần Bình");
        Course reminded = course("Quản lý đã nhắc", 1);
        Course other = course("Khóa khác", 1);
        long assignment = assign(reminded, endOf(WEDNESDAY), 2, user);
        assign(other, endOf(WEDNESDAY), 2, user);
        remind(assignment, at(MONDAY, "08:28"));

        emails.run(at(MONDAY, "08:30"));
        emails.run(at(MONDAY, "08:33"));
        emails.run(at(TUESDAY, "09:00"));

        assertThat(inbox()).hasSize(2);
        assertThat(inbox().get(0).text()).contains("Khóa khác").doesNotContain("Quản lý đã nhắc");
        assertThat(inbox().get(1).subject()).isEqualTo("Quản lý nhắc bạn học: Quản lý đã nhắc");
        assertThat(items(user)).contains("DUE_SOON skipped ALREADY_REMINDED");
    }

    @Test
    void anEmailThatMissedItsWindowIsReplannedTheNextDay() {
        String user = learner("Trần Bình");
        Course first = course("Khóa một", 1);
        assign(first, endOf(FRIDAY), 4, user);
        assign(course("Khóa hai", 1), endOf(FRIDAY), 3, user);
        SMTP.stop();
        try {
            emails.run(at(MONDAY, "08:30"));
            emails.run(at(MONDAY, "11:29"));
        } finally {
            SMTP.start();
        }
        emails.run(at(MONDAY, "11:40"));
        assertThat(inbox()).isEmpty();
        assertThat(deliveries(user)).containsExactly("expired");

        progress(user, first, 1);
        emails.run(at(TUESDAY, "08:30"));
        emails.run(at(TUESDAY, "09:00"));
        assertThat(onlyMail().text()).contains("Khóa một", "Khóa hai", "Đã xong 1/1 bài");
    }

    @Test
    void theManagersEmailGoesFirstWhenOneEmailIsLeft() {
        String automatic = learner("Tự Động");
        assign(course("Khóa một", 1), endOf(WEDNESDAY), 2, automatic);
        String manual = learner("Quản Lý Nhắc");
        remind(assign(course("Khóa hai", 1), endOf(WEDNESDAY), manual), at(MONDAY, "09:00"));
        jdbc.update("""
            insert into learning_hub.email_deliveries (user_id, kind, send_date, status, next_attempt_at,
                last_attempt_at, expires_at, planned_at)
            select 'X' || n, 'AUTO', '2030-01-06', 'sent', t, t, t, t
            from generate_series(1, 399) n, (values (cast(? as timestamptz))) v(t)
            """, Timestamp.from(at(MONDAY, "08:00")));

        emails.run(at(MONDAY, "09:05"));

        assertThat(recipients()).containsExactly(address(manual));
        emails.run(at(MONDAY, "12:00"));
        assertThat(deliveries(automatic)).containsExactly("expired");
    }

    @Test
    void aYearWithoutHolidaysInTheCalendarIsWarnedAbout() {
        assertThat(logOf(() -> emails.run(at(TUESDAY, "09:00"))))
            .anyMatch(line -> line.startsWith("WARN") && line.contains("2030"));

        calendar(LocalDate.of(2030, 9, 2), "HOLIDAY");
        assertThat(logOf(() -> emails.run(at(WEDNESDAY, "09:00")))).noneMatch(line -> line.startsWith("WARN"));
    }

    private void enabledAt(Instant when) {
        jdbc.update("update learning_hub.email_reminder_state set enabled_at = ?", Timestamp.from(when));
    }
}
