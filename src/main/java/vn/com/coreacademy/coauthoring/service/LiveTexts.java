package vn.com.coreacademy.coauthoring.service;

import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.coauthoring.constants.EditingLimits;
import vn.com.coreacademy.coauthoring.dto.EditingAccess;
import vn.com.coreacademy.coauthoring.dto.LiveText;
import vn.com.coreacademy.coauthoring.metrics.EditingMetrics;
import vn.com.coreacademy.coauthoring.repository.EditingRepository;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository.Block;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository.Change;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository.Text;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.dto.DraftSignal;
import vn.com.coreacademy.learning.dto.DraftSignal.Kind;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.service.LearningDraftAccess;
import vn.com.coreacademy.learning.service.LearningTextWriter;
import vn.com.coreacademy.security.SecurityContextUtils;

/**
 * Cất và chuyển thay đổi của văn bản gõ chung. Không bao giờ giữ khóa ghi chung: tiến độ của học viên chờ khóa đó, còn
 * ở đây mỗi người gõ ghi khoảng hai lần một giây.
 */
@Service
@RequiredArgsConstructor
public class LiveTexts {
    private final LiveTextRepository repository;
    private final EditingRepository channel;
    private final EditingTickets tickets;
    private final LiveTextGuard guard;
    private final LearningDraftAccess drafts;
    private final LearningTextWriter writer;
    private final EditingMetrics metrics;

    /** Số của thay đổi vừa ghi, hoặc vì sao không nhận nó. */
    public record Stored(long number, Refusal refusal) {
        private static Stored refused(Refusal refusal) {
            return new Stored(0, refusal);
        }
    }

    /** Vì sao một thay đổi không được nhận; trang giữ chữ trên màn hình và xử lý theo từng lý do. */
    public enum Refusal {
        /** Gõ chung vừa tắt cho khóa này. */
        OFF,
        /** Bản nháp đã xuất bản hoặc khối đã bị xóa. */
        GONE,
        /** Đang xuất bản: gửi lại sau ít giây. */
        STOPPED,
        /** Trình soạn của trang cũ hơn của văn bản: phải tải lại trang. */
        SCHEMA,
        /** Thay đổi hoặc cả văn bản quá lớn. */
        SIZE
    }

    // ---- API -------------------------------------------------------------------------------------

    @Transactional
    public LiveText.Opened open(Long courseId, Long revisionId, Long blockId) {
        drafts.requireWritable(SecurityContextUtils.getUserId(), courseId, revisionId);
        return opened(revisionId, requireBlock(revisionId, blockId));
    }

    /** Tạo văn bản từ nội dung đã lưu. Trang khác đã tạo trước thì trả bản đó và bản gửi lên bị bỏ. */
    @Transactional
    public LiveText.Opened create(Long courseId, Long revisionId, Long blockId, LiveText.CreateRequest request) {
        String userId = SecurityContextUtils.getUserId();
        drafts.requireWritable(userId, courseId, revisionId);
        Block block = requireBlock(revisionId, blockId);
        if (guard.enabled(revisionId) && repository.text(blockId).isEmpty()) {
            if (block.rowVersion() != request.blockVersion() || !repository.lockDraft(revisionId)) {
                throw new BusinessException(LearningResponseCode.CONFLICT);
            }
            repository.create(block, revisionId, request.schemaVersion(), request.state(), userId);
        }
        return opened(revisionId, block);
    }

    private Block requireBlock(Long revisionId, Long blockId) {
        return repository.lockBlock(revisionId, blockId)
            .orElseThrow(() -> new BusinessException(LearningResponseCode.NOT_FOUND));
    }

    private LiveText.Opened opened(Long revisionId, Block block) {
        if (!guard.enabled(revisionId)) {
            return new LiveText.Opened(false, null, null, null, null);
        }
        return repository.lockText(block.blockId())
            .map(text -> new LiveText.Opened(true, document(text), null, null, null))
            .orElseGet(() -> new LiveText.Opened(true, null, block.body(), block.bodyFormat(), block.rowVersion()));
    }

    private LiveText.Document document(Text text) {
        List<Change> changes = repository.changesAfter(text.blockId(), text.stateNumber());
        return new LiveText.Document(text.documentId(), text.schemaVersion(), text.lastNumber(), text.htmlNumber(),
            text.htmlProblem(), repository.state(text.blockId()), changes.stream().map(Change::change).toList());
    }

    /** Lưu HTML của văn bản tới một số. Số cũ hơn số đã lưu bị bỏ qua, nên trang chậm không đè lên trang nhanh. */
    @Transactional
    public LiveText.HtmlSaved saveHtml(Long courseId, Long revisionId, Long blockId, LiveText.HtmlRequest request) {
        drafts.requireWritable(SecurityContextUtils.getUserId(), courseId, revisionId);
        Block block = requireBlock(revisionId, blockId);
        Text text = repository.lockText(blockId)
            .orElseThrow(() -> new BusinessException(LearningResponseCode.CONFLICT));
        if (request.number() > text.lastNumber() || request.schemaVersion() < text.schemaVersion()) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }

