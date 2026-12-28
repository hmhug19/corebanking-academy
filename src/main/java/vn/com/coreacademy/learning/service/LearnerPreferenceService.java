package vn.com.coreacademy.learning.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.dto.LearningPointsViews.LearnerPreferences;
import vn.com.coreacademy.learning.dto.LearningRequests.LearnerPreferencesRequest;
import vn.com.coreacademy.learning.email.EmailReminderSettings;
import vn.com.coreacademy.learning.repository.LearnerPreferenceRepository;

/** Tùy chọn học tập của chính người gọi; không có cách nào đọc hay sửa tùy chọn của người khác. */
@Service
@Transactional
@RequiredArgsConstructor
public class LearnerPreferenceService {
    private final LearningAccessPolicy access;
    private final LearnerPreferenceRepository repository;
    private final EmailReminderSettings email;

    @Transactional(readOnly = true)
    public LearnerPreferences mine() {
        var actor = access.actor();
        access.requireLearner(actor);
        return current(actor.person().id());
    }

    /** Đổi những tùy chọn có trong request, giữ nguyên phần còn lại; trả các giá trị đang áp dụng. */
    public LearnerPreferences update(LearnerPreferencesRequest request) {
        var actor = access.actor();
        access.requireLearner(actor);
        if (request.showOnLeaderboard() == null && request.emailReminders() == null) {
            throw BusinessException.validation("showOnLeaderboard", "REQUIRED", "Chọn ít nhất một tùy chọn để thay đổi.");
        }
        if (request.emailReminders() != null && !email.active()) {
            throw BusinessException.validation("emailReminders", "NOT_AVAILABLE", "Hệ thống chưa bật email nhắc học.");
        }

        String userId = actor.person().id();
        if (request.showOnLeaderboard() != null) {
            repository.setHidden(userId, !request.showOnLeaderboard());
        }
        if (request.emailReminders() != null) {
            repository.setReminderEmailOff(userId, !request.emailReminders());
        }
        return current(userId);
    }

    /** Khi tắt email thì không đọc cột của nó: backend phải chạy được cả lúc script nâng cấp chưa chạy. */
    private LearnerPreferences current(String userId) {
        return new LearnerPreferences(!repository.isHidden(userId),
            email.active() ? !repository.isReminderEmailOff(userId) : null);
    }
}
