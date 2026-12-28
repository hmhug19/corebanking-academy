package vn.com.coreacademy.learning.email;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Properties;
import java.util.UUID;

import jakarta.mail.Message.RecipientType;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import vn.com.coreacademy.learning.email.EmailReminderProperties.Smtp;

/**
 * Gửi thư qua SMTP chuẩn; đổi máy chủ mail chỉ là đổi cấu hình. Dùng thẳng Jakarta Mail thay cho JavaMailSender vì phải
 * biết thư hỏng trước hay sau khi bắt đầu truyền nội dung mới quyết định được có gửi lại hay không.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReminderMailer {
    private static final String CONNECT_TIMEOUT_MS = "10000";
    private static final String READ_TIMEOUT_MS = "30000";
    private static final int DEFAULT_PORT = 587;
    private static final String DEFAULT_FROM_NAME = "CHAN Academy";
    private static final int FIRST_ERROR_CODE = 400;
    private static final int FIRST_FINAL_CODE = 500;
    /** Mã mở rộng của Gmail khi tài khoản gửi hết hạn mức ngày: lỗi của tài khoản, không phải của người nhận. */
    private static final String QUOTA_EXCEEDED = "5.4.5";

    private final EmailReminderSettings settings;

    /** Kết quả một lần gửi. */
    public enum Outcome {
        SENT,
        /** Máy chủ hẹn thử lại riêng thư này. */
        RETRY,
        /** Máy chủ từ chối hẳn thư này. */
        REJECTED,
        /** Mất liên lạc sau khi bắt đầu truyền nội dung: thư có thể đã được nhận. */
        UNCERTAIN,
        /** Lỗi của kết nối, đăng nhập hoặc tài khoản gửi: thư nào cũng sẽ hỏng, thư này chắc chắn chưa gửi. */
        UNAVAILABLE
    }

    /** smtpCode là mã trả lời của máy chủ, null khi không có. */
    public record Result(Outcome outcome, Integer smtpCode) {
    }

    /** Mở phiên gửi cho một lượt; chỉ kết nối khi có thư đầu tiên. */
    public Connection open() {
        return new Connection();
    }

    /** Dùng lại một kết nối cho các thư liền nhau, vì nhà cung cấp mail giới hạn số lần đăng nhập. */
    public final class Connection implements AutoCloseable {
        private final Smtp smtp = settings.smtp();
        private final Session session = Session.getInstance(properties(smtp));
        private Transport transport;

        private Connection() {
        }

        public Result send(String to, ReminderEmail email, Instant now) {
            ReminderMessage message = null;
            try {
                message = message(session, smtp, to, email, now);
                connect();
                transport.sendMessage(message, message.getAllRecipients());
                return new Result(Outcome.SENT, null);
            } catch (MessagingException exception) {
                // Sau lỗi, trạng thái phiên SMTP không còn chắc chắn; thư sau mở kết nối mới.
                close();
                return outcome(exception, message != null && message.contentStarted);
            }
        }

        private void connect() throws MessagingException {
            if (transport != null && transport.isConnected()) {
                return;
            }
            close();
            transport = session.getTransport("smtp");
            boolean login = StringUtils.hasText(smtp.username());
            transport.connect(smtp.host().strip(), smtp.port() == null ? DEFAULT_PORT : smtp.port(),
                login ? smtp.username() : null, login ? smtp.password() : null);
        }

        @Override
        public void close() {
            if (transport == null) {
                return;
            }
            try {
                transport.close();
            } catch (MessagingException exception) {
                log.debug("Mail connection did not close cleanly");
            }
            transport = null;
        }
    }

    private static Result outcome(MessagingException exception, boolean contentStarted) {
        for (Exception cause = exception; cause != null;
             cause = cause instanceof MessagingException messaging ? messaging.getNextException() : null) {
            if (cause instanceof SMTPSenderFailedException sender) {
                return new Result(Outcome.UNAVAILABLE, sender.getReturnCode());
            }
            if (cause instanceof SMTPAddressFailedException address) {
                return refusal(address.getReturnCode(), address.getMessage());
            }
            if (cause instanceof SMTPSendFailedException send && send.getReturnCode() >= FIRST_ERROR_CODE
                && !(send.getNextException() instanceof SMTPAddressFailedException)
                && !(send.getNextException() instanceof SMTPSenderFailedException)) {
                return refusal(send.getReturnCode(), send.getMessage());
            }
        }
        return new Result(contentStarted ? Outcome.UNCERTAIN : Outcome.UNAVAILABLE, null);
    }

    private static Result refusal(int code, String answer) {
        if (answer != null && answer.contains(QUOTA_EXCEEDED)) {
            return new Result(Outcome.UNAVAILABLE, code);
        }
        return new Result(code < FIRST_FINAL_CODE ? Outcome.RETRY : Outcome.REJECTED, code);
    }

    private Properties properties(Smtp smtp) {
        Properties properties = new Properties();
        properties.put("mail.smtp.auth", String.valueOf(StringUtils.hasText(smtp.username())));
        properties.put("mail.smtp.connectiontimeout", CONNECT_TIMEOUT_MS);
        properties.put("mail.smtp.timeout", READ_TIMEOUT_MS);
        properties.put("mail.smtp.writetimeout", READ_TIMEOUT_MS);
        properties.put("mail.smtp.ssl.checkserveridentity", "true");
        if (EmailReminderSettings.STARTTLS.equals(settings.security())) {
            properties.put("mail.smtp.starttls.enable", "true");
            properties.put("mail.smtp.starttls.required", "true");
        } else if (EmailReminderSettings.SSL.equals(settings.security())) {
            properties.put("mail.smtp.ssl.enable", "true");
        }
        return properties;
    }

    private static ReminderMessage message(Session session, Smtp smtp, String to, ReminderEmail email, Instant now)
        throws MessagingException {
        String from = smtp.from().strip();
        ReminderMessage message = new ReminderMessage(session, from.substring(from.lastIndexOf('@') + 1));
        message.setFrom(sender(from, StringUtils.hasText(smtp.fromName()) ? smtp.fromName().strip()
            : DEFAULT_FROM_NAME));
        message.setRecipient(RecipientType.TO, new InternetAddress(to, true));
        message.setSubject(email.subject(), StandardCharsets.UTF_8.name());
        message.setSentDate(Date.from(now));
        // Báo là thư tự động để hộp thư của người nhận không tự trả lời.
        message.setHeader("Auto-Submitted", "auto-generated");
        message.setHeader("X-Auto-Response-Suppress", "All");

        MimeBodyPart text = new MimeBodyPart();
        text.setText(email.text(), StandardCharsets.UTF_8.name(), "plain");
        MimeBodyPart html = new MimeBodyPart();
        html.setText(email.html(), StandardCharsets.UTF_8.name(), "html");
        message.setContent(new MimeMultipart("alternative", text, html));
        return message;
    }

    private static InternetAddress sender(String address, String name) throws MessagingException {
        InternetAddress sender = new InternetAddress(address, true);
        try {
            sender.setPersonal(name, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException exception) {
            throw new IllegalStateException(exception);
        }
        return sender;
    }

    /** Message-ID mặc định chứa tên máy chủ và tài khoản hệ điều hành; thay bằng mã ngẫu nhiên. */
    private static final class ReminderMessage extends MimeMessage {
        private final String domain;
        /** Chỉ thành true khi nội dung bắt đầu được ghi ra máy chủ: từ đó mất kết nối là không rõ kết quả. */
        private boolean contentStarted;

        private ReminderMessage(Session session, String domain) {
            super(session);
            this.domain = domain;
        }

        @Override
        public void writeTo(OutputStream out, String[] ignoreList) throws IOException, MessagingException {
            contentStarted = true;
            super.writeTo(out, ignoreList);
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            setHeader("Message-ID", "<" + UUID.randomUUID() + "@" + domain + ">");
        }
    }
}
