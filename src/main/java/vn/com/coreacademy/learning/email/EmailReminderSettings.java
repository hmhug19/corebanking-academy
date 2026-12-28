package vn.com.coreacademy.learning.email;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import vn.com.coreacademy.learning.email.EmailReminderProperties.Smtp;

/** Cấu hình email nhắc học đã kiểm tra: có đủ để gửi không, và ai được phép nhận. */
@Component
public class EmailReminderSettings {
    static final String STARTTLS = "starttls";
    static final String SSL = "ssl";
    static final String NONE = "none";

    private static final Set<String> SECURITY = Set.of(STARTTLS, SSL, NONE);

    /** Một địa chỉ ASCII duy nhất; ký tự có nghĩa riêng trong header bị loại để địa chỉ lạ không thêm được người nhận. */
    private static final Pattern ADDRESS =
        Pattern.compile("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@(?:[A-Za-z0-9-]+\\.)+[A-Za-z0-9-]{2,}");

    private final boolean enabled;
    private final List<String> problems;
    private final Smtp smtp;
    private final String webBaseUrl;
    private final int dailyLimit;
    private final Set<String> allowedAddresses;
    private final Set<String> allowedDomains;
    private final String redirectTo;

    public EmailReminderSettings(EmailReminderProperties properties) {
        enabled = properties.enabled();
        smtp = properties.smtp();
        webBaseUrl = StringUtils.trimTrailingCharacter(trim(properties.webBaseUrl()), '/');
        dailyLimit = properties.dailyLimit();
        allowedAddresses = normalised(properties.allowedAddresses());
        allowedDomains = normalised(properties.allowedDomains());
        redirectTo = StringUtils.hasText(properties.redirectTo()) ? properties.redirectTo().strip() : null;
        problems = enabled ? check() : List.of();
    }

    /** Bật và đủ cấu hình; false thì mọi phần của tính năng coi như không có. */
    public boolean active() {
        return enabled && problems.isEmpty();
    }

    public boolean enabled() {
        return enabled;
    }

    /** Tên các biến môi trường thiếu hoặc sai khi bật; không kèm giá trị. */
    public List<String> problems() {
        return problems;
    }

    public String webBaseUrl() {
        return webBaseUrl;
    }

    /** Số thư tối đa trong 24 giờ trượt, chung cho mọi instance. */
    int dailyLimit() {
        return dailyLimit;
    }

    Smtp smtp() {
        return smtp;
    }

    String security() {
        return StringUtils.hasText(smtp.security()) ? normalise(smtp.security()) : STARTTLS;
    }

    /** Hộp thư test nhận thay mọi người học; null khi gửi thật. */
    public String redirectTo() {
        return redirectTo;
    }

    public boolean isValidAddress(String email) {
        return email != null && ADDRESS.matcher(email.strip()).matches();
    }

    /**
     * Địa chỉ có trong một trong hai danh sách; hai danh sách trống thì không ai được nhận. Tên miền khớp chính xác. Khi
     * có hộp thư test thì không xét danh sách, vì không thư nào tới địa chỉ này.
     */
    public boolean isAllowed(String email) {
        if (redirectTo != null) {
            return true;
        }
        String address = normalise(email);
        return allowedAddresses.contains(address)
            || allowedDomains.contains(address.substring(address.lastIndexOf('@') + 1));
    }

    private List<String> check() {
        List<String> found = new ArrayList<>();
        if (!StringUtils.hasText(smtp.host())) {
            found.add("MAIL_HOST");
        }
        if (!SECURITY.contains(security())) {
            found.add("MAIL_SECURITY");
        }
        if (StringUtils.hasText(smtp.username()) && !StringUtils.hasText(smtp.password())) {
            found.add("MAIL_PASSWORD");
        }
        if (!isValidAddress(smtp.from())) {
            found.add("MAIL_FROM");
        }
        if (!isWebUrl(webBaseUrl)) {
            found.add("APP_WEB_BASE_URL");
        }
        if (redirectTo != null && !isValidAddress(redirectTo)) {
            found.add("EMAIL_REDIRECT_TO");
        }
        return List.copyOf(found);
    }

    private static boolean isWebUrl(String value) {
        try {
            URI uri = URI.create(value);
            return Set.of("http", "https").contains(String.valueOf(uri.getScheme())) && uri.getHost() != null;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static Set<String> normalised(Collection<String> values) {
        return values == null ? Set.of() : values.stream().filter(StringUtils::hasText)
            .map(EmailReminderSettings::normalise).collect(Collectors.toUnmodifiableSet());
    }

    private static String normalise(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    private static String trim(String value) {
        return value == null ? "" : value.strip();
    }
}
