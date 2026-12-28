package vn.com.coreacademy.learning.service;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Component;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.constants.LearningCodes.AssetUsage;
import vn.com.coreacademy.learning.constants.LearningCodes.BlockType;
import vn.com.coreacademy.learning.constants.LearningCodes.BodyFormat;
import vn.com.coreacademy.learning.constants.LearningCodes.LessonType;
import vn.com.coreacademy.learning.constants.LearningCodes.ScormCompletion;
import vn.com.coreacademy.learning.dto.LearningRequests;
import vn.com.coreacademy.learning.entity.BlockAsset;
import vn.com.coreacademy.learning.entity.CourseChapter;
import vn.com.coreacademy.learning.entity.CourseLesson;
import vn.com.coreacademy.learning.entity.CourseObjective;
import vn.com.coreacademy.learning.entity.LearningRecord;
import vn.com.coreacademy.learning.entity.LessonBlock;
import vn.com.coreacademy.learning.entity.ProcessStep;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.mapper.FlowModelJson;
import vn.com.coreacademy.learning.mapper.LessonBlockJson;
import vn.com.coreacademy.learning.mapper.RoleplayModelJson;
import vn.com.coreacademy.learning.repository.LearningRepository;

/**
 * Ghi cây chương, bài, khối của một bản nháp. Chương, bài, khối có ID được sửa tại chỗ nên giữ định danh qua mọi lần
 * lưu: điểm XP, liên kết Community và ghi chú của trợ lý đều bám vào ID bài. Dòng không đổi thì không được ghi, để
 * người sửa và version của nó nói đúng. Payload không có ID nào vẫn thay cả cây bằng dòng mới.
 */
@Component
@RequiredArgsConstructor
public class LearningDraftTree {
    private static final Cleaner LESSON_HTML = new Cleaner(new Safelist()
        .addTags("p", "div", "br", "h2", "h3", "h4", "ul", "ol", "li", "blockquote", "pre", "code",
            "b", "strong", "i", "em", "u", "s", "strike", "a", "table", "caption", "thead", "tbody",
            "tfoot", "tr", "th", "td", "img")
        .addAttributes("td", "colspan", "rowspan")
        .addAttributes("th", "colspan", "rowspan")
        .addAttributes("img", "data-asset-id", "alt")
        .addAttributes("a", "href")
        .addProtocols("a", "href", "https", "http"));

    private final LearningRepository repository;

    /** Cây đang lưu của bản nháp, tra theo ID. */
    private record Stored(Map<Long, CourseChapter> chapters, Map<Long, CourseLesson> lessons,
                          Map<Long, LessonBlock> blocks, Map<Long, List<BlockAsset>> assets,
                          Map<Long, List<ProcessStep>> steps) {
    }

    /**
     * Đưa cây đang lưu về đúng nội dung gửi lên và trả ID các bài đã xóa. ID không thuộc bản nháp này hoặc bị lặp thì
     * từ chối trước khi ghi. Caller giữ khóa ghi và đã kiểm tra nội dung từng khối.
     */
    Set<Long> write(Long revisionId, LearningRequests.DraftContent draft, String actor) {
        Stored stored = load(revisionId);
        requireOwnIds(draft, stored);
        Set<Long> deletedLessons = removeMissing(draft, stored);

        writeObjectives(revisionId, draft.objectives(), actor);
        for (int ci = 0; ci < draft.chapters().size(); ci++) {
            var input = draft.chapters().get(ci);
            CourseChapter chapter = writeChapter(revisionId, input, ci, stored, actor);
            for (int li = 0; li < input.lessons().size(); li++) {
                writeLesson(chapter.getId(), input.lessons().get(li), li, stored, actor);
            }
        }
        return deletedLessons;
    }

    /** Thêm một khối mới vào bài. */
    void addBlock(Long lessonId, LearningRequests.BlockInput input, int sort, String actor) {
        LessonBlock block = new LessonBlock();
        block.setLessonId(lessonId);
        fill(block, input, sort);
        repository.save(block, actor);
        writeAssets(block.getId(), input.assets(), actor);
        writeSteps(block.getId(), input.steps(), actor);
    }

    private Stored load(Long revisionId) {
        return new Stored(byId(repository.chapters(revisionId), CourseChapter::getId),
            byId(repository.lessons(revisionId), CourseLesson::getId),
            byId(repository.blocks(revisionId), LessonBlock::getId),
            repository.assetLinks(revisionId).stream().collect(Collectors.groupingBy(BlockAsset::getBlockId)),
            repository.steps(revisionId).stream().collect(Collectors.groupingBy(ProcessStep::getBlockId)));
    }

    private static <T extends LearningRecord> Map<Long, T> byId(List<T> rows, Function<T, Long> id) {
        return rows.stream().collect(Collectors.toMap(id, Function.identity()));
    }

