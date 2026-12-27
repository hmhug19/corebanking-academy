package vn.com.coreacademy.learning.service;

import java.time.Instant;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import vn.com.coreacademy.learning.config.LearningPathTaskProperties;

/** Lịch chạy của việc tự giao lộ trình; mọi quy tắc nằm ở LearningPathMemberService để gọi được không cần chờ lịch. */
@Component
@RequiredArgsConstructor
public class LearningPathTask {
    private final LearningPathTaskProperties properties;
    private final LearningPathMemberService members;

    @Scheduled(fixedDelayString = "${app.learning.path-task.poll-interval}",
        initialDelayString = "${app.learning.path-task.poll-interval}")
    public void run() {
        if (properties.enabled()) {
            members.reconcileAll(Instant.now());
        }
    }
}
