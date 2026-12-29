package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.common.dto.PageResponse;
import vn.com.coreacademy.common.web.PageQuery;
import vn.com.coreacademy.identity.service.LearningIdentityService.Account;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStageState;
import vn.com.coreacademy.learning.dto.LearnerProfile;
import vn.com.coreacademy.learning.dto.LearningAnalytics;
import vn.com.coreacademy.learning.dto.LearningAnalytics.Enrollment;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathDetail;
import vn.com.coreacademy.learning.dto.LearningPathViews.PathStage;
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
    private final LearningPathService paths;

    public LearnerProfile.Overview overview(String userId) {
        Account account = access.requireOverseenPerson(userId);
        Person person = account.person();
        LearningAnalytics.Counts counts = analytics.counts(allCoursesOf(person, LearningReportFilter.empty()));

        return new LearnerProfile.Overview(Instant.now(), person.id(), person.name(),
            person.orgId() == null ? null : access.orgNames(List.of(person.orgId())).get(person.orgId()),
            person.teamId() == null ? null : access.teamNames(List.of(person.teamId())).get(person.teamId()),
            account.status(), new LearnerProfile.Counts(counts.enrollments(), counts.completed(), counts.inProgress(),
                counts.notStarted(), counts.overdue()),
            paths.followedBy(person).stream().map(LearnerProfileService::path).toList());
    }

    private static LearnerProfile.Path path(PathDetail path) {
        PathStage current = LearningPathService.openStage(path.stages());
        int stagesDone = (int) path.stages().stream()
            .filter(stage -> PathStageState.COMPLETED.equals(stage.state())).count();
        return new LearnerProfile.Path(path.pathId(), path.name(), path.state(), stagesDone, path.stages().size(),
            current == null ? null : current.name(), current == null ? null : current.dueAt(),
            current != null && current.overdue(), path.requiredDone(), path.requiredTotal());
    }

    public PageResponse<LearnerProfile.Course> courses(String userId, String status, Boolean overdue, int page,
                                                       int size, String sort) {
        Person person = access.requireOverseenPerson(userId).person();
        LearningAnalyticsService.requireSearchableStatus(status);
        Page<Enrollment> rows = analytics.enrollments(
            allCoursesOf(person, LearningReportFilter.inState(status, overdue)),
            PageQuery.of(page, size, sort, LearningAnalyticsRepository.SORTS));
        Map<Long, String> formerTeams = access.teamNames(rows.stream().map(Enrollment::teamId)
            .filter(teamId -> teamId != null && !teamId.equals(person.teamId())).distinct().toList());

        return PageResponse.from(rows.map(row -> new LearnerProfile.Course(row.courseId(), row.courseCode(),
            row.courseTitle(), row.programName(), row.status(), row.progressPercent(), row.assigned(), row.mandatory(),
            row.enrolledAt(), row.lastAccessAt(), row.completedAt(), row.dueAt(), row.overdue(),
            row.teamId() == null ? null : formerTeams.get(row.teamId()))));
    }

    /** learnerId bỏ điều kiện đơn vị/nhóm lúc ghi danh, nên chỉ dùng cho người đã qua kiểm quyền. */
    private static Criteria allCoursesOf(Person person, LearningReportFilter filter) {
        return new Criteria(filter, null, Set.of(), person.id(), null, Set.of(), null);
    }
}
