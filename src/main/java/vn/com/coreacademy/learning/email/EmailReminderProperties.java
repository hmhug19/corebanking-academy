package vn.com.coreacademy.learning.email;

import java.time.Duration;
import java.util.List;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/**
 * Email nhắc học, bind qua app.email-reminder.*. Giá trị thiếu hoặc sai không chặn backend khởi động:
 * {@link EmailReminderSettings} kiểm tra và coi tính năng như đang tắt.
 */
@Validated
@ConfigurationProperties("app.email-reminder")
public record EmailReminderProperties(boolean enabled, @NotNull Duration pollInterval, String webBaseUrl,
                                      List<String> allowedAddresses, List<String> allowedDomains,
                                      String redirectTo,
                                      @DefaultValue("400") @Min(0) int dailyLimit, @DefaultValue Smtp smtp) {
    public record Smtp(String host, Integer port, String security, String username, String password, String from,
                       String fromName) {
        @Override
        public String toString() {
            return "Smtp[REDACTED]";
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EmailReminderProperties.class)
    static class Registration {
    }
}
