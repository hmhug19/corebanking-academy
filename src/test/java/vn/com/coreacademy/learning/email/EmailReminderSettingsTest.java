package vn.com.coreacademy.learning.email;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import vn.com.coreacademy.learning.email.EmailReminderProperties.Smtp;

import static org.assertj.core.api.Assertions.assertThat;

/** Cấu hình thiếu thì tính năng coi như tắt và nói rõ biến nào; danh sách được phép nhận không bao giờ tự mở rộng. */
class EmailReminderSettingsTest {
    private static final Smtp SMTP = new Smtp("smtp.chan.test", 587, "starttls", "robot", "secret",
        "academy@chan.test", null);

    @Test
    void completeSettingsTurnTheFeatureOn() {
        assertThat(settings(true, "https://academy.test/", SMTP).active()).isTrue();
        assertThat(settings(true, "https://academy.test/", SMTP).webBaseUrl()).isEqualTo("https://academy.test");
        assertThat(settings(false, "https://academy.test", SMTP).active()).isFalse();
    }

    @Test
    void missingSettingsKeepItOffAndAreNamed() {
        EmailReminderSettings nothing = settings(true, "", new Smtp("", null, "tls", "robot", "", "", null));

        assertThat(nothing.active()).isFalse();
        assertThat(nothing.problems())
            .containsExactly("MAIL_HOST", "MAIL_SECURITY", "MAIL_PASSWORD", "MAIL_FROM", "APP_WEB_BASE_URL");
    }

    @Test
    void aRelayWithoutLoginNeedsNoPassword() {
        assertThat(settings(true, "https://academy.test", new Smtp("relay", 25, null, "", "", "academy@chan.test", ""))
            .active()).isTrue();
    }

    @Test
    void nobodyIsAllowedWhileBothListsAreEmpty() {
        assertThat(settings(true, "https://academy.test", SMTP).isAllowed("an@chan.test")).isFalse();
    }

    @Test
    void aDomainDoesNotCoverItsSubdomainsOrLookalikes() {
        EmailReminderSettings settings = new EmailReminderSettings(new EmailReminderProperties(true,
            Duration.ofMinutes(1), "https://academy.test", List.of(" An.Le@Outside.test "),
            List.of("Chan.test"), null, 400,
            SMTP));

        assertThat(settings.isAllowed("binh@CHAN.test")).isTrue();
        assertThat(settings.isAllowed("an.le@outside.test")).isTrue();
        assertThat(settings.isAllowed("khac@outside.test")).isFalse();
        assertThat(settings.isAllowed("binh@mail.chan.test")).isFalse();
        assertThat(settings.isAllowed("binh@evilchan.test")).isFalse();
    }

    @Test
    void anAddressIsExactlyOneMailbox() {
        EmailReminderSettings settings = settings(true, "https://academy.test", SMTP);

        assertThat(settings.isValidAddress("an.le+hoc@chan.test")).isTrue();
        assertThat(List.of("an@chan.test,binh@chan.test", "an@chan.test\r\nBcc: x@y.test", "An <an@chan.test>", "an@",
            "an@localhost", "")).noneMatch(settings::isValidAddress);
        assertThat(settings.isValidAddress(null)).isFalse();
    }

    @Test
    void aBrokenTestMailboxTurnsTheFeatureOffInsteadOfReachingLearners() {
        assertThat(redirecting("hop.thu").problems()).containsExactly("EMAIL_REDIRECT_TO");
        assertThat(redirecting("hop.thu@chan.test").active()).isTrue();
        assertThat(redirecting("hop.thu@chan.test").redirectTo()).isEqualTo("hop.thu@chan.test");
        assertThat(redirecting(" ").redirectTo()).isNull();
    }

    private static EmailReminderSettings settings(boolean enabled, String webBaseUrl, Smtp smtp) {
        return new EmailReminderSettings(new EmailReminderProperties(enabled, Duration.ofMinutes(1), webBaseUrl,
            List.of(), List.of(), null, 400, smtp));
    }

    private static EmailReminderSettings redirecting(String mailbox) {
        return new EmailReminderSettings(new EmailReminderProperties(true, Duration.ofMinutes(1),
            "https://academy.test", List.of(), List.of(), mailbox, 400, SMTP));
    }
}