    private static void requireOwnIds(LearningRequests.DraftContent draft, Stored stored) {
        Set<Long> chapters = new HashSet<>();
        Set<Long> lessons = new HashSet<>();
        Set<Long> blocks = new HashSet<>();
        for (int ci = 0; ci < draft.chapters().size(); ci++) {
            var chapter = draft.chapters().get(ci);
            String chapterPath = "chapters[" + ci + "].";
            requireOwn(chapter.chapterId(), stored.chapters().keySet(), chapters, chapterPath + "chapterId");
            for (int li = 0; li < chapter.lessons().size(); li++) {
                var lesson = chapter.lessons().get(li);
                String lessonPath = chapterPath + "lessons[" + li + "].";
                requireOwn(lesson.lessonId(), stored.lessons().keySet(), lessons, lessonPath + "lessonId");
                for (int bi = 0; bi < lesson.blocks().size(); bi++) {
                    requireOwn(lesson.blocks().get(bi).blockId(), stored.blocks().keySet(), blocks,
                        lessonPath + "blocks[" + bi + "].blockId");
                }
            }
        }
    }

    private static void requireOwn(Long id, Set<Long> own, Set<Long> seen, String path) {
        if (id != null && (!own.contains(id) || !seen.add(id))) {
            throw BusinessException.field(LearningResponseCode.INVALID_REFERENCE, path, "INVALID_REFERENCE",
                "Chương, bài hoặc khối không thuộc bản nháp này hoặc bị lặp lại.");
        }
    }

    private Set<Long> removeMissing(LearningRequests.DraftContent draft, Stored stored) {
        Set<Long> chapters = new HashSet<>(stored.chapters().keySet());
        Set<Long> lessons = new HashSet<>(stored.lessons().keySet());
        Set<Long> blocks = new HashSet<>(stored.blocks().keySet());
        for (var chapter : draft.chapters()) {
            chapters.remove(chapter.chapterId());
            for (var lesson : chapter.lessons()) {
                lessons.remove(lesson.lessonId());
                lesson.blocks().forEach(block -> blocks.remove(block.blockId()));
            }
        }

        for (Long id : blocks) {
            stored.steps().getOrDefault(id, List.of()).forEach(repository::remove);
            stored.assets().getOrDefault(id, List.of()).forEach(repository::remove);
            repository.remove(stored.blocks().get(id));
        }
        lessons.forEach(id -> repository.remove(stored.lessons().get(id)));
        chapters.forEach(id -> repository.remove(stored.chapters().get(id)));
        return lessons;
    }

    private void writeObjectives(Long revisionId, List<String> descriptions, String actor) {
        List<CourseObjective> existing = repository.objectives(revisionId);
        if (existing.stream().map(CourseObjective::getDescription).toList().equals(descriptions)) {
            return;
        }
        existing.forEach(repository::remove);
        for (int i = 0; i < descriptions.size(); i++) {
            CourseObjective objective = new CourseObjective();
            objective.setRevisionId(revisionId);
            objective.setDescription(descriptions.get(i));
            objective.setSortNo(i);
            repository.save(objective, actor);
        }
    }

    private CourseChapter writeChapter(Long revisionId, LearningRequests.ChapterInput input, int sort, Stored stored,
                                       String actor) {
        CourseChapter chapter = input.chapterId() == null ? new CourseChapter()
            : stored.chapters().get(input.chapterId());
        if (chapter.getId() != null && chapter.getTitle().equals(input.title()) && chapter.getSortNo() == sort) {
            return chapter;
        }
        chapter.setRevisionId(revisionId);
        chapter.setTitle(input.title());
        chapter.setSortNo(sort);
        return repository.save(chapter, actor);
    }

    private void writeLesson(Long chapterId, LearningRequests.LessonInput input, int sort, Stored stored,
                             String actor) {
        if (input.lessonId() == null) {
            CourseLesson lesson = new CourseLesson();
            lesson.setChapterId(chapterId);
            lesson.setSortNo(sort);
            fill(lesson, input);
            repository.save(lesson, actor);
            writeBlocks(lesson.getId(), input.blocks(), stored, actor);
            return;
        }

        CourseLesson lesson = stored.lessons().get(input.lessonId());
        if (!lesson.getChapterId().equals(chapterId) || lesson.getSortNo() != sort) {
            repository.placeLesson(lesson, chapterId, sort);
        }
        // Đếm khối trước khi ghi: bài mất một khối (xóa hoặc chuyển đi) cũng là bài vừa sửa.
        long before = stored.blocks().values().stream().filter(block -> block.getLessonId().equals(lesson.getId()))
            .count();
        boolean blocksChanged = writeBlocks(lesson.getId(), input.blocks(), stored, actor);
        if (blocksChanged || before != input.blocks().size() || !same(lesson, input)) {
            fill(lesson, input);
            lesson.markEdited();
            repository.save(lesson, actor);
        }
    }

