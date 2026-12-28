package vn.com.coreacademy.learning.email;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.mail.BodyPart;
import jakarta.mail.Message.RecipientType;
import jakarta.mail.Multipart;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.learning.service.LearningActivityService;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.unique;

/**
 * Nhắc học qua email với SMTP giả chạy trong tiến trình test. Mỗi ca dựng dữ liệu bằng API thật, gọi một lượt của tiến
 * trình nền tại một thời điểm cho trước rồi xem thư. Mốc thời gian đặt ở năm 2030 để hạn luôn ở tương lai so với đồng hồ
 * thật; 07/01/2030 là thứ Hai.
 */
abstract class EmailReminderTestSupport extends AssessmentIntegrationTest {
    static final String DOMAIN = "chan.test";
    static final String LISTED_ADDRESS = "duoc.nhan@outside.test";
    static final String WEB = "https://academy.test";
    static final LocalDate MONDAY = LocalDate.of(2030, 1, 7);
    static final Instant ENABLED_AT = at(LocalDate.of(2030, 1, 1), "00:00");

    static final GreenMail SMTP = new GreenMail(new ServerSetup(freePort(), "127.0.0.1", ServerSetup.PROTOCOL_SMTP));

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EmailReminderService emails;

    ApiClient api;
    AssessmentFixtures fixtures;
    private final List<String> learners = new ArrayList<>();

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry registry) {
        if (!SMTP.getSmtp().isRunning()) {
            SMTP.start();
        }
        // Spring giữ mọi context tới hết lượt test: trả kết nối khi rảnh để tổng số không vượt giới hạn của PostgreSQL.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "5");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "0");
        registry.add("spring.datasource.hikari.idle-timeout", () -> "10000");
        registry.add("app.email-reminder.enabled", () -> "true");
        registry.add("app.email-reminder.web-base-url", () -> WEB);
        registry.add("app.email-reminder.allowed-domains", () -> DOMAIN);
        registry.add("app.email-reminder.allowed-addresses", () -> LISTED_ADDRESS);
        registry.add("app.email-reminder.smtp.host", () -> "127.0.0.1");
        registry.add("app.email-reminder.smtp.port", () -> SMTP.getSmtp().getPort());
        registry.add("app.email-reminder.smtp.security", () -> "none");
        registry.add("app.email-reminder.smtp.from", () -> "academy@chan.test");
    }

    @BeforeEach
    void cleanSlate() throws Exception {
        api = new ApiClient(mvc, json);
        fixtures = new AssessmentFixtures(api, jdbc);
        // Các ca dùng chung database: nhắc và hạn của ca trước không được lẫn vào thư của ca sau.
        jdbc.update("delete from learning_hub.email_delivery_items");
        jdbc.update("delete from learning_hub.email_deliveries");
        jdbc.update("delete from learning_hub.learning_reminders");
        jdbc.update("update learning_hub.assignment_recipients set status = 'revoked'");
        jdbc.update("delete from learning_hub.working_calendar_days where calendar_date >= '2030-01-01'");
        jdbc.update("""
            insert into learning_hub.email_reminder_state (state_id, enabled_at, paused) values (1, ?, false)
            on conflict (state_id) do update set enabled_at = excluded.enabled_at, paused = false
            """, Timestamp.from(ENABLED_AT));
        SMTP.purgeEmailFromAllMailboxes();
    }

    /** Database dùng chung với các lớp test khác: học viên của ca này không được lọt vào bảng xếp hạng của chúng. */
    @AfterEach
    void retireLearners() {
        learners.forEach(id -> jdbc.update(
            "update learning_hub.users set status = 'inactive' where user_id = ?", id));
    }

    /** Cổng cố định suốt JVM để SMTP giả tắt rồi bật lại vẫn đúng cổng backend đang trỏ tới. */
    static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    static Instant at(LocalDate day, String time) {
        return LocalDateTime.parse(day + "T" + time).atZone(LearningActivityService.ZONE).toInstant();
    }

    static Instant endOf(LocalDate day) {
        return at(day, "23:59:59");
    }

    // ---- Dữ liệu ----

    String learner(String fullName) {
        String id = unique("E").replaceAll("[^A-Za-z0-9]", "");
        return learner(id, fullName, id.toLowerCase() + "@" + DOMAIN);
    }

    String learner(String id, String fullName, String email) {
        long role = jdbc.queryForObject("select role_id from learning_hub.roles where code = 'LEARNER'", Long.class);
        Map<String, Object> body = new HashMap<>(Map.of("userId", id, "username", id, "fullName", fullName,
            "orgId", fixtures.orgId(), "initialPassword", "Temp@123",
            "initialRoleGrants", List.of(Map.of("roleId", role, "scope", "OWN"))));
        body.put("email", email);
        assertThat(api.raw(ADMIN, api.post(body, "/api/v1/users")).getStatus()).isEqualTo(201);
        learners.add(id);
        api.ok(id, api.put(Map.of("currentPassword", "Temp@123", "newPassword", "Demo@456"), "/api/v1/auth/password"));
        return id;
    }

    static String address(String user) {
        return user.toLowerCase() + "@" + DOMAIN;
    }

    /** Khóa có số bài bắt buộc cho trước; bài đầu do API tạo, các bài sau chép từ bài đầu. */
    Course course(String title, int lessons) {
        Course course = fixtures.course();
        jdbc.update("update learning_hub.course_revisions set title = ? where revision_id = ?", title,
            course.revisionId());
        for (int i = 1; i < lessons; i++) {
            jdbc.update("""
                insert into learning_hub.course_lessons (chapter_id, title, lesson_type, estimated_duration_seconds,
                    is_required, sort_no, created_by, updated_by)
                select chapter_id, 'Bài ' || ?, lesson_type, estimated_duration_seconds, true, sort_no + ?, created_by,
                    updated_by
                from learning_hub.course_lessons where lesson_id = ?
                """, i + 1, i, course.lessonId());
        }
        return course;
    }

    List<Long> lessons(Course course) {
        return jdbc.queryForList("""
            select l.lesson_id from learning_hub.course_lessons l
            join learning_hub.course_chapters c on c.chapter_id = l.chapter_id
            where c.revision_id = ? order by c.sort_no, l.sort_no
            """, Long.class, course.revisionId());
    }

    long assign(Course course, Instant due, String... users) {
        return assign(course, due, null, users);
    }

    /** Giao khóa bằng API; reminderDaysBefore null là đợt giao tắt nhắc học. */
    long assign(Course course, Instant due, Integer reminderDaysBefore, String... users) {
        Map<String, Object> body = new HashMap<>();
        body.put("revisionId", course.revisionId());
        body.put("assigningOrgId", fixtures.orgId());
        body.put("title", "Đợt nhắc email");
        body.put("startAt", "2020-01-01T00:00:00Z");
        body.put("dueAt", due == null ? null : due.toString());
        body.put("requirement", "mandatory");
        body.put("enrollmentMode", "continue");
        body.put("reminderEnabled", reminderDaysBefore != null);
        body.put("reminderDaysBefore", reminderDaysBefore == null ? 0 : reminderDaysBefore);
        body.put("idempotencyKey", unique("assign"));
        body.put("targets", Arrays.stream(users).map(user -> Map.of("targetType", "user", "userId", user,
            "includeDescendants", false)).toList());
        JsonNode created = api.ok(INSTRUCTOR, api.post(body, "/api/v1/courses/{c}/assignments", course.id()));
        return created.path("assignment").path("id").asLong();
    }

    void reschedule(long assignment, Instant start, Instant due, Integer reminderDaysBefore) {
        long version = assignment(assignment).path("assignment").path("rowVersion").asLong();
        Map<String, Object> body = new HashMap<>();
        body.put("expectedVersion", version);
        body.put("startAt", start.toString());
        body.put("dueAt", due.toString());
        body.put("reminderEnabled", reminderDaysBefore != null);
        body.put("reminderDaysBefore", reminderDaysBefore == null ? 0 : reminderDaysBefore);
        api.ok(INSTRUCTOR, api.put(body, "/api/v1/learning-assignments/{a}/schedule", assignment));
    }

    JsonNode assignment(long id) {
        return api.ok(INSTRUCTOR, get("/api/v1/learning-assignments/{a}", id));
    }

    /** Quản lý bấm "Nhắc học" bằng API; giờ bấm được dời về thời điểm giả định của ca test. */
    JsonNode remind(long assignment, Instant clickedAt) {
        JsonNode result = api.ok(INSTRUCTOR, api.post(Map.of(),
            "/api/v1/learning-assignments/{a}/remind", assignment));
        jdbc.update("""
            update learning_hub.learning_reminders set scheduled_at = ?
            where idempotency_key like 'manual:recipient:%' and scheduled_at < '2030-01-01'
              and recipient_id in (select recipient_id from learning_hub.assignment_recipients where assignment_id = ?)
            """, Timestamp.from(clickedAt), assignment);
        return result;
    }

    long enrollment(String user, Course course) {
        return jdbc.queryForObject("""
            select enrollment_id from learning_hub.course_enrollments where user_id = ? and course_id = ?
            """, Long.class, user, course.id());
    }

    /** Người học đã xong done bài đầu và đang dở bài kế tiếp. */
    void progress(String user, Course course, int done) {
        long enrollment = enrollment(user, course);
        List<Long> lessons = lessons(course);
        for (int i = 0; i < done; i++) {
            jdbc.update("""
                insert into learning_hub.lesson_progress (enrollment_id, lesson_id, status, progress_percent,
                    completed_at, created_by, updated_by) values (?, ?, 'completed', 100, now(), ?, ?)
                """, enrollment, lessons.get(i), user, user);
        }
        jdbc.update("""
            update learning_hub.course_enrollments set status = 'in_progress', started_at = now(), last_lesson_id = ?
            where enrollment_id = ?
            """, lessons.get(Math.min(done, lessons.size() - 1)), enrollment);
    }

    void complete(String user, Course course) {
        jdbc.update("""
            update learning_hub.course_enrollments set status = 'completed', completed_at = now(), progress_percent = 100
            where enrollment_id = ?
            """, enrollment(user, course));
    }

    void calendar(LocalDate day, String type) {
        jdbc.update("insert into learning_hub.working_calendar_days (calendar_date, day_type, note) values (?, ?, ?)",
            Date.valueOf(day), type, "Test");
    }

    void setEmail(String user, String email) {
        jdbc.update("update learning_hub.users set email = ? where user_id = ?", email, user);
    }

    // ---- Kết quả ----

    /** Các dòng log backend ghi trong lúc chạy action. */
    static List<String> logOf(Runnable action) {
        List<String> lines = new CopyOnWriteArrayList<>();
        AbstractAppender appender = new AbstractAppender("email-reminder-test", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                if (event.getLoggerName().startsWith("com.icegreen")) {
                    return; // SMTP giả tự ghi địa chỉ hộp thư nó tạo; chỉ xét log của backend.
                }
                lines.add(event.getLevel() + " " + event.getMessage().getFormattedMessage()
                    + (event.getThrown() == null ? "" : event.getThrown().toString()));
            }
        };
        appender.start();
        Logger root = (Logger) LogManager.getRootLogger();
        root.addAppender(appender);
        try {
            action.run();
        } finally {
            root.removeAppender(appender);
        }
        return lines;
    }

    record Mail(String to, String subject, String text, String html, MimeMessage raw) {
    }

    static List<Mail> inbox() {
        try {
            List<Mail> result = new ArrayList<>();
            for (MimeMessage message : SMTP.getReceivedMessages()) {
                String[] parts = new String[2];
                collect((Multipart) message.getContent(), parts);
                result.add(new Mail(((InternetAddress) message.getRecipients(RecipientType.TO)[0]).getAddress(),
                    message.getSubject(), parts[0].replace("\r\n", "\n"), parts[1].replace("\r\n", "\n"), message));
            }
            return result;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void collect(Multipart content, String[] parts) throws Exception {
        for (int i = 0; i < content.getCount(); i++) {
            BodyPart part = content.getBodyPart(i);
            if (part.isMimeType("text/plain")) {
                parts[0] = (String) part.getContent();
            } else if (part.isMimeType("text/html")) {
                parts[1] = (String) part.getContent();
            } else {
                collect((Multipart) part.getContent(), parts);
            }
        }
    }

    static Mail onlyMail() {
        assertThat(inbox()).hasSize(1);
        return inbox().get(0);
    }

    static List<String> recipients() {
        return inbox().stream().map(Mail::to).sorted().toList();
    }

    /** Trạng thái và mã lý do các thư của một người, theo thứ tự lập. */
    List<String> deliveries(String user) {
        return jdbc.queryForList("""
            select status || coalesce(' ' || reason_code, '') from learning_hub.email_deliveries
            where user_id = ? order by delivery_id
            """, String.class, user);
    }

    List<String> items(String user) {
        return jdbc.queryForList("""
            select i.item_kind || ' ' || i.status || coalesce(' ' || i.reason_code, '')
            from learning_hub.email_delivery_items i
            join learning_hub.email_deliveries d on d.delivery_id = i.delivery_id
            where d.user_id = ? order by i.item_id
            """, String.class, user);
    }
}
