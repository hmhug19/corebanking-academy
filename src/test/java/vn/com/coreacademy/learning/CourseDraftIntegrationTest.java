package vn.com.coreacademy.learning;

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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;

import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.quizBody;

/** Phần dựng chung cho các test lưu bản nháp: mở nháp, dựng payload như trình soạn của FE, lưu và đọc lại. */
public abstract class CourseDraftIntegrationTest extends AssessmentIntegrationTest {
    protected static final String DRAFT = "/api/v1/courses/{c}/draft";
    protected static final String REVISION = "/api/v1/courses/{c}/revisions/{r}";
    protected static final String LESSON = REVISION + "/lessons/{l}";
    protected static final String STRUCTURE = REVISION + "/structure";
    protected static final String EXAM = REVISION + "/exam";

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected ObjectMapper json;

    @Autowired
    protected JdbcTemplate jdbc;

    protected ApiClient api;
    protected AssessmentFixtures fixtures;

    @BeforeAll
    void setUpDrafts() {
        api = new ApiClient(mvc, json);
        fixtures = new AssessmentFixtures(api, jdbc);
    }

    // ---- lưu và đọc cây --------------------------------------------------------------------------

    protected JsonNode openDraft(Course course) {
        return api.ok(INSTRUCTOR, api.post(Map.of(), DRAFT, course.id()));
    }

    /** Nháp hai chương, ba bài do INSTRUCTOR lưu; bài thứ hai dài 90 giây. */
    protected JsonNode threeLessons() {
        JsonNode draft = openDraft(fixtures.course());
        return save(INSTRUCTOR, draft, body -> {
            ArrayNode chapters = (ArrayNode) body.path("chapters");
            ArrayNode first = (ArrayNode) chapters.path(0).path("lessons");
            first.add(lessonLike(first.path(0), "Bài 2", 90));
            ObjectNode second = chapters.addObject().put("title", "Chương 2");
            second.putArray("lessons").add(lessonLike(first.path(0), "Bài 3", 300));
        });
    }

    protected static ObjectNode lessonLike(JsonNode lesson, String title, int seconds) {
        ObjectNode copy = lesson.deepCopy();
        copy.remove("lessonId");
        copy.path("blocks").forEach(block -> ((ObjectNode) block).remove("blockId"));
        return copy.put("title", title).put("estimatedDurationSeconds", seconds);
    }

    /** Payload PUT dựng lại từ cây server trả về, như trình soạn của FE. */
    protected ObjectNode body(JsonNode detail) {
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

    protected ObjectNode lessonInput(JsonNode detail) {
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

    protected JsonNode save(String user, JsonNode detail, Consumer<ObjectNode> change) {
        return api.ok(user, put(detail, change));
    }

    protected MockHttpServletRequestBuilder put(JsonNode detail, Consumer<ObjectNode> change) {
        ObjectNode body = body(detail);
        change.accept(body);
        return api.put(body, REVISION, detail.path("course").path("id").asLong(),
            detail.path("revision").path("id").asLong());
    }

    protected void publish(JsonNode detail) {
        api.ok(INSTRUCTOR, api.post(Map.of("expectedVersion", detail.path("revision").path("rowVersion").asLong()),
            REVISION + "/publish", detail.path("course").path("id").asLong(),
            detail.path("revision").path("id").asLong()));
    }

    // ---- lưu từng phần ---------------------------------------------------------------------------

    protected static long courseId(JsonNode detail) {
        return detail.at("/course/id").asLong();
    }

    protected static long revisionId(JsonNode detail) {
        return detail.at("/revision/id").asLong();
    }

    protected JsonNode latest(JsonNode detail) {
        return api.ok(INSTRUCTOR, ApiClient.get("/api/v1/courses/{c}", courseId(detail)));
    }

    protected MockHttpServletRequestBuilder putLesson(JsonNode page, int chapter, int lesson,
                                                    Consumer<ObjectNode> change) {
        return api.put(lessonBody(page, chapter, lesson, change), LESSON, courseId(page), revisionId(page),
            lesson(page, chapter, lesson).path("id").asLong());
    }

    protected ObjectNode lessonBody(JsonNode page, int chapter, int lesson, Consumer<ObjectNode> change) {
        JsonNode row = page.at("/chapters/" + chapter + "/lessons/" + lesson);
        ObjectNode input = lessonInput(row);
        change.accept(input);
        ObjectNode body = json.createObjectNode().put("expectedVersion", row.at("/lesson/rowVersion").asLong());
        body.set("lesson", input);
        return body;
    }

    protected static Consumer<ObjectNode> text(String value) {
        return lesson -> ((ObjectNode) lesson.at("/blocks/0")).put("body", value);
    }

    protected MockHttpServletRequestBuilder putStructure(JsonNode page, Consumer<ObjectNode> change) {
        ObjectNode body = body(page);
        body.remove("expectedVersion");
        body.put("expectedStructureVersion", page.at("/revision/structureVersion").asLong());
        body.set("finalQuizId", page.path("finalQuizId"));
        for (JsonNode chapter : body.path("chapters")) {
            chapter.path("lessons").forEach(lesson -> ((ObjectNode) lesson).retain("lessonId"));
        }
        change.accept(body);
        return api.put(body, STRUCTURE, courseId(page), revisionId(page));
    }

    protected Map<String, Object> exam(JsonNode page, String type, Long lessonId) {
        long competency = fixtures.competency();
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            items.add(Map.of("questionId", fixtures.question(courseId(page), competency, "SINGLE", 0), "sortNo", i));
        }
        Map<String, Object> quiz = quizBody(courseId(page));
        quiz.put("quizType", type);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("lessonId", lessonId);
        body.put("quiz", quiz);
        body.put("pool", Map.of("items", items));
        return body;
    }

    protected MockHttpServletRequestBuilder putExam(JsonNode page, Object body) {
        return api.put(body, EXAM, courseId(page), revisionId(page));
    }

    protected static JsonNode lesson(JsonNode detail, int chapter, int lesson) {
        return detail.path("chapters").path(chapter).path("lessons").path(lesson).path("lesson");
    }

    protected static List<Long> ids(JsonNode detail) {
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
    protected Map<String, Object> edits(JsonNode detail) {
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

    protected String fullName(String user) {
        return jdbc.queryForObject("select full_name from learning_hub.users where user_id = ?", String.class, user);
    }
}
