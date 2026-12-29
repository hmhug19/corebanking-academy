package vn.com.coreacademy.coauthoring.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.coauthoring.config.EditingProperties;
import vn.com.coreacademy.coauthoring.dto.BlockMark;
import vn.com.coreacademy.coauthoring.repository.EditingRepository;
import vn.com.coreacademy.coauthoring.repository.EditingRepository.Mark;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.learning.dto.DraftSignal;
import vn.com.coreacademy.learning.dto.DraftSignal.Kind;
import vn.com.coreacademy.learning.service.LearningDraftAccess;
import vn.com.coreacademy.security.SecurityContextUtils;

/**
 * Dấu "Đang sửa" của khối Mô phỏng luồng. Dấu chỉ giúp hai người khỏi dựng hai luồng khác nhau; lưu bài không hỏi tới
 * dấu vì version của bài mới bảo vệ dữ liệu. Không bao giờ giữ khóa ghi chung: tiến độ của học viên chờ khóa đó.
 */
@Service
@RequiredArgsConstructor
public class BlockMarks {
    private final EditingRepository repository;
    private final EditingProperties properties;
    private final LearningDraftAccess drafts;
    private final LearningIdentityService identity;

    /** Nhận, gia hạn hoặc tiếp quản. Người khác đang giữ thì trả tên họ, không báo lỗi: trang chuyển sang chỉ xem. */
    @Transactional
    public BlockMark.Answer take(Long courseId, Long revisionId, Long blockId, boolean takeOver) {
        String userId = SecurityContextUtils.getUserId();
        drafts.requireWritable(userId, courseId, revisionId);
        Long lessonId = drafts.requireFlowLesson(revisionId, blockId);
        boolean manages = drafts.manages(userId, courseId);
        if (takeOver && !manages) {
            throw new AccessDeniedException("Only a course manager may take over");
        }

        String before = repository.mark(blockId).map(Mark::userId).orElse(null);
        Mark mine = new Mark(blockId, lessonId, revisionId, userId, null);
        repository.takeMark(mine, properties.markTtl(), takeOver);
        Mark mark = repository.mark(blockId).orElseGet(() -> {
            // Người giữ vừa trả dấu ngay sau khi lệnh trên thấy họ còn giữ.
            repository.takeMark(mine, properties.markTtl(), takeOver);
            return repository.mark(blockId).orElseThrow();
        });
        if (!mark.userId().equals(before)) {
            repository.signal(new DraftSignal(Kind.MARKS, revisionId, 0));
        }
        boolean held = mark.userId().equals(userId);
        String name = identity.fullNames(List.of(mark.userId())).getOrDefault(mark.userId(), "");
        return new BlockMark.Answer(held, name, mark.expiresAt(), !held && manages);
    }

    /** Trả dấu của chính mình; dấu của người khác không bị đụng tới. */
    @Transactional
    public void giveUp(Long courseId, Long revisionId, Long blockId) {
        String userId = SecurityContextUtils.getUserId();
        drafts.requireWritable(userId, courseId, revisionId);
        if (repository.removeMark(revisionId, blockId, userId)) {
            repository.signal(new DraftSignal(Kind.MARKS, revisionId, 0));
        }
    }
}
