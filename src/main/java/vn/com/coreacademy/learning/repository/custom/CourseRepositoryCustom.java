package vn.com.coreacademy.learning.repository.custom;

import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import vn.com.coreacademy.learning.dto.LearningDetails.CourseCard;
import vn.com.coreacademy.learning.dto.LearningDetails.LearnerFacets;
import vn.com.coreacademy.learning.service.LearningAccessPolicy.SearchScope;

public interface CourseRepositoryCustom {
    /** failedCourseIds: khóa học viên thi cuối khóa chưa đạt, do service lấy qua cổng quiz; rỗng ở chế độ MANAGE.
     * coauthor: ở chế độ MANAGE, lời mời cùng soạn trong đơn vị của người gọi đang có tác dụng. */
    record CourseSearch(String mode, String actorId, Long actorOrgId, Set<Long> ancestorIds, SearchScope scope,
                        String q, Long fieldId, Long programId, Long moduleId, String level,
                        String requirement, String learningStatus, String publicationState, Boolean overdue,
                        Boolean assigned, Boolean failed, Long courseId, Set<Long> failedCourseIds,
                        boolean withoutModule, boolean coauthor) {
    }

    /** Đếm theo trạng thái lần học hiện hành; assigned và mandatory do service lấy từ danh sách. */
    EnrollmentCounts summary(String userId);

    record EnrollmentCounts(Long total, Long completed, Long inProgress, Long notStarted, Long overdue) {
    }

    Page<CourseCard> search(CourseSearch filter, Pageable pageable);

    LearnerFacets facets(CourseSearch filter);
}
