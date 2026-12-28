package vn.com.coreacademy.learning.email;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.annotation.PreDestroy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Lịch chạy của email nhắc học và mốc bật; mọi quy tắc nằm ở EmailReminderService. */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailReminderTask {
    private final EmailReminderSettings settings;
    private final EmailDeliveryRepository deliveries;
    private final EmailReminderService emails;
    private final AtomicBoolean running = new AtomicBoolean();
    /** Luồng riêng: máy chủ mail chậm không chiếm luồng lập lịch chung với các tác vụ nền khác. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "email-reminder-worker");
        thread.setDaemon(true);
        return thread;
    });

    /** Ghi mốc bật, hoặc xóa mốc khi tính năng tắt để lần bật sau không gửi bù nhắc của lúc tắt. */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (settings.enabled() && !settings.active()) {
            log.error("Reminder emails stay off: missing or invalid {}", String.join(", ", settings.problems()));
        }
        try {
            if (settings.active()) {
                deliveries.markEnabled(Instant.now());
                log.info("Reminder emails are on{}", settings.redirectTo() == null ? ""
                    : ", in trial mode: every email goes to EMAIL_REDIRECT_TO and none to a learner");
            } else {
                deliveries.markDisabled();
            }
        } catch (DataAccessException exception) {
            // Tính năng tắt thì backend phải chạy được cả khi script nâng cấp của email chưa chạy.
            if (settings.active()) {
                log.error("Reminder emails cannot run: the email tables are not readable, run the upgrade script");
            } else {
                log.debug("Reminder email state not cleared", exception);
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.email-reminder.poll-interval}",
        initialDelayString = "${app.email-reminder.poll-interval}")
    public void run() {
        if (!settings.active() || !running.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                emails.run(Instant.now());
            } catch (RuntimeException exception) {
                log.error("Reminder email run failed type={}", exception.getClass().getName());
                log.debug("Reminder email run failure detail", exception);
            } finally {
                running.set(false);
            }
        });
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }
}
