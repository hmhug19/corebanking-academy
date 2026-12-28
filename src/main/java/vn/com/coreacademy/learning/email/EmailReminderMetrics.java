package vn.com.coreacademy.learning.email;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Số thư đã kết thúc theo loại, trạng thái và mã lý do. Tag chỉ nhận mã cố định, không có người nhận hay địa chỉ. */
@Component
@RequiredArgsConstructor
class EmailReminderMetrics {
    private final MeterRegistry registry;

    void finished(String kind, String status, String reason) {
        Counter.builder("learning.reminder.email").description("Reminder emails that reached a final status")
            .tag("kind", kind).tag("status", status).tag("reason", reason == null ? "none" : reason)
            .register(registry).increment();
    }
}