        if (request.state() != null && request.number() > text.stateNumber()) {
            repository.compact(blockId, request.number(), request.state());
        }
        if (request.number() < text.htmlNumber()
            || request.number() == text.htmlNumber() && text.htmlProblem() == null) {
            return new LiveText.HtmlSaved(text.htmlNumber(), text.htmlProblem());
        }
        // Người gõ cuối mới là người sửa bài, không phải người có trang gửi HTML.
        String problem = writer.write(courseId, block.lessonId(), blockId, request.html(), text.updatedBy());
        if (problem == null) {
            repository.htmlSaved(blockId, request.number());
        } else {
            repository.htmlRefused(blockId, problem);
            metrics.refused(problem);
        }
        channel.signal(new DraftSignal(Kind.TEXT, revisionId, blockId));
        return new LiveText.HtmlSaved(problem == null ? request.number() : text.htmlNumber(), problem);
    }

    // ---- xuất bản --------------------------------------------------------------------------------

    /** Ngừng nhận thay đổi tối đa 25 giây và nêu các văn bản chưa lưu xong HTML. */
    @Transactional
    public LiveText.Prepared prepare(Long courseId, Long revisionId) {
        String userId = SecurityContextUtils.getUserId();
        requireManager(userId, courseId, revisionId);
        var until = repository.stop(revisionId, userId, EditingLimits.PUBLISH_STOP)
            .orElseThrow(() -> new BusinessException(LearningResponseCode.CONFLICT));
        // Chờ các thay đổi đang ghi dở; thay đổi tới sau sẽ thấy lệnh ngừng khi giao dịch này xong.
        repository.lockTexts(revisionId);
        List<LiveText.Late> late = guard.enabled(revisionId) ? repository.late(revisionId).stream()
            .map(text -> new LiveText.Late(text.blockId(), text.lessonId(), text.lessonTitle(), text.number(),
                text.problem())).toList() : List.of();
        return new LiveText.Prepared(until, late);
    }

    /** Cho gõ tiếp khi không xuất bản nữa. */
    @Transactional
    public void resume(Long courseId, Long revisionId) {
        String userId = SecurityContextUtils.getUserId();
        requireManager(userId, courseId, revisionId);
        repository.resume(revisionId, userId);
    }

    private void requireManager(String userId, Long courseId, Long revisionId) {
        drafts.requireWritable(userId, courseId, revisionId);
        if (!drafts.manages(userId, courseId)) {
            throw new AccessDeniedException("Only a course manager may publish");
        }
    }

    // ---- kênh trực tiếp --------------------------------------------------------------------------

    /**
     * Ghi một thay đổi của trang. Quyền được kiểm tra ở từng thay đổi, vì lần kiểm tra định kỳ của
     * kết nối có thể đã cũ gần một phút.
     */
    @Transactional
    public Stored store(EditingAccess access, Long blockId, String documentId, int schemaVersion, byte[] change) {
        tickets.requireValid(access);
        if (!guard.enabled(access.revisionId())) {
            return Stored.refused(Refusal.OFF);
        }
        Text text = repository.lockText(blockId).filter(row -> row.revisionId().equals(access.revisionId())
            && row.documentId().equals(documentId)).orElse(null);
        if (text == null) {
            return Stored.refused(Refusal.GONE);
        }
        if (repository.stopped(access.revisionId())) {
            return Stored.refused(Refusal.STOPPED);
        }
        if (schemaVersion < text.schemaVersion()) {
            return Stored.refused(Refusal.SCHEMA);
        }
        if (change.length > EditingLimits.CHANGE_BYTES || text.sizeBytes() + change.length > EditingLimits.TEXT_BYTES) {
            return Stored.refused(Refusal.SIZE);
        }
        long number = repository.addChange(text, schemaVersion, change, access.userId());
        channel.signal(new DraftSignal(Kind.TEXT, access.revisionId(), blockId));
        return new Stored(number, null);
    }

    /** Phần của văn bản mà các trang chưa có. state chỉ có khi các thay đổi cũ hơn number đã được gộp mất. */
    public record News(Text text, byte[] state, List<Change> changes) {
    }

    /** Đọc trong một ảnh chụp: thay đổi mới hoặc lần gộp xen giữa các câu đọc sẽ làm trang nhận trùng hoặc mất chữ. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<News> after(Long revisionId, Long blockId, long number) {
        return repository.text(blockId).filter(text -> text.revisionId().equals(revisionId)).map(text ->
            new News(text, number < text.stateNumber() ? repository.state(blockId) : null,
                repository.changesAfter(blockId, Math.max(number, text.stateNumber()))));
    }
}
