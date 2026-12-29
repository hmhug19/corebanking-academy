package vn.com.coreacademy.learning.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.learning.constants.LearningCodes.AssetUsage;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.BodyFormat;
import vn.com.coreacademy.learning.constants.LearningLimits;
import vn.com.coreacademy.learning.entity.BlockAsset;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseLesson;
import vn.com.coreacademy.learning.entity.LessonBlock;
import vn.com.coreacademy.learning.repository.LearningRepository;

/**
 * Ghi HTML của văn bản gõ chung vào khối chữ. Không tăng version của bài hay bản nháp: chữ được lưu vài giây một lần,
 * còn version là để người sửa phần khác của bài không bị từ chối vì một việc không đụng tới phần họ sửa.
 */
@Service
@RequiredArgsConstructor
public class LearningTextWriter {
    public static final String TOO_LONG = "long";
    public static final String TOO_MANY_IMAGES = "images";

    /** Lưu liên tục nên chỉ ghi audit khi đổi người hoặc sau một quãng nghỉ. */
    private static final Duration AUDIT_EVERY = Duration.ofMinutes(10);

    private final LearningRepository repository;
    private final LearningContentService content;
    private final IdentityAuditService audit;

    /** Trả lý do không ghi được, hoặc null khi đã ghi. Người gọi đang giữ khóa của khối. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String write(Long courseId, Long lessonId, Long blockId, String source, String actor) {
        String html = LearningDraftTree.cleanLessonHtml(source);
        if (html != null && html.length() > LearningLimits.MAX_TEXT_BODY_CHARS) {
            return TOO_LONG;
        }
        Set<Long> images = images(html);
        if (images.size() > LearningLimits.MAX_ASSETS_PER_BLOCK) {
            return TOO_MANY_IMAGES;
        }

        Course course = repository.require(Course.class, courseId);
        LessonBlock block = repository.require(LessonBlock.class, blockId);
        repository.refresh(block);
        boolean sameImages = writeImages(course, blockId, images, actor);
        if (sameImages && Objects.equals(block.getBody(), html) && BodyFormat.HTML.equals(block.getBodyFormat())) {
            return null;
        }
        block.setBody(html);
        block.setBodyFormat(BodyFormat.HTML);
        repository.save(block, actor);

        CourseLesson lesson = repository.require(CourseLesson.class, lessonId);
        if (!actor.equals(lesson.getUpdatedBy())
            || lesson.getUpdateTime().isBefore(Instant.now().minus(AUDIT_EVERY))) {
            audit.record(actor, AuditAction.DRAFT_SAVED, "course", courseId.toString(), course.getOwnerOrgId(),
                Map.of());
        }
        // Lần chạy sau của AI không được viết đè chữ người vừa sửa.
        repository.textEdited(lessonId, actor, LearningAiOwnership.USER_EDITED);
        return null;
    }

    private static Set<Long> images(String html) {
        Set<Long> ids = new LinkedHashSet<>();
        if (html != null) {
            Jsoup.parseBodyFragment(html).select("img")
                .forEach(image -> ids.add(Long.valueOf(image.attr("data-asset-id"))));
        }
        return ids;
    }

    /** Ảnh của khối đúng bằng ảnh trong chữ; ảnh còn dùng giữ nguyên dòng cũ. true khi không có gì đổi. */
    private boolean writeImages(Course course, Long blockId, Set<Long> images, String actor) {
        List<BlockAsset> links = repository.blockAssetLinks(blockId);
        List<Long> before = links.stream().map(BlockAsset::getAssetId).toList();
        if (before.equals(List.copyOf(images))) {
            return true;
        }
        links.stream().filter(link -> !images.contains(link.getAssetId())).forEach(repository::remove);
        int sort = links.stream().mapToInt(BlockAsset::getSortNo).max().orElse(-1) + 1;
        for (Long image : images) {
            if (!before.contains(image)) {
                content.requireTextImage(course, image);
                BlockAsset link = new BlockAsset();
                link.setBlockId(blockId);
                link.setAssetId(image);
                link.setUsage(AssetUsage.IMAGE);
                link.setSortNo(sort++);
                repository.save(link, actor);
            }
        }
        return before.size() == images.size() && images.containsAll(before);
    }
}
