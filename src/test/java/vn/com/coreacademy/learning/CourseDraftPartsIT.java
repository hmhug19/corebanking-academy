package vn.com.coreacademy.learning;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;

/** Lưu từng phần của bản nháp: một bài, cấu trúc, bài kiểm tra; người khác đang sửa phần khác không bị từ chối. */
class CourseDraftPartsIT extends CourseDraftIntegrationTest {
    private static void moveFirstLessonLast(ObjectNode body) {
        ArrayNode lessons = (ArrayNode) body.at("/chapters/0/lessons");
        lessons.add(lessons.remove(0));
    }

    /** Chạy các yêu cầu đúng cùng lúc; trả messageCode của từng yêu cầu. */
    private List<String> together(List<Callable<JsonNode>> calls) throws Exception {
        CyclicBarrier start = new CyclicBarrier(calls.size());
        var pool = Executors.newFixedThreadPool(calls.size());
        try {
            var running = calls.stream().map(call -> pool.submit(() -> {
                start.await();
                return call.call().path("messageCode").asText();
            })).toList();
            List<String> codes = new ArrayList<>();
            for (var one : running) {
                codes.add(one.get());
            }
            return codes;
        } finally {
            pool.shutdownNow();
        }
    }

    private JsonNode answer(String user, MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(api.raw(user, request).getContentAsByteArray());
    }

    // ---- một bài ---------------------------------------------------------------------------------

    @Test
    void twoPeopleSaveDifferentLessonsAtTheSameTimeAndBothSucceed() throws Exception {
        JsonNode page = latest(threeLessons());
        JsonNode theirs = latest(page);

        assertThat(together(List.of(() -> answer(INSTRUCTOR, putLesson(page, 0, 0, text("Chữ của Lan"))),
            () -> answer(ADMIN, putLesson(theirs, 0, 1, text("Chữ của Minh"))))))
            .containsExactly("CORE-SUCCESS", "CORE-SUCCESS");

        JsonNode after = latest(page);
        assertThat(after.at("/chapters/0/lessons/0/blocks/0/block/body").asText()).isEqualTo("Chữ của Lan");
        assertThat(after.at("/chapters/0/lessons/1/blocks/0/block/body").asText()).isEqualTo("Chữ của Minh");
        assertThat(ids(after)).isEqualTo(ids(page));
        assertThat(lesson(after, 0, 1).path("lastEditedBy").asText()).isEqualTo(fullName(ADMIN));
        assertThat(lesson(after, 1, 0)).isEqualTo(lesson(page, 1, 0));
    }

    @Test
    void ofTwoSavesOfOneLessonFromTheSameVersionExactlyOneSucceeds() throws Exception {
        JsonNode page = threeLessons();

        assertThat(together(List.of(() -> answer(INSTRUCTOR, putLesson(page, 0, 0, text("Một"))),
            () -> answer(ADMIN, putLesson(page, 0, 0, text("Hai"))))))
            .containsExactlyInAnyOrder("CORE-SUCCESS", "LEARNING-CONFLICT");
    }

    @Test
    void aBlockChangeIsAChangeOfTheLessonAndAnOldPageCannotSaveTheWholeDraftOverIt() {
        JsonNode page = threeLessons();

        JsonNode saved = api.ok(ADMIN, putLesson(page, 0, 0, text("Mới")));

        assertThat(lesson(saved, 0, 0).path("rowVersion").asLong())
            .isGreaterThan(lesson(page, 0, 0).path("rowVersion").asLong());
        assertThat(saved.at("/revision/lastSavedBy").asText()).isEqualTo(fullName(ADMIN));
        assertThat(saved.at("/revision/structureVersion")).isEqualTo(page.at("/revision/structureVersion"));
        api.error(INSTRUCTOR, put(page, body -> body.put("title", "Trang cũ")), "LEARNING-CONFLICT");
    }

    @Test
    void savingALessonUnchangedWritesNothing() {
        JsonNode page = threeLessons();

        JsonNode saved = api.ok(ADMIN, putLesson(page, 0, 1, lesson -> { }));

        assertThat(edits(saved)).isEqualTo(edits(page));
        assertThat(saved.at("/revision/rowVersion")).isEqualTo(page.at("/revision/rowVersion"));
    }

