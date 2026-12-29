package vn.com.coreacademy.coauthoring.config;

import java.time.Duration;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param ticketTtl      thời hạn của vé mở kênh
 * @param checkInterval  chu kỳ kiểm tra lại quyền, phiên và nhịp của mọi kết nối
 * @param silenceTimeout trang không trả lời lâu hơn mức này bị coi là đã đóng
 * @param markTtl        dấu "Đang sửa" không được gia hạn lâu hơn mức này thì hết
 * @param liveText       cho nhiều người gõ chung văn bản của một bài; tắt thì mọi thứ lưu theo version
 */
@Validated
@ConfigurationProperties("app.coauthoring")
public record EditingProperties(@NotNull Duration ticketTtl, @NotNull Duration checkInterval,
                                @NotNull Duration silenceTimeout, @NotNull Duration markTtl,
                                boolean liveText) {
    private static final Duration LONGEST = Duration.ofMinutes(1);

    @AssertTrue(message = "Coauthoring durations must be positive; check + silence must fit in one minute")
    public boolean isTimingValid() {
        return ticketTtl != null && checkInterval != null && silenceTimeout != null
            && markTtl != null && !markTtl.isNegative() && !markTtl.isZero()
            && !ticketTtl.isNegative() && !ticketTtl.isZero()
            && !checkInterval.isNegative() && !checkInterval.isZero()
            && checkInterval.compareTo(silenceTimeout) < 0
            && checkInterval.plus(silenceTimeout).compareTo(LONGEST) <= 0;
    }
}
