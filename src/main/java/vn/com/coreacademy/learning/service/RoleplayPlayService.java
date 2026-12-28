package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.dto.RoleplayModel;
import vn.com.coreacademy.learning.dto.RoleplayModel.Decision;
import vn.com.coreacademy.learning.dto.RoleplayModel.Option;
import vn.com.coreacademy.learning.dto.RoleplayPlay.AnswerInput;
import vn.com.coreacademy.learning.dto.RoleplayPlay.AnswerView;
import vn.com.coreacademy.learning.dto.RoleplayPlay.PlayDecision;
import vn.com.coreacademy.learning.dto.RoleplayPlay.PlayOption;
import vn.com.coreacademy.learning.dto.RoleplayPlay.PlayView;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.RoleplayAnswerRepository;
import vn.com.coreacademy.learning.repository.RoleplayAnswerRepository.Answer;
import vn.com.coreacademy.learning.service.LearningAssessmentAccess.StudyingLearner;

/**
 * Học viên chơi Nhập vai. Đáp án ở lại server: câu hỏi không kèm dấu hiệu nào, và mỗi câu trả lời chỉ nhận hậu quả với
 * giải thích của đúng lựa chọn đã gửi. Lựa chọn đầu tiên của mỗi quyết định được giữ nguyên trong suốt lần học.
 */
@Service
@RequiredArgsConstructor
public class RoleplayPlayService {
    private final LessonAnchors lessons;
    private final LearningAssessmentAccess access;
    private final RoleplayAnswerRepository answers;
    private final LearningProgressService progress;
    private final XpLedgerService xp;

    /** Người chơi cùng Kịch bản của khối trong phiên bản họ đang học. */
    private record Session(StudyingLearner learner, long courseId, RoleplayModel roleplay) {
    }

    @Transactional(readOnly = true)
    public PlayView play(long lessonId, long blockId) {
        RoleplayModel roleplay = session(lessonId, blockId).roleplay();
        return new PlayView(roleplay.role(), roleplay.context(),
            roleplay.decisions().stream().map(RoleplayPlayService::view).toList());
    }

    @Transactional
    public AnswerView answer(long lessonId, long blockId, AnswerInput input) {
        // Khóa trước khi đọc: hai câu cuối gửi cùng lúc phải thấy nhau, nếu không khối không bao giờ xong.
        access.lockEnrollmentMutation();
        Session session = session(lessonId, blockId);
        RoleplayModel roleplay = session.roleplay();
        Decision decision = roleplay.decisions().stream().filter(d -> d.id().equals(input.decisionId())).findFirst()
            .orElseThrow(() -> BusinessException.validation("decisionId", "INVALID_VALUE",
                "Quyết định không thuộc kịch bản này."));
        Option option = decision.options().stream().filter(o -> o.id().equals(input.optionId())).findFirst()
            .orElseThrow(() -> BusinessException.validation("optionId", "INVALID_VALUE",
                "Lựa chọn không thuộc quyết định này."));

        long enrollmentId = session.learner().enrollmentId();
        answers.record(new Answer(enrollmentId, roleplay.key(), decision.id(), session.learner().userId(),
            session.courseId(), option.id(), option.right()));
        List<String> ids = roleplay.decisions().stream().map(Decision::id).toList();
        boolean finished = answers.solved(enrollmentId, roleplay.key(), ids) == ids.size();
        if (finished) {
            progress.completeRoleplayBlock(session.learner().userId(), enrollmentId, blockId);
            xp.roleplayFinished(session.learner().userId(), session.courseId(), roleplay.key(), Instant.now());
        }

        return new AnswerView(option.right(), option.consequence(), option.why(), finished);
    }

    private Session session(long lessonId, long blockId) {
        long courseId = lessons.requireLessonAccess(lessonId).courseId();
        StudyingLearner learner = access.requireStudyingLearner(courseId);
        RoleplayModel roleplay = answers.roleplay(learner.revisionId(), lessonId, blockId)
            .orElseThrow(() -> new BusinessException(LearningResponseCode.NOT_FOUND));
        return new Session(learner, courseId, roleplay);
    }

    private static PlayDecision view(Decision decision) {
        return new PlayDecision(decision.id(), decision.step(), decision.situation(), decision.prompt(),
            decision.options().stream().map(o -> new PlayOption(o.id(), o.label(), o.target())).toList());
    }
}
