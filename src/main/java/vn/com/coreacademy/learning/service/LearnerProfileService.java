package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.identity.service.LearningIdentityService.Account;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.learning.dto.LearnerProfile;
import vn.com.coreacademy.learning.dto.LearningAnalytics;
import vn.com.coreacademy.learning.dto.LearningReportFilter;
import vn.com.coreacademy.learning.repository.custom.LearningAnalyticsRepository;
import vn.com.coreacademy.learning.repository.custom.LearningAnalyticsRepository.Criteria;

/**
 * Hồ sơ học tập của một người, chỉ đọc. Quyền xét một lần theo nơi làm việc hiện tại
 * ({@link LearningAssessmentAccess#requireOverseenPerson}); sau đó số liệu lấy từ nguồn của báo cáo đào tạo mà không
 * lọc theo đơn vị lúc ghi danh, nên người mới chuyển nhóm vẫn có đủ lịch sử.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LearnerProfileService {
    private final LearningAssessmentAccess access;
    private final LearningAnalyticsRepository analytics;

    public LearnerProfile.Overview overview(String userId) {
        Account account = access.requireOverseenPerson(userId);
        Person person = account.person();
        LearningAnalytics.Counts counts = analytics.counts(allCoursesOf(person, LearningReportFilter.empty()));

        return new LearnerProfile.Overview(Instant.now(), person.id(), person.name(),
            person.orgId() == null ? null : access.orgNames(List.of(person.orgId())).get(person.orgId()),
            person.teamId() == null ? null : access.teamNames(List.of(person.teamId())).get(person.teamId()),
            account.status(), new LearnerProfile.Counts(counts.enrollments(), counts.completed(), counts.inProgress(),
                counts.notStarted(), counts.overdue()));
    }

    /** learnerId bỏ điều kiện đơn vị/nhóm lúc ghi danh, nên chỉ dùng cho người đã qua kiểm quyền. */
    private static Criteria allCoursesOf(Person person, LearningReportFilter filter) {
        return new Criteria(filter, null, Set.of(), person.id(), null, Set.of(), null);
    }
}
