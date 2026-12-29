package vn.com.coreacademy.coauthoring.metrics;

import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicLong;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Số liệu của đồng biên soạn. Tag chỉ nhận giá trị trong tập nhỏ cố định; không bao giờ có mã người, mã khóa hay chữ
 * của bài, nên đọc và giữ lâu được. Cách đọc: docs/operations/COAUTHORING_METRICS.md.
 */
@Component
public class EditingMetrics {
    private final MeterRegistry registry;
    private final AtomicLong pages = new AtomicLong();
    private final AtomicLong people = new AtomicLong();
    private final AtomicLong drafts = new AtomicLong();
    private final AtomicLong oldestUnsaved = new AtomicLong();

    public EditingMetrics(MeterRegistry registry) {
        this.registry = registry;
        gauge("coauthoring.pages", "Trang đang nối vào instance này", pages);
        gauge("coauthoring.people", "Người đang nối vào instance này", people);
        gauge("coauthoring.drafts", "Bản nháp có người nối vào instance này", drafts);
        Gauge.builder("coauthoring.text.oldest_unsaved", oldestUnsaved, AtomicLong::doubleValue)
            .description("Văn bản chờ lưu HTML lâu nhất, tính từ lần gõ cuối").baseUnit("seconds")
            .register(registry);
    }

    private void gauge(String name, String description, AtomicLong value) {
        Gauge.builder(name, value, AtomicLong::doubleValue).description(description).register(registry);
    }

    /** Ai đang nối, mỗi trang một phần tử trong users và revisions. */
    public void connected(Collection<String> users, Collection<Long> revisions) {
        pages.set(users.size());
        people.set(users.stream().distinct().count());
        drafts.set(revisions.stream().distinct().count());
    }

    public void oldestUnsaved(Duration age) {
        oldestUnsaved.set(age.toSeconds());
    }

    public void changeStored() {
        Counter.builder("coauthoring.text.changes").description("Thay đổi của văn bản gõ chung đã ghi")
            .register(registry).increment();
    }

    /** reason là lý do từ chối một thay đổi, hoặc long, images khi HTML không lưu được. */
    public void refused(String reason) {
        Counter.builder("coauthoring.text.refused").description("Lần lưu văn bản gõ chung bị từ chối")
            .tag("reason", reason).register(registry).increment();
    }

    public void publishBehind() {
        Counter.builder("coauthoring.publish.text_behind")
            .description("Lần xuất bản bị dừng vì còn văn bản chưa lưu xong").register(registry).increment();
    }
}
