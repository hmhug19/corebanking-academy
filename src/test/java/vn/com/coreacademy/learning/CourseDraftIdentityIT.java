package vn.com.coreacademy.learning;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.security.SecurityConstants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;

/** Lưu bản nháp giữ định danh của chương, bài, khối, nên XP, liên kết Community và "Sửa lần cuối bởi" theo đúng bài. */
class CourseDraftIdentityIT extends AssessmentIntegrationTest {
    private static final String DRAFT = "/api/v1/courses/{c}/draft";
    private static final String REVISION = "/api/v1/courses/{c}/revisions/{r}";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    private ApiClient api;
    private AssessmentFixtures fixtures;

    @BeforeAll
    void setUp() {
        api = new ApiClient(mvc, json);
        fixtures = new AssessmentFixtures(api, jdbc);
    }

    // ---- lưu và đọc cây --------------------------------------------------------------------------

    private JsonNode openDraft(Course course) {
        return api.ok(INSTRUCTOR, api.post(Map.of(), DRAFT, course.id()));
    }

    /** Nháp hai chương, ba bài do INSTRUCTOR lưu; bài thứ hai dài 90 giây. */
    private JsonNode threeLessons() {
        JsonNode draft = openDraft(fixtures.course());
        return save(INSTRUCTOR, draft, body -> {
            ArrayNode chapters = (ArrayNode) body.path("chapters");
            ArrayNode first = (ArrayNode) chapters.path(0).path("lessons");
            first.add(lessonLike(first.path(0), "Bài 2", 90));
            ObjectNode second = chapters.addObject().put("title", "Chương 2");
            second.putArray("lessons").add(lessonLike(first.path(0), "Bài 3", 300));
        });
    }

    private static ObjectNode lessonLike(JsonNode lesson, String title, int seconds) {
        ObjectNode copy = lesson.deepCopy();
        copy.remove("lessonId");
        copy.path("blocks").forEach(block -> ((ObjectNode) block).remove("blockId"));
        return copy.put("title", title).put("estimatedDurationSeconds", seconds);
    }

    /** Payload PUT dựng lại từ cây server trả về, như trình soạn của FE. */
    private ObjectNode body(JsonNode detail) {
        JsonNode revision = detail.path("revision");
        ObjectNode body = json.createObjectNode();
        body.put("expectedVersion", revision.path("rowVersion").asLong());
        for (String field : List.of("programId", "moduleId", "title", "summary", "level", "defaultRequirement")) {
            body.set(field, revision.path(field));
        }
        ArrayNode objectives = body.putArray("objectives");
        detail.path("objectives").forEach(row -> objectives.add(row.path("description").asText()));
        body.put("rewardPoints", detail.path("completionRule").path("rewardPoints").asInt());
        ArrayNode chapters = body.putArray("chapters");
        for (JsonNode chapter : detail.path("chapters")) {
            ObjectNode row = chapters.addObject().put("chapterId", chapter.path("chapter").path("id").asLong())
                .put("title", chapter.path("chapter").path("title").asText());
            ArrayNode lessons = row.putArray("lessons");
            chapter.path("lessons").forEach(lesson -> lessons.add(lessonInput(lesson)));
        }
        return body;
    }

    private ObjectNode lessonInput(JsonNode detail) {
        JsonNode lesson = detail.path("lesson");
        ObjectNode input = json.createObjectNode().put("lessonId", lesson.path("id").asLong());
        for (String field : List.of("title", "lessonType", "estimatedDurationSeconds", "isRequired", "quizId")) {
            input.set(field, lesson.path(field));
        }
        ArrayNode blocks = input.putArray("blocks");
        for (JsonNode row : detail.path("blocks")) {
            JsonNode block = row.path("block");
            ObjectNode item = blocks.addObject().put("blockId", block.path("id").asLong());
            for (String field : List.of("blockType", "title", "body", "bodyFormat", "completionMode",
                "completionThreshold", "isRequired", "allowSeeking", "flow", "roleplay", "videoChapters",
                "transcript")) {
                item.set(field, block.path(field));
            }
            item.putArray("assets");
            ArrayNode steps = item.putArray("steps");
            row.path("steps").forEach(step -> steps.addObject().put("title", step.path("title").asText())
                .set("description", step.path("description")));
        }
        return input;
    }

    private JsonNode save(String user, JsonNode detail, Consumer<ObjectNode> change) {
        return api.ok(user, put(detail, change));
    }