    private static void fill(CourseLesson lesson, LearningRequests.LessonInput input) {
        lesson.setTitle(input.title());
        lesson.setLessonType(input.lessonType());
        lesson.setEstimatedDurationSeconds(input.estimatedDurationSeconds());
        lesson.setIsRequired(input.isRequired());
        lesson.setQuizId(input.quizId());
        lesson.setScormPackageId(input.scormPackageId());
        lesson.setScormCompletionRule(completionRule(input));
    }

    private static boolean same(CourseLesson lesson, LearningRequests.LessonInput input) {
        return lesson.getTitle().equals(input.title())
            && lesson.getLessonType().equals(input.lessonType())
            && sameNumber(lesson.getEstimatedDurationSeconds(), input.estimatedDurationSeconds())
            && lesson.getIsRequired() == input.isRequired()
            && Objects.equals(lesson.getQuizId(), input.quizId())
            && Objects.equals(lesson.getScormPackageId(), input.scormPackageId())
            && Objects.equals(lesson.getScormCompletionRule(), completionRule(input));
    }

    private static String completionRule(LearningRequests.LessonInput input) {
        if (!LessonType.SCORM.equals(input.lessonType())) {
            return null;
        }
        return input.scormCompletionRule() == null ? ScormCompletion.COMPLETED_OR_PASSED : input.scormCompletionRule();
    }

    /** Ghi các khối của bài; true khi có khối mới, khối đổi nội dung, đổi thứ tự hoặc chuyển từ bài khác tới. */
    private boolean writeBlocks(Long lessonId, List<LearningRequests.BlockInput> inputs, Stored stored, String actor) {
        boolean changed = false;
        for (int i = 0; i < inputs.size(); i++) {
            var input = inputs.get(i);
            if (input.blockId() == null) {
                addBlock(lessonId, input, i, actor);
                changed = true;
                continue;
            }
            LessonBlock block = stored.blocks().get(input.blockId());
            List<BlockAsset> assets = stored.assets().getOrDefault(block.getId(), List.of());
            List<ProcessStep> steps = stored.steps().getOrDefault(block.getId(), List.of());
            boolean sameAssets = sameAssets(assets, input.assets());
            boolean sameSteps = sameSteps(steps, input.steps());
            if (sameAssets && sameSteps && block.getLessonId().equals(lessonId) && same(block, input, i)) {
                continue;
            }

            block.setLessonId(lessonId);
            fill(block, input, i);
            repository.save(block, actor);
            if (!sameAssets) {
                assets.forEach(repository::remove);
                writeAssets(block.getId(), input.assets(), actor);
            }
            if (!sameSteps) {
                steps.forEach(repository::remove);
                writeSteps(block.getId(), input.steps(), actor);
            }
            changed = true;
        }
        return changed;
    }

    private static void fill(LessonBlock block, LearningRequests.BlockInput input, int sort) {
        block.setBlockType(input.blockType());
        block.setTitle(input.title());
        block.setBody(storedBody(input));
        block.setBodyFormat(input.bodyFormat());
        block.setCompletionMode(input.completionMode());
        block.setCompletionThreshold(input.completionThreshold());
        block.setIsRequired(input.isRequired());
        block.setSortNo(sort);
        block.setVideoChapters(LessonBlockJson.chaptersColumn(input.videoChapters()));
        block.setTranscript(LessonBlockJson.linesColumn(input.transcript()));
        block.setAllowSeeking(input.allowSeeking());
        block.setFlowModel(flowColumn(input));
        block.setRoleplayModel(roleplayColumn(input));
        block.setMediaAssetId(primaryAsset(input));
    }

    private static boolean same(LessonBlock block, LearningRequests.BlockInput input, int sort) {
        return block.getSortNo() == sort
            && block.getBlockType().equals(input.blockType())
            && block.getTitle().equals(input.title())
            && sameBody(block, input)
            && block.getCompletionMode().equals(input.completionMode())
            && sameNumber(block.getCompletionThreshold(), input.completionThreshold())
            && block.getIsRequired() == input.isRequired()
            && block.getAllowSeeking() == input.allowSeeking()
            && Objects.equals(block.getMediaAssetId(), primaryAsset(input))
            && sameJson(block.getVideoChapters(), LessonBlockJson.chaptersColumn(input.videoChapters()))
            && sameJson(block.getTranscript(), LessonBlockJson.linesColumn(input.transcript()))
            // Đọc lại qua DTO: bản lưu cũ có thể thiếu trường mà bản ghi mới có với giá trị null.
            && sameJson(FlowModelJson.column(FlowModelJson.read(block.getFlowModel())), flowColumn(input))
            && sameJson(RoleplayModelJson.column(RoleplayModelJson.read(block.getRoleplayModel())),
                roleplayColumn(input));
    }

