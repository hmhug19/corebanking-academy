package vn.com.coreacademy.learning.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseRevision;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningRepository;

/** Quyền viết một bản nháp cho kênh sống lâu: người gọi được nêu tên vì kênh không có phiên HTTP hiện tại. */
@Service
@RequiredArgsConstructor
public class LearningDraftAccess {
    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;
    private final LearningContentService content;
    private final LearningRepository repository;

    /** Version của bản nháp mà người này được viết; từ chối khi không có quyền hoặc bản không còn là nháp. */
    @Transactional(readOnly = true)
    public long requireWritable(String userId, Long courseId, Long revisionId) {
        Course course = repository.require(Course.class, courseId);
        access.requireWrite(identity.actor(userId), course);
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        content.requireDraft(course, revision);
        return revision.getRowVersion();
    }

    /** Bài chứa khối Mô phỏng luồng này của bản nháp; khối của bản khác hoặc loại khác là không tìm thấy. */
    @Transactional(readOnly = true)
    public Long requireFlowLesson(Long revisionId, Long blockId) {
        return repository.flowLesson(revisionId, blockId)
            .orElseThrow(() -> new BusinessException(LearningResponseCode.NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public boolean manages(String userId, Long courseId) {
        return access.canManage(identity.actor(userId), repository.require(Course.class, courseId));
    }
}