    private MockHttpServletRequestBuilder put(JsonNode detail, Consumer<ObjectNode> change) {
        ObjectNode body = body(detail);
        change.accept(body);
        return api.put(body, REVISION, detail.path("course").path("id").asLong(),
            detail.path("revision").path("id").asLong());
    }

    private void publish(JsonNode detail) {
        api.ok(INSTRUCTOR, api.post(Map.of("expectedVersion", detail.path("revision").path("rowVersion").asLong()),
            REVISION + "/publish", detail.path("course").path("id").asLong(),
            detail.path("revision").path("id").asLong()));
    }

    private static JsonNode lesson(JsonNode detail, int chapter, int lesson) {
        return detail.path("chapters").path(chapter).path("lessons").path(lesson).path("lesson");
    }

    private static List<Long> ids(JsonNode detail) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode chapter : detail.path("chapters")) {
            ids.add(chapter.path("chapter").path("id").asLong());
            for (JsonNode lesson : chapter.path("lessons")) {
                ids.add(lesson.path("lesson").path("id").asLong());
                lesson.path("blocks").forEach(block -> ids.add(block.path("block").path("id").asLong()));
            }
        }
        return ids;
    }

    /** Người sửa, lúc sửa và version của mọi chương, bài, khối theo ID. */
    private Map<String, Object> edits(JsonNode detail) {
        long revision = detail.path("revision").path("id").asLong();
        Map<String, Object> result = new LinkedHashMap<>();
        jdbc.queryForList("""
            select 'chapter' kind, chapter_id id, updated_by, update_time, row_version
            from learning_hub.course_chapters where revision_id = ?
            union all
            select 'lesson', l.lesson_id, l.updated_by, l.update_time, l.row_version
            from learning_hub.course_lessons l join learning_hub.course_chapters c using (chapter_id)
            where c.revision_id = ?
            union all
            select 'block', b.block_id, b.updated_by, b.update_time, b.row_version
            from learning_hub.lesson_blocks b join learning_hub.course_lessons l using (lesson_id)
            join learning_hub.course_chapters c using (chapter_id) where c.revision_id = ?
            order by 1, 2
            """, revision, revision, revision).forEach(row -> result.put(row.get("kind") + ":" + row.get("id"),
                List.of(row.get("updated_by"), row.get("update_time"), row.get("row_version"))));
        return result;
    }

    // ---- điểm XP qua phiên bản -------------------------------------------------------------------

    private void complete(long courseId, long revisionId) {
        long enrollment = jdbc.queryForObject("""
            select enrollment_id from learning_hub.course_enrollments
            where course_id = ? and revision_id = ? and user_id = ? order by cycle_no desc limit 1
            """, Long.class, courseId, revisionId, LEARNER);
        long block = jdbc.queryForObject("""
            select b.block_id from learning_hub.lesson_blocks b join learning_hub.course_lessons l using (lesson_id)
            join learning_hub.course_chapters c using (chapter_id) where c.revision_id = ?
            """, Long.class, revisionId);
        JsonNode session = learningCall(api.post(Map.of("enrollmentId", enrollment, "blockId", block, "takeover", true),
            "/api/v1/me/learning/sessions"));
        learningCall(api.put(Map.of("sessionId", session.path("sessionId").asText(),
            "sessionFence", session.path("sessionFence").asLong(), "expectedVersion",
            session.path("expectedVersion").asLong(), "sequence", session.path("lastAcceptedSequence").asLong() + 1,
            "eventType", "CLOSE", "complete", true),
            "/api/v1/me/learning/enrollments/{e}/blocks/{b}/progress", enrollment, block));
    }

    private JsonNode learningCall(MockHttpServletRequestBuilder request) {
        var response = api.raw(null, request.with(jwt().jwt(token -> token.subject(LEARNER)
            .claim(SecurityConstants.AUTH_VERSION_CLAIM, 0L))));
        try {
            JsonNode body = json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
            assertThat(body.path("status").asText()).as(body.toPrettyString()).isEqualTo("SUCCESS");
            return body.path("data");
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private long lessonXpRows() {
        return jdbc.queryForObject("""
            select count(*) from learning_hub.xp_ledger where user_id = ? and source_kind = 'LESSON'
            """, Long.class, LEARNER);
    }

    @Test
    void aLessonDoneInAnEarlierVersionEarnsNoSecondXpAfterTheDraftWasSaved() {
        Course course = fixtures.course(LEARNER);
        long before = lessonXpRows();
        complete(course.id(), course.revisionId());
        assertThat(lessonXpRows()).isEqualTo(before + 1);

        JsonNode saved = save(INSTRUCTOR, openDraft(course), body -> body.put("title", "Tên mới"));
        publish(saved);
        long next = saved.path("revision").path("id").asLong();
        fixtures.assign(course.id(), next, LEARNER);
        complete(course.id(), next);

        assertThat(lessonXpRows()).isEqualTo(before + 1);
        assertThat(lesson(saved, 0, 0).path("sourceLessonId").asLong()).isEqualTo(course.lessonId());
    }

    // ---- định danh và người sửa ------------------------------------------------------------------

    @Test
    void savingWithoutChangesKeepsEveryIdAndEveryLastEdit() {
        JsonNode draft = threeLessons();
        Map<String, Object> before = edits(draft);

        JsonNode saved = save(ADMIN, draft, body -> { });

        assertThat(ids(saved)).isEqualTo(ids(draft));
        assertThat(edits(saved)).isEqualTo(before);
        assertThat(saved.path("revision").path("rowVersion").asLong())
            .isGreaterThan(draft.path("revision").path("rowVersion").asLong());
    }

    @Test
    void everyKindOfBlockIsRecognisedAsUnchanged() {
        JsonNode draft = save(INSTRUCTOR, threeLessons(), body -> {
            ArrayNode blocks = (ArrayNode) body.at("/chapters/0/lessons/0/blocks");
            addBlock(blocks, "text", "manual").put("bodyFormat", "html").put("body",
                "<h2>Bảng</h2><table><tbody><tr><td colspan=\"2\">A &amp; B</td></tr></tbody></table>"
                    + "<p onclick=\"x()\">Dòng<br>hai</p>");
            addBlock(blocks, "process", "manual").putArray("steps").addObject().put("title", "Bước 1")
                .putNull("description");
            addBlock(blocks, "flow", "manual").<ObjectNode>set("flow", json.valueToTree(RoleplayFixtures.flow()))
                .set("roleplay", json.valueToTree(RoleplayFixtures.roleplay(AssessmentFixtures.unique("kb"))));
            addBlock(blocks, "video", "video_coverage").put("completionThreshold", 80).put("allowSeeking", true)
                .putArray("transcript").addObject().put("startSeconds", 1.50).put("text", "Xin chào");
        });
        Map<String, Object> before = edits(draft);

        assertThat(edits(save(ADMIN, draft, body -> { }))).isEqualTo(before);
        // Trình soạn bỏ các trường trống và khoảng trắng hai đầu khi gửi lại.
        assertThat(edits(save(ADMIN, api.ok(ADMIN, ApiClient.get("/api/v1/courses/{c}",
            draft.path("course").path("id").asLong())), body -> {
                ((ObjectNode) body.at("/chapters/0/lessons/0/blocks/2/steps/0")).remove("description");
                ((ObjectNode) body.at("/chapters/0/lessons/0/blocks/3")).remove(List.of("body", "bodyFormat"));
            }))).isEqualTo(before);
    }

    private static ObjectNode addBlock(ArrayNode blocks, String type, String completion) {
        ObjectNode block = blocks.addObject().put("blockType", type).put("title", "Khối " + type)
            .put("completionMode", completion).put("isRequired", true);
        block.putArray("assets");
        block.putArray("steps");
        return block;
    }

    @Test
    void changingOnlyABlockMarksOnlyItsLesson() {
        JsonNode draft = threeLessons();
        Map<String, Object> before = edits(draft);
        long edited = lesson(draft, 0, 1).path("id").asLong();

        JsonNode saved = save(ADMIN, draft, body -> ((ObjectNode) body.at("/chapters/0/lessons/1/blocks/0"))
            .put("body", "Nội dung quản trị sửa."));

        Map<String, Object> after = edits(saved);
        assertThat(ids(saved)).isEqualTo(ids(draft));
        assertThat(after.get("lesson:" + edited)).isNotEqualTo(before.get("lesson:" + edited));
        long block = saved.at("/chapters/0/lessons/1/blocks/0/block/id").asLong();
        after.keySet().removeAll(List.of("lesson:" + edited, "block:" + block));
        before.keySet().removeAll(List.of("lesson:" + edited, "block:" + block));
        assertThat(after).isEqualTo(before);
        assertThat(lesson(saved, 0, 1).path("lastEditedBy").asText()).isEqualTo(fullName(ADMIN));
        assertThat(lesson(saved, 1, 0).path("lastEditedBy").asText()).isEqualTo(fullName(INSTRUCTOR));
    }

    @Test
    void aSecondEditOfABlockByTheSamePersonStillMovesTheLessonsVersion() {
        JsonNode draft = threeLessons();
        JsonNode saved = save(INSTRUCTOR, draft, body -> ((ObjectNode) body.at("/chapters/0/lessons/0/blocks/0"))
            .put("body", "Sửa lần nữa."));

        assertThat(lesson(saved, 0, 0).path("rowVersion").asLong())
            .isGreaterThan(lesson(draft, 0, 0).path("rowVersion").asLong());
        assertThat(lesson(saved, 0, 0).path("updateTime").asText())
            .isGreaterThan(lesson(draft, 0, 0).path("updateTime").asText());
    }

    @Test
    void aLessonCopiedFromThePublishedVersionHasNoEditorUntilSomebodyChangesIt() {
        JsonNode draft = openDraft(fixtures.course());
        assertThat(lesson(draft, 0, 0).path("lastEditedBy").isNull()).isTrue();

        JsonNode saved = save(ADMIN, draft, body -> ((ObjectNode) body.at("/chapters/0/lessons/0"))
            .put("title", "Tên khác"));

        assertThat(lesson(saved, 0, 0).path("lastEditedBy").asText()).isEqualTo(fullName(ADMIN));
    }

    @Test
    void movingALessonToAnotherChapterKeepsItsIdOriginAndLastEdit() {
        JsonNode draft = threeLessons();
        Map<String, Object> before = edits(draft);
        long moved = lesson(draft, 0, 0).path("id").asLong();

        JsonNode saved = save(ADMIN, draft, body -> {
            JsonNode taken = ((ArrayNode) body.at("/chapters/0/lessons")).remove(0);
            ((ArrayNode) body.at("/chapters/1/lessons")).insert(0, taken);
        });

        assertThat(lesson(saved, 1, 0).path("id").asLong()).isEqualTo(moved);
        assertThat(lesson(saved, 1, 0).path("sourceLessonId")).isEqualTo(lesson(draft, 0, 0).path("sourceLessonId"));
        assertThat(lesson(saved, 0, 0).path("title").asText()).isEqualTo("Bài 2");
        assertThat(edits(saved)).isEqualTo(before);
    }

    @Test
    void aMovedLessonSurvivesTheDeletionOfItsOldChapter() {
        JsonNode draft = threeLessons();
        long moved = lesson(draft, 1, 0).path("id").asLong();

        JsonNode saved = save(INSTRUCTOR, draft, body -> {
            JsonNode taken = ((ArrayNode) body.at("/chapters/1/lessons")).remove(0);
            ((ArrayNode) body.at("/chapters/0/lessons")).add(taken);
            ((ArrayNode) body.path("chapters")).remove(1);
        });

        assertThat(saved.path("chapters")).hasSize(1);
        assertThat(lesson(saved, 0, 2).path("id").asLong()).isEqualTo(moved);
    }

    // ---- ID sai, payload không có ID -------------------------------------------------------------

    @Test
    void anIdOfAnotherDraftOrOneSentTwiceIsRefusedAndNothingChanges() {
        JsonNode draft = threeLessons();
        JsonNode other = threeLessons();
        Map<String, Object> before = edits(draft);
        List<Consumer<ObjectNode>> wrong = List.of(
            body -> ((ObjectNode) body.at("/chapters/0")).set("chapterId", other.at("/chapters/0/chapter/id")),
            body -> ((ObjectNode) body.at("/chapters/0/lessons/0")).set("lessonId", lesson(other, 0, 0).path("id")),
            body -> ((ObjectNode) body.at("/chapters/0/lessons/0/blocks/0"))
                .set("blockId", other.at("/chapters/0/lessons/0/blocks/0/block/id")),
            body -> ((ObjectNode) body.at("/chapters/1")).set("chapterId", body.at("/chapters/0/chapterId")),
            body -> ((ObjectNode) body.at("/chapters/1/lessons/0")).set("lessonId",
                body.at("/chapters/0/lessons/0/lessonId")),
            body -> ((ObjectNode) body.at("/chapters/1/lessons/0/blocks/0")).set("blockId",
                body.at("/chapters/0/lessons/0/blocks/0/blockId")));

        for (Consumer<ObjectNode> change : wrong) {
            api.error(INSTRUCTOR, put(draft, change.andThen(body -> body.put("title", "Không được lưu"))),
                "LEARNING-INVALID_REFERENCE");
        }

        assertThat(edits(draft)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select title from learning_hub.course_revisions where revision_id = ?",
            String.class, draft.path("revision").path("id").asLong())).isNotEqualTo("Không được lưu");
    }

    @Test
    void aPageThatSendsNoIdsReplacesTheTreeAsBefore() {
        JsonNode draft = threeLessons();
        Map<String, Object> before = edits(draft);

        JsonNode saved = save(INSTRUCTOR, draft, CourseDraftIdentityIT::withoutIds);

        assertThat(edits(saved).keySet()).doesNotContainAnyElementsOf(before.keySet()).hasSameSizeAs(before.keySet());
        assertThat(lesson(saved, 0, 1).path("title").asText()).isEqualTo("Bài 2");
        publish(saved);
    }

    private static void withoutIds(ObjectNode body) {
        for (JsonNode chapter : body.path("chapters")) {
            ((ObjectNode) chapter).remove("chapterId");
            for (JsonNode lesson : chapter.path("lessons")) {
                ((ObjectNode) lesson).remove("lessonId");
                lesson.path("blocks").forEach(block -> ((ObjectNode) block).remove("blockId"));
            }
        }
    }

    // ---- liên kết Community ----------------------------------------------------------------------

    private void link(JsonNode draft, Long lessonId) {
        jdbc.update("""
            insert into learning_hub.community_learning_links
                (course_revision_id, lesson_id, content_revision_id, sort_no, status, created_by, updated_by)
            values (?, ?, 999999999, 0, 'active', ?, ?)
            """, draft.path("revision").path("id").asLong(), lessonId, INSTRUCTOR, INSTRUCTOR);
    }

    private List<Long> linkedLessons(JsonNode draft) {
        return jdbc.queryForList("select lesson_id from learning_hub.community_learning_links "
            + "where course_revision_id = ? order by learning_link_id", Long.class,
            draft.path("revision").path("id").asLong());
    }

    @Test
    void communityLinksStayOnTheirLessonAndGoOnlyWithADeletedOne() {
        JsonNode draft = threeLessons();
        long kept = lesson(draft, 0, 0).path("id").asLong();
        long deleted = lesson(draft, 0, 1).path("id").asLong();
        link(draft, kept);
        link(draft, deleted);
        link(draft, null);

        JsonNode saved = save(INSTRUCTOR, draft, body -> body.put("title", "Đổi tên khóa"));
        assertThat(linkedLessons(saved)).containsExactly(kept, deleted, null);

        JsonNode smaller = save(INSTRUCTOR, saved, body -> ((ArrayNode) body.at("/chapters/0/lessons")).remove(1));
        assertThat(linkedLessons(smaller)).containsExactly(kept, null);
    }

    @Test
    void aCourseWhoseLinkedLessonWasDeletedCanBePublished() {
        JsonNode draft = threeLessons();
        link(draft, lesson(draft, 0, 1).path("id").asLong());

        publish(save(INSTRUCTOR, draft, body -> ((ArrayNode) body.at("/chapters/0/lessons")).remove(1)));
    }

    // ---- bài do việc tạo bằng AI cũ viết ---------------------------------------------------------

    @Test
    void theAiOwnershipOfALessonFollowsItWhenItMoves() {
        JsonNode draft = threeLessons();
        long written = lesson(draft, 0, 0).path("id").asLong();
        long pending = lesson(draft, 0, 1).path("id").asLong();
        jdbc.update("update learning_hub.course_lessons set ai_state = 'written' where lesson_id = ?", written);
        jdbc.update("update learning_hub.course_lessons set ai_state = 'user_edited' where lesson_id = ?", pending);

        JsonNode saved = save(INSTRUCTOR, draft, body -> {
            ArrayNode lessons = (ArrayNode) body.at("/chapters/0/lessons");
            lessons.add(lessons.remove(0));
        });

        assertThat(lesson(saved, 0, 0).path("aiState").asText()).isEqualTo("user_edited");
        assertThat(lesson(saved, 0, 1).path("id").asLong()).isEqualTo(written);
        assertThat(lesson(saved, 0, 1).path("aiState").asText()).isEqualTo("written");
    }

    private String fullName(String user) {
        return jdbc.queryForObject("select full_name from learning_hub.users where user_id = ?", String.class, user);
    }
}
