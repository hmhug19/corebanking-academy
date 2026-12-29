package vn.com.coreacademy.coauthoring.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import vn.com.coreacademy.coauthoring.config.EditingProperties;
import vn.com.coreacademy.coauthoring.metrics.EditingMetrics;
import vn.com.coreacademy.coauthoring.repository.EditingRepository;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository.Late;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository.Text;
import vn.com.coreacademy.common.dto.FieldViolation;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.dto.DraftSignal;
import vn.com.coreacademy.learning.dto.DraftSignal.Kind;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.service.CourseStructureGuard;
import vn.com.coreacademy.learning.service.DraftTexts;

/** Văn bản gõ chung có đang bật cho một bản nháp không, và các cách lưu khác phải nhường nó ra sao. */
@Component
@RequiredArgsConstructor
public class LiveTextGuard implements DraftTexts {
    private final EditingProperties properties;
    private final LiveTextRepository repository;
    private final EditingRepository channel;
    private final List<CourseStructureGuard> jobs;
    private final EditingMetrics metrics;

    /** Tắt khi chưa bật cờ, và khi AI kiểu cũ còn viết vào khóa: nó thay cả bài mà không biết văn bản gõ chung. */
    public boolean enabled(Long revisionId) {
        return properties.liveText() && jobs.stream().noneMatch(job -> job.structureLocked(revisionId));
    }

    @Override
    public Set<Long> lockLesson(Long revisionId, Long lessonId) {
        repository.lockBlocks(lessonId);
        List<Text> texts = repository.lockLessonTexts(lessonId);
        if (texts.isEmpty()) {
            return Set.of();
        }
        if (!enabled(revisionId)) {
            // Từ đây body do cách lưu theo version quyết định; giữ văn bản cũ thì lần bật sau sẽ đè lên nó.
            repository.removeLessonTexts(lessonId);
            return Set.of();
        }
        return texts.stream().map(Text::blockId).collect(Collectors.toSet());
    }

    @Override
    public void requireNone(Long revisionId) {
        if (enabled(revisionId) && repository.hasTexts(revisionId)) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
        repository.removeTexts(revisionId);
    }

    @Override
    public void removeDeleted(Long revisionId) {
        repository.removeDeleted(revisionId)
            .forEach(block -> channel.signal(new DraftSignal(Kind.TEXT, revisionId, block)));
    }

    @Override
    public void publish(Long revisionId) {
        repository.lockTexts(revisionId);
        List<Late> late = enabled(revisionId) ? repository.late(revisionId) : List.of();
        if (!late.isEmpty()) {
            metrics.publishBehind();
            throw new BusinessException(LearningResponseCode.TEXT_NOT_SAVED, late.stream()
                .map(text -> new FieldViolation("blocks[" + text.blockId() + "]",
                    text.problem() == null ? "BEHIND" : "TOO_LARGE", "Bài “" + text.lessonTitle() + "”: "
                    + (text.problem() == null ? "văn bản chưa lưu xong." : "văn bản quá dài hoặc quá nhiều ảnh.")))
                .toList());
        }
        repository.removeTexts(revisionId);
        repository.removeStop(revisionId);
    }

    @Override
    public Set<Long> editedLessons(Long revisionId) {
        return new HashSet<>(repository.editedLessons(revisionId));
    }
}