    /** Khoảng trắng hai đầu và định dạng của một nội dung trống không phải là thay đổi: trình soạn bỏ chúng khi gửi. */
    private static boolean sameBody(LessonBlock block, LearningRequests.BlockInput input) {
        String stored = trimmed(block.getBody());
        if (stored == null && trimmed(input.body()) == null) {
            return true;
        }
        return Objects.equals(block.getBodyFormat(), input.bodyFormat())
            && (Objects.equals(stored, trimmed(input.body())) || Objects.equals(stored, trimmed(storedBody(input))));
    }

    private static String storedBody(LearningRequests.BlockInput input) {
        return BodyFormat.HTML.equals(input.bodyFormat()) ? cleanLessonHtml(input.body()) : input.body();
    }

    private static JsonNode flowColumn(LearningRequests.BlockInput input) {
        return BlockType.FLOW.equals(input.blockType())
            ? FlowModelJson.column(FlowModelRules.validated(input.flow())) : null;
    }

    private static JsonNode roleplayColumn(LearningRequests.BlockInput input) {
        return input.roleplay() == null ? null
            : RoleplayModelJson.column(RoleplayRules.validated(input.roleplay()));
    }

    private static Long primaryAsset(LearningRequests.BlockInput input) {
        return input.assets().stream().filter(asset -> AssetUsage.PRIMARY.equals(asset.usage()))
            .map(LearningRequests.AssetUse::assetId).findFirst().orElse(null);
    }

    private static boolean sameAssets(List<BlockAsset> stored, List<LearningRequests.AssetUse> inputs) {
        return stored.stream().map(asset -> new LearningRequests.AssetUse(asset.getAssetId(), asset.getUsage(),
            trimmed(asset.getCaption()), trimmed(asset.getAltText()))).toList()
            .equals(inputs.stream().map(asset -> new LearningRequests.AssetUse(asset.assetId(), asset.usage(),
                trimmed(asset.caption()), trimmed(asset.altText()))).toList());
    }

    private static boolean sameSteps(List<ProcessStep> stored, List<LearningRequests.StepInput> inputs) {
        return stored.stream().map(step -> new LearningRequests.StepInput(step.getTitle(),
            trimmed(step.getDescription()))).toList()
            .equals(inputs.stream().map(step -> new LearningRequests.StepInput(step.title(),
                trimmed(step.description()))).toList());
    }

    private void writeAssets(Long blockId, List<LearningRequests.AssetUse> inputs, String actor) {
        for (int i = 0; i < inputs.size(); i++) {
            var use = inputs.get(i);
            BlockAsset link = new BlockAsset();
            link.setBlockId(blockId);
            link.setAssetId(use.assetId());
            link.setUsage(use.usage());
            link.setCaption(use.caption());
            link.setAltText(use.altText());
            link.setSortNo(i);
            repository.save(link, actor);
        }
    }

    private void writeSteps(Long blockId, List<LearningRequests.StepInput> inputs, String actor) {
        for (int i = 0; i < inputs.size(); i++) {
            var input = inputs.get(i);
            ProcessStep step = new ProcessStep();
            step.setBlockId(blockId);
            step.setTitle(input.title());
            step.setDescription(input.description());
            step.setSortNo(i);
            repository.save(step, actor);
        }
    }

    private static String trimmed(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static boolean sameNumber(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? a == b : a.compareTo(b) == 0;
    }

    /** So sánh số theo giá trị: jsonb đọc 90 thành số nguyên trong khi bản gửi lên là BigDecimal 90.0. */
    private static boolean sameJson(JsonNode a, JsonNode b) {
        boolean noA = a == null || a.isNull();
        boolean noB = b == null || b.isNull();
        if (noA || noB) {
            return noA && noB;
        }
        return a.equals((x, y) -> x.isNumber() && y.isNumber()
            ? x.decimalValue().compareTo(y.decimalValue()) : x.equals(y) ? 0 : 1, b);
    }

    private static String cleanLessonHtml(String source) {
        if (source == null || source.isBlank()) {
            return null;
        }
        Document parsed = Jsoup.parseBodyFragment(source);
        parsed.select("img").stream().filter(image -> !image.attr("data-asset-id").matches("[1-9][0-9]{0,17}"))
            .forEach(Element::remove);
        Document cleaned = LESSON_HTML.clean(parsed);
        for (var cell : cleaned.select("td,th")) {
            for (String span : List.of("colspan", "rowspan")) {
                String value = cell.attr(span);
                if (!value.matches("[1-9][0-9]?|100")) cell.removeAttr(span);
            }
        }
        cleaned.outputSettings().prettyPrint(false);
        return cleaned.body().hasText() || !cleaned.select("img,table").isEmpty() ? cleaned.body().html() : null;
    }
}