    @Test
    void aLessonSaveAddsAndRemovesItsOwnBlocksAndRefusesThoseOfAnother() {
        JsonNode page = threeLessons();
        JsonNode bigger = api.ok(INSTRUCTOR, putLesson(page, 0, 0, lesson -> {
            ArrayNode blocks = (ArrayNode) lesson.path("blocks");
            ObjectNode extra = blocks.path(0).deepCopy();
            extra.remove("blockId");
            blocks.insert(0, extra.put("title", "Khối mới"));
        }));
        assertThat(bigger.at("/chapters/0/lessons/0/blocks")).hasSize(2);
        assertThat(bigger.at("/chapters/0/lessons/0/blocks/1/block/id"))
            .isEqualTo(page.at("/chapters/0/lessons/0/blocks/0/block/id"));

        JsonNode smaller = api.ok(INSTRUCTOR, putLesson(bigger, 0, 0,
            lesson -> ((ArrayNode) lesson.path("blocks")).remove(1)));
        assertThat(smaller.at("/chapters/0/lessons/0/blocks")).hasSize(1);

        long foreign = page.at("/chapters/0/lessons/1/blocks/0/block/id").asLong();
        api.error(INSTRUCTOR, putLesson(smaller, 0, 0,
            lesson -> ((ObjectNode) lesson.at("/blocks/0")).put("blockId", foreign)), "LEARNING-INVALID_REFERENCE");
    }

    @Test
    void theKeyOfAKichBanStaysUniqueAcrossTheCourseWhenLessonsAreSavedAlone() {
        JsonNode page = threeLessons();
        Map<String, Object> flow = RoleplayFixtures.block(RoleplayFixtures.roleplay("kb-dung-chung"));
        Consumer<ObjectNode> withFlow = lesson -> lesson.putArray("blocks").add(json.valueToTree(flow));

        JsonNode saved = api.ok(INSTRUCTOR, putLesson(page, 0, 0, withFlow));

        JsonNode refused = api.error(INSTRUCTOR, putLesson(saved, 0, 1, withFlow), "CORE-VALIDATION_FAILED");
        assertThat(refused.at("/errors/0/field").asText()).isEqualTo("roleplay.key");
        api.ok(INSTRUCTOR, putLesson(saved, 0, 0, lesson -> lesson.put("title", "Vẫn lưu được chính bài đó")));
    }

    @Test
    void aLessonOfAnotherDraftCannotBeSavedThroughThisOne() {
        JsonNode page = threeLessons();
        JsonNode other = threeLessons();
        ObjectNode body = json.createObjectNode().put("expectedVersion", 0);
        body.set("lesson", lessonInput(other.at("/chapters/0/lessons/0")));

        api.error(INSTRUCTOR, api.put(body, LESSON, courseId(page), revisionId(page),
            lesson(other, 0, 0).path("id").asLong()), "LEARNING-NOT_FOUND");
    }

    // ---- cấu trúc --------------------------------------------------------------------------------

    @Test
    void reorderingWhileAnotherPersonSavesALessonKeepsBoth() throws Exception {
        JsonNode page = threeLessons();
        long moved = lesson(page, 0, 0).path("id").asLong();

        assertThat(together(List.of(
            () -> answer(INSTRUCTOR, putStructure(page, CourseDraftPartsIT::moveFirstLessonLast)),
            () -> answer(ADMIN, putLesson(page, 0, 0, text("Viết trong lúc đổi chỗ"))))))
            .containsExactly("CORE-SUCCESS", "CORE-SUCCESS");

        JsonNode after = latest(page);
        assertThat(lesson(after, 0, 1).path("id").asLong()).isEqualTo(moved);
        assertThat(after.at("/chapters/0/lessons/1/blocks/0/block/body").asText()).isEqualTo("Viết trong lúc đổi chỗ");
        assertThat(lesson(after, 0, 1).path("lastEditedBy").asText()).isEqualTo(fullName(ADMIN));
    }

