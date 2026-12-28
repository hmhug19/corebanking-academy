package vn.com.coreacademy.learning.email;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;
import vn.com.coreacademy.learning.email.ScriptedSmtp.Mode;

import static org.assertj.core.api.Assertions.assertThat;

/** Thư vẫn đến khi máy chủ mail hỏng tạm thời, không đến hai lần, và người vận hành dừng được ngay. */
class EmailDeliveryResilienceIT extends EmailReminderTestSupport {
    private static final Instant DUE = endOf(LocalDate.of(2030, 1, 31));

    @Autowired
    private HikariDataSource pool;

    private ScriptedSmtp server;

    @BeforeEach
    void replaceTheMailServer() {
        int port = SMTP.getSmtp().getPort();
        SMTP.stop();
        server = new ScriptedSmtp(port, Mode.ACCEPT);
    }

    @AfterEach
    void restoreTheMailServer() {
        server.close();
        SMTP.start();
    }

    @Test
    void twoWorkersNeverSendTheSameEmail() throws Exception {
        List<String> users = learners(8);
        remind(assign(course("Khóa chung", 1), DUE, users.toArray(String[]::new)), at(MONDAY, "09:00"));

        CyclicBarrier together = new CyclicBarrier(2);
        Runnable worker = () -> {
            try {
                together.await(10, TimeUnit.SECONDS);
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
            emails.run(at(MONDAY, "09:05"));
        };
        CompletableFuture.allOf(CompletableFuture.runAsync(worker), CompletableFuture.runAsync(worker))
            .get(60, TimeUnit.SECONDS);
        // Worker không giành được khóa lập thư có thể kết thúc sớm; lượt kế tiếp không được gửi thêm thư nào.
        emails.run(at(MONDAY, "09:06"));

        assertThat(server.accepted).containsExactlyInAnyOrderElementsOf(users.stream()
            .map(EmailReminderTestSupport::address).toList());
    }

    @Test
    void aTemporaryRefusalIsRetriedLessAndLessOftenThenGivenUp() {
        String user = learners(1).get(0);
        remind(assign(course("Khóa một", 1), DUE, user), at(MONDAY, "09:00"));
        server.mode = Mode.RECIPIENT_BUSY;

        emails.run(at(MONDAY, "09:05"));
        assertThat(deliveries(user)).containsExactly("pending SMTP_TEMPORARY");
        emails.run(at(MONDAY, "09:09"));
        assertThat(server.recipientsTried).as("chưa đủ 5 phút").hasValue(1);
        emails.run(at(MONDAY, "09:10:10"));
        emails.run(at(MONDAY, "09:24"));
        assertThat(server.recipientsTried).as("chưa đủ 15 phút").hasValue(2);
        emails.run(at(MONDAY, "09:25:20"));
        emails.run(at(MONDAY, "10:09"));
        assertThat(server.recipientsTried).as("chưa đủ 45 phút").hasValue(3);
        emails.run(at(MONDAY, "10:10:30"));
        emails.run(at(MONDAY, "14:00"));

        assertThat(server.recipientsTried).hasValue(4);
        assertThat(deliveries(user)).containsExactly("failed SMTP_TEMPORARY");
    }

    @Test
    void anEmailArrivesOnceTheServerRecovers() {
        String user = learners(1).get(0);
        remind(assign(course("Khóa một", 1), DUE, user), at(MONDAY, "09:00"));
        server.mode = Mode.RECIPIENT_BUSY;
        emails.run(at(MONDAY, "09:05"));
        server.mode = Mode.ACCEPT;

        emails.run(at(MONDAY, "09:10:10"));
        emails.run(at(MONDAY, "09:20"));

        assertThat(server.accepted).containsExactly(address(user));
        assertThat(deliveries(user)).containsExactly("sent");
    }

    @Test
    void aFinalRefusalIsNotRetried() {
        String user = learners(1).get(0);
        remind(assign(course("Khóa một", 1), DUE, user), at(MONDAY, "09:00"));
        server.mode = Mode.RECIPIENT_REFUSED;

        emails.run(at(MONDAY, "09:05"));
        emails.run(at(MONDAY, "14:00"));

        assertThat(server.recipientsTried).hasValue(1);
        assertThat(deliveries(user)).containsExactly("failed SMTP_REJECTED");
    }

    @Test
    void anUnreachableServerStopsTheRunWithoutCostingAttempts() {
        List<String> users = learners(3);
        remind(assign(course("Khóa chung", 1), DUE, users.toArray(String[]::new)), at(MONDAY, "09:00"));
        server.mode = Mode.BUSY_GREETING;

        emails.run(at(MONDAY, "09:05"));
        assertThat(server.connections).as("một lần thử cho cả lượt").hasValue(1);
        assertThat(jdbc.queryForObject("select sum(attempt_count) from learning_hub.email_deliveries", Integer.class))
            .isZero();
        emails.run(at(MONDAY, "09:09"));
        assertThat(server.connections).as("nghỉ 5 phút trước khi thử lại").hasValue(1);

        server.mode = Mode.ACCEPT;
        emails.run(at(MONDAY, "09:10:10"));
        assertThat(server.accepted).hasSize(3);
    }

    @Test
    void aConnectionLostWhileSendingIsNotRetried() {
        String user = learners(1).get(0);
        remind(assign(course("Khóa một", 1), DUE, user), at(MONDAY, "09:00"));
        server.mode = Mode.DROP_AFTER_CONTENT;
        emails.run(at(MONDAY, "09:05"));
        server.mode = Mode.ACCEPT;
        emails.run(at(MONDAY, "14:00"));

        assertThat(server.accepted).isEmpty();
        assertThat(deliveries(user)).containsExactly("uncertain SMTP_NO_ANSWER");
        assertThat(items(user)).containsExactly("MANUAL uncertain SMTP_NO_ANSWER");
    }

    @Test
    void aWorkerThatDiedWhileSendingLeavesAnUncertainEmail() {
        String user = learners(1).get(0);
        remind(assign(course("Khóa một", 1), DUE, user), at(MONDAY, "09:00"));
        server.mode = Mode.BUSY_GREETING;
        emails.run(at(MONDAY, "09:05"));
        jdbc.update("update learning_hub.email_deliveries set status = 'sending', reason_code = null, lease_until = ?",
            Timestamp.from(at(MONDAY, "09:15")));
        server.mode = Mode.ACCEPT;

        emails.run(at(MONDAY, "09:14"));
        assertThat(deliveries(user)).containsExactly("sending");
        emails.run(at(MONDAY, "09:15"));

        assertThat(server.accepted).isEmpty();
        assertThat(deliveries(user)).containsExactly("uncertain WORKER_LOST");
    }

    @Test
    void aHangingServerHoldsNoDatabaseConnectionAndBlocksNothing() throws Exception {
        String user = learners(1).get(0);
        Course course = course("Khóa một", 1);
        remind(assign(course, DUE, user), at(MONDAY, "09:00"));
        server.mode = Mode.HANG_AFTER_CONTENT;

        CompletableFuture<Void> run = CompletableFuture.runAsync(() -> emails.run(at(MONDAY, "09:05")));
        assertThat(server.hanging.await(30, TimeUnit.SECONDS)).isTrue();
        assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
        String other = learners(1).get(0);
        long assignment = assign(course, DUE, other);
        assertThat(remind(assignment, at(MONDAY, "09:06")).path("reminded").asInt()).isEqualTo(1);
        assertThat(run).isNotDone();

        server.release();
        run.get(30, TimeUnit.SECONDS);
        assertThat(server.accepted).contains(address(user));
    }

    @Test
    void theDailyLimitIsSharedAndRolls() {
        List<String> users = learners(2);
        remind(assign(course("Khóa chung", 1), DUE, users.toArray(String[]::new)), at(MONDAY, "09:00"));
        // 399 thư của instance khác trong 24 giờ qua; trần mặc định là 400.
        jdbc.update("""
            insert into learning_hub.email_deliveries (user_id, kind, send_date, status, next_attempt_at,
                last_attempt_at, expires_at, planned_at)
            select 'X' || n, 'AUTO', '2030-01-06', 'sent', t, t, t, t
            from generate_series(1, 399) n, (values (cast(? as timestamptz))) v(t)
            """, Timestamp.from(at(MONDAY, "09:05").minus(23, ChronoUnit.HOURS)));

        emails.run(at(MONDAY, "09:05"));
        assertThat(server.accepted).hasSize(1);
        emails.run(at(MONDAY, "09:30"));
        assertThat(server.accepted).hasSize(1);

        emails.run(at(MONDAY, "10:06"));
        assertThat(server.accepted).hasSize(2);
    }

    @Test
    void pausingStopsTheVeryNextEmail() {
        List<String> users = learners(3);
        remind(assign(course("Khóa chung", 1), DUE, users.toArray(String[]::new)), at(MONDAY, "09:00"));
        server.afterAccept = () -> jdbc.update("update learning_hub.email_reminder_state set paused = true");

        emails.run(at(MONDAY, "09:05"));
        emails.run(at(MONDAY, "09:06"));
        assertThat(server.accepted).hasSize(1);

        server.afterAccept = () -> {
        };
        jdbc.update("update learning_hub.email_reminder_state set paused = false");
        emails.run(at(MONDAY, "09:07"));
        assertThat(server.accepted).hasSize(3);
    }

    private List<String> learners(int count) {
        List<String> users = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            users.add(learner("Học viên " + i));
        }
        return users;
    }
}
