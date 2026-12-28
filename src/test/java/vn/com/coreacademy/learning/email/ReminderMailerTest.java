package vn.com.coreacademy.learning.email;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import vn.com.coreacademy.learning.email.EmailReminderProperties.Smtp;
import vn.com.coreacademy.learning.email.ReminderMailer.Connection;
import vn.com.coreacademy.learning.email.ReminderMailer.Outcome;
import vn.com.coreacademy.learning.email.ReminderMailer.Result;

import static org.assertj.core.api.Assertions.assertThat;

/** Mỗi kiểu hỏng của máy chủ mail được hiểu đúng: thử lại, bỏ, dừng cả lượt, hay không được gửi lại. */
class ReminderMailerTest {
    private static final ReminderEmail EMAIL = new ReminderEmail("Tiêu đề", "Chữ", "<p>Chữ</p>");

    @ParameterizedTest
    @CsvSource({
        "ACCEPT, SENT, ",
        "BUSY_GREETING, UNAVAILABLE, ",
        "LOGIN_REFUSED, UNAVAILABLE, ",
        "SENDER_REFUSED, UNAVAILABLE, 550",
        "RECIPIENT_BUSY, RETRY, 451",
        "RECIPIENT_REFUSED, REJECTED, 550",
        "CONTENT_REFUSED, REJECTED, 554",
        "QUOTA_EXCEEDED, UNAVAILABLE, 550",
        "DROP_BEFORE_CONTENT, UNAVAILABLE, ",
        "DROP_AFTER_CONTENT, UNCERTAIN, "})
    void everyFailureIsUnderstood(ScriptedSmtp.Mode mode, Outcome outcome, Integer code) {
        try (ScriptedSmtp server = new ScriptedSmtp(0, mode); Connection connection = mailer(server.port(), "none")
            .open()) {
            assertThat(connection.send("an@chan.test", EMAIL, Instant.now())).isEqualTo(new Result(outcome, code));
        }
    }

    @Test
    void oneConnectionCarriesARunAndIsReopenedWhenLost() {
        try (ScriptedSmtp server = new ScriptedSmtp(0, ScriptedSmtp.Mode.ACCEPT);
             Connection connection = mailer(server.port(), "none").open()) {
            connection.send("an@chan.test", EMAIL, Instant.now());
            connection.send("binh@chan.test", EMAIL, Instant.now());
            assertThat(server.connections).hasValue(1);

            server.mode = ScriptedSmtp.Mode.DROP_AFTER_CONTENT;
            connection.send("chi@chan.test", EMAIL, Instant.now());
            server.mode = ScriptedSmtp.Mode.ACCEPT;
            assertThat(connection.send("dung@chan.test", EMAIL, Instant.now()).outcome()).isEqualTo(Outcome.SENT);
            assertThat(server.accepted).containsExactly("an@chan.test", "binh@chan.test", "dung@chan.test");
        }
    }

    @Test
    void startTlsIsNeverDowngraded() {
        try (ScriptedSmtp server = new ScriptedSmtp(0, ScriptedSmtp.Mode.ACCEPT);
             Connection connection = mailer(server.port(), "starttls").open()) {
            assertThat(connection.send("an@chan.test", EMAIL, Instant.now()).outcome()).isEqualTo(Outcome.UNAVAILABLE);
            assertThat(server.accepted).isEmpty();
        }
    }

    private static ReminderMailer mailer(int port, String security) {
        return new ReminderMailer(new EmailReminderSettings(new EmailReminderProperties(true, Duration.ofMinutes(1),
            "https://academy.test", List.of(), List.of(), null, 400,
            new Smtp("127.0.0.1", port, security, "robot", "secret", "academy@chan.test", null))));
    }
}