    @Test
    void ofTwoReordersTheSecondIsRefusedAndCanBeRepeated() {
        JsonNode page = threeLessons();
        api.ok(ADMIN, putStructure(page, body -> {
            ArrayNode chapters = (ArrayNode) body.path("chapters");
            chapters.add(chapters.remove(0));
        }));

        api.error(INSTRUCTOR, putStructure(page, CourseDraftPartsIT::moveFirstLessonLast), "LEARNING-CONFLICT");

        JsonNode newOrder = latest(page);
        api.ok(INSTRUCTOR, putStructure(newOrder, body -> body.put("title", "Lưu lại được")));
    }

    @Test
    void aStructureSaveNeitherCarriesNorChangesLessonContent() {
        JsonNode page = latest(threeLessons());

        JsonNode saved = api.ok(ADMIN, putStructure(page, body -> {
            body.put("title", "Tên khóa mới").put("rewardPoints", 7);
            ((ObjectNode) body.at("/chapters/0")).put("title", "Chương đổi tên");
            ((ObjectNode) body.at("/chapters/0/lessons/0")).put("title", "Không được đổi").putArray("blocks");
            ((ArrayNode) body.at("/chapters/1/lessons")).addObject().put("title", "Bài mới")
                .put("lessonType", "content");
        }));

        for (int li = 0; li < 2; li++) {
            assertThat(saved.at("/chapters/0/lessons/" + li)).isEqualTo(page.at("/chapters/0/lessons/" + li));
        }
        assertThat(saved.at("/chapters/0/chapter/title").asText()).isEqualTo("Chương đổi tên");
        assertThat(saved.at("/completionRule/rewardPoints").asInt()).isEqualTo(7);
        assertThat(lesson(saved, 1, 1).path("title").asText()).isEqualTo("Bài mới");
        assertThat(saved.at("/revision/structureVersion").asLong())
            .isGreaterThan(page.at("/revision/structureVersion").asLong());
    }

