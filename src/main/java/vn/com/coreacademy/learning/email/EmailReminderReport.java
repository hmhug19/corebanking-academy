package vn.com.coreacademy.learning.email;

import java.util.Collection;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vn.com.coreacademy.learning.dto.LearningDetails.EmailSummary;
import vn.com.coreacademy.learning.dto.LearningDetails.RemindResult;
import vn.com.coreacademy.learning.email.EmailDeliveryRepository.Addressee;
import vn.com.coreacademy.learning.email.EmailDeliveryRepository.Reach;

/**
 * Số liệu email cho quản lý: chỉ có con số, không có địa chỉ. Không báo số người đã tắt email vì với đợt ít người con số
 * đó lộ lựa chọn cá nhân.
 */
@Service
@RequiredArgsConstructor
public class EmailReminderReport {
    private final EmailReminderSettings settings;
    private final EmailDeliveryRepository deliveries;

    /**
     * Kết quả "Nhắc học" cho những người vừa được nhắc. Chỉ đọc bảng users, không đọc bảng của email: lỗi ở phần email
     * không được làm hỏng việc nhắc trong app.
     */
    public RemindResult reminded(Collection<String> userIds) {
        if (!settings.active()) {
            return new RemindResult(userIds.size(), null, null);
        }
        List<Addressee> people = deliveries.addressees(userIds);
        int expected = 0;
        int withoutEmail = 0;
        for (Addressee person : people) {
            if (!settings.isValidAddress(person.email())) {
                withoutEmail++;
            } else if (person.active() && settings.redirectTo() == null && settings.isAllowed(person.email())) {
                expected++;
            }
        }
        return new RemindResult(userIds.size(), expected, withoutEmail);
    }

    /** Số liệu của một lượt giao, mỗi người nhận còn hiệu lực đếm một lần; null khi tính năng tắt. */
    public EmailSummary summary(long assignmentId) {
        if (!settings.active()) {
            return null;
        }
        int emailed = 0;
        int withoutEmail = 0;
        int notAllowed = 0;
        int failed = 0;
        for (Reach person : deliveries.reach(assignmentId)) {
            if (person.emailed()) {
                emailed++;
            } else if (!settings.isValidAddress(person.email())) {
                withoutEmail++;
            } else if (!settings.isAllowed(person.email())) {
                notAllowed++;
            } else if (person.failed()) {
                failed++;
            }
        }
        return new EmailSummary(emailed, withoutEmail, notAllowed, failed);
    }
}
