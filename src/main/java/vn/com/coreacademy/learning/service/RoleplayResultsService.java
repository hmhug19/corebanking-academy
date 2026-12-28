package vn.com.coreacademy.learning.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.learning.dto.RoleplayResults;
import vn.com.coreacademy.learning.repository.RoleplayAnswerRepository;

/** Kết quả Nhập vai, chỉ cho người có quyền sửa khóa. */
@Service
@RequiredArgsConstructor
public class RoleplayResultsService {
    private final LearningAssessmentAccess access;
    private final RoleplayAnswerRepository answers;

    @Transactional(readOnly = true)
    public RoleplayResults results(Long courseId, String key) {
        access.requireManagedCourse(courseId);
        return new RoleplayResults(answers.results(courseId, key));
    }
}
