package vn.com.coreacademy.learning.service;

import java.util.Collection;
import java.util.Map;

/** Điểm mở rộng trong transaction Learning cho tài liệu tham khảo thuộc module khác. */
public interface LearningResourceExtension {
    void validateBeforePublish(Long courseRevisionId);

    void cloneResources(Long sourceRevisionId, Long targetRevisionId, Map<Long, Long> lessonIds);

    /** Các bài vừa bị xóa khỏi bản nháp: tài liệu gắn với chúng phải đi theo, nếu không sẽ chặn xuất bản. */
    void removeLessonResources(Long revisionId, Collection<Long> lessonIds);
}
