package vn.com.coreacademy.learning.config;

import java.time.Duration;

import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/** Tác vụ nền của lộ trình nhóm, bind qua app.learning.path-task.*; enabled = false tạm dừng việc tự giao. */
@Validated
@ConfigurationProperties("app.learning.path-task")
public record LearningPathTaskProperties(boolean enabled, @NotNull Duration pollInterval) {
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(LearningPathTaskProperties.class)
    static class Registration {
    }
}