    @Test
    void aLessonIsDeletedOnlyByThoseWhoSawItsLatestContent() {
        JsonNode page = threeLessons();
        long deleted = lesson(page, 0, 1).path("id").asLong();
        Consumer<ObjectNode> delete = body -> ((ArrayNode) body.at("/chapters/0/lessons")).remove(1);
        api.error(INSTRUCTOR, putStructure(page, delete), "LEARNING-CONFLICT");
        api.ok(ADMIN, putLesson(page, 0, 1, text("Vừa viết thêm")));
        api.error(INSTRUCTOR, putStructure(page, delete.andThen(naming(page))), "LEARNING-CONFLICT");

        JsonNode seen = latest(page);
        JsonNode saved = api.ok(INSTRUCTOR, putStructure(seen, delete.andThen(naming(seen))));

        assertThat(saved.at("/chapters/0/lessons").findValuesAsText("lessonId")).doesNotContain(Long.toString(deleted));
        assertThat(jdbc.queryForObject("select count(*) from learning_hub.course_lessons where lesson_id = ?",
            Integer.class, deleted)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from learning_hub.lesson_blocks where lesson_id = ?",
            Integer.class, deleted)).isZero();
    }

    private static Consumer<ObjectNode> naming(JsonNode page) {
        return body -> body.putArray("deletedLessons").addObject()
            .put("lessonId", lesson(page, 0, 1).path("id").asLong())
            .put("expectedVersion", lesson(page, 0, 1).path("rowVersion").asLong());
    }

    // ---- bài kiểm tra ----------------------------------------------------------------------------

    private int quizzes(JsonNode page) {
        return jdbc.queryForObject("select count(*) from learning_hub.quizzes where course_id = ?", Integer.class,
            courseId(page));
    }

    /** Bài thứ hai thành bài kiểm tra chưa có đề. */
    private JsonNode withQuizLesson() {
        JsonNode page = threeLessons();
        return api.ok(INSTRUCTOR, putLesson(page, 0, 1, lesson -> lesson.put("lessonType", "quiz")
            .putArray("blocks")));
    }

    @Test
    void theFinalExamIsSavedWhileAnotherPersonSavesALesson() throws Exception {
        JsonNode page = threeLessons();
        Map<String, Object> exam = exam(page, "FINAL_EXAM", null);

        assertThat(together(List.of(() -> answer(INSTRUCTOR, putExam(page, exam)),
            () -> answer(ADMIN, putLesson(page, 0, 0, text("Song song"))))))
            .containsExactly("CORE-SUCCESS", "CORE-SUCCESS");

        JsonNode after = latest(page);
        assertThat(after.path("finalQuizId").asLong()).isPositive();
        assertThat(after.at("/chapters/0/lessons/0/blocks/0/block/body").asText()).isEqualTo("Song song");
        // Trang chưa thấy bài thi mới không được lưu cấu trúc đè lên nó, cũng không tạo thêm bài thi thứ hai.
        api.error(ADMIN, putStructure(page, body -> { }), "LEARNING-CONFLICT");
        api.error(ADMIN, putExam(page, exam), "LEARNING-CONFLICT");
        assertThat(quizzes(page)).isEqualTo(1);
    }

    @Test
    void aQuizMadeInsideALessonGoesToThatLessonAlsoAfterItMoved() {
        JsonNode page = withQuizLesson();
        long target = lesson(page, 0, 1).path("id").asLong();
        api.ok(ADMIN, putStructure(page, CourseDraftPartsIT::moveFirstLessonLast));

        JsonNode saved = api.ok(INSTRUCTOR, putExam(page, exam(page, "PRACTICE", target)));

        assertThat(lesson(saved, 0, 0).path("id").asLong()).isEqualTo(target);
        assertThat(lesson(saved, 0, 0).path("quizId").asLong()).isPositive();
        assertThat(lesson(saved, 0, 1).path("quizId").isNull()).isTrue();
    }

    @Test
    void anExamThatCannotBeAttachedLeavesNoQuizBehind() {
        JsonNode page = withQuizLesson();
        long content = lesson(page, 0, 0).path("id").asLong();

        api.error(INSTRUCTOR, putExam(page, exam(page, "PRACTICE", content)), "CORE-VALIDATION_FAILED");
        api.error(INSTRUCTOR, putExam(page, exam(page, "PRACTICE", 999_999_999L)), "LEARNING-NOT_FOUND");

        assertThat(quizzes(page)).isZero();
    }

    @Test
    void theFinalExamIsPublishedWithTheCourseOrNotAtAll() {
        JsonNode page = threeLessons();
        JsonNode saved = api.ok(INSTRUCTOR, putExam(page, exam(page, "FINAL_EXAM", null)));
        long quizId = saved.path("finalQuizId").asLong();
        JsonNode emptied = api.ok(INSTRUCTOR, putLesson(saved, 0, 0, lesson -> lesson.putArray("blocks")));
        api.error(INSTRUCTOR, api.post(Map.of("expectedVersion", emptied.at("/revision/rowVersion").asLong()),
            REVISION + "/publish", courseId(page), revisionId(page)), "LEARNING-NOT_PUBLISHABLE");
        assertThat(quizStatus(quizId)).isEqualTo("DRAFT");

        publish(api.ok(INSTRUCTOR, putLesson(emptied, 0, 0, lesson -> lesson.set("blocks",
            lessonLike(lessonInput(page.at("/chapters/0/lessons/0")), "Bài 1", 300).path("blocks")))));

        assertThat(quizStatus(quizId)).isEqualTo("PUBLISHED");
    }

    @Test
    void aFinalExamThatCannotBePublishedIsNamedAsTheReason() {
        JsonNode page = threeLessons();
        JsonNode saved = api.ok(INSTRUCTOR, putExam(page, exam(page, "FINAL_EXAM", null)));
        jdbc.update("update learning_hub.quizzes set close_at = now() - interval '1 day' where quiz_id = ?",
            saved.path("finalQuizId").asLong());

        JsonNode refused = api.error(INSTRUCTOR, api.post(Map.of("expectedVersion",
            saved.at("/revision/rowVersion").asLong()), REVISION + "/publish", courseId(page), revisionId(page)),
            "LEARNING-FINAL_EXAM_UNPUBLISHED");

        assertThat(refused.at("/errors/0/field").asText()).isEqualTo("finalQuizId");
    }

    private String quizStatus(long quizId) {
        return jdbc.queryForObject("select status from learning_hub.quizzes where quiz_id = ?", String.class, quizId);
    }
}
