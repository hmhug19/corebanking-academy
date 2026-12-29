package vn.com.coreacademy.assistant;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;
import vn.com.coreacademy.assistant.drafting.CourseDraftingService;
import vn.com.coreacademy.assistant.drafting.DraftingPublishCheck;
import vn.com.coreacademy.assistant.drafting.DraftingTargets;
import vn.com.coreacademy.assistant.drafting.ExternalDrafting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;

/**
 * The author's side of a session a Trợ lý ngoài drives: confirming each step, asking again and stopping. Proposals go
 * through {@link ExternalDrafting}; the MCP endpoint itself is covered by the tests of {@code external}.
 */
class CourseDraftingIT extends AssessmentIntegrationTest {
    private static final String SESSIONS = "/api/v1/assistant/drafting-sessions";
    private static final String OUTLINE = """
        {"chapters":[{"title":"Chuẩn bị","lessons":[
          {"title":"Điều kiện mở tài khoản","description":"Ai được mở tài khoản.","section":"Điều kiện"},
          {"title":"Hồ sơ","description":"Giấy tờ khách hàng nộp.","section":"Hồ sơ và giấy tờ"}]}]}
        """;
    private static final String BASICS = """
        {"title":"Mở tài khoản","summary":"Quy trình.","objectives":["Thực hiện được"],"level":"basic",
         "defaultRequirement":"mandatory","unsure":["programId","moduleId"]}
        """;
    private static final String RULES = """
        {"rewardPoints":30,"competencyId":null,"questions":[
          {"type":"SINGLE","content":"Ai được mở tài khoản?","explanation":"Theo điều kiện.","difficulty":"EASY",
           "options":[{"content":"Cá nhân đủ 15 tuổi","correct":true},{"content":"Ai cũng được","correct":false}],
           "section":"Điều kiện"},
          {"type":"SINGLE","content":"Giấy tờ nào bắt buộc?","difficulty":"MEDIUM",
           "options":[{"content":"Căn cước","correct":true},{"content":"Sổ đỏ","correct":false}],
           "section":"Hồ sơ và giấy tờ"},
          {"type":"MULTIPLE","content":"Hồ sơ gồm?","difficulty":"HARD",
           "options":[{"content":"Giấy đề nghị","correct":true},{"content":"Căn cước","correct":true},
                      {"content":"Sổ hộ khẩu","correct":false}],
           "section":"Hồ sơ và giấy tờ"}]}
        """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CourseDraftingService sessions;
    @Autowired
    private ExternalDrafting external;
    @Autowired
    private DraftingPublishCheck publishCheck;
    @Autowired
    private DraftingTargets targets;

    private ApiClient api;
    private long ownOrg;
    private long competency;
    private long ownProgramme;

    @BeforeAll
    void setUp() {
        api = new ApiClient(mvc, json);
        AssessmentFixtures fixtures = new AssessmentFixtures(api, jdbc);
        long fixtureRevision = fixtures.course().revisionId();
        ownProgramme = jdbc.queryForObject("SELECT program_id FROM learning_hub.course_revisions WHERE revision_id = ?",
            Long.class, fixtureRevision);
        competency = fixtures.competency();
        ownOrg = fixtures.orgId();
    }

    @BeforeEach
    @AfterAll
    void clear() {
        // Steps have no foreign key to their session (guideline §13.2): they go with it here.
        jdbc.update("DELETE FROM learning_hub.course_drafting_steps");
        jdbc.update("DELETE FROM learning_hub.course_drafting_sessions");
    }

    /** Runs as the signed-in user, as the MCP endpoint does with the connection's user. */
    private static <T> T as(String userId, Supplier<T> work) {
        Jwt jwt = Jwt.withTokenValue("it").header("alg", "none").subject(userId).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
        try {
            return work.get();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private long start(String userId) {
        return as(userId, () -> sessions.startExternal("quy-trinh.md", 3)).id();
    }

    private long start() {
        return start(INSTRUCTOR);
    }

    /** The Trợ lý ngoài proposes the oldest waiting step; false when no step waits. */
    private boolean proposeNext() {
        List<Map<String, Object>> waiting = jdbc.queryForList("""
            SELECT s.session_id, s.owner_user_id, p.step_no
              FROM learning_hub.course_drafting_sessions s
              JOIN learning_hub.course_drafting_steps p ON p.session_id = s.session_id
             WHERE s.status = 'active' AND p.state = 'proposing' ORDER BY p.step_id LIMIT 1
            """);
        if (waiting.isEmpty()) {
            return false;
        }
        Map<String, Object> step = waiting.get(0);
        int number = ((Number) step.get("step_no")).intValue();
        String proposal = switch (number) {
            case 1 -> BASICS;
            case 2 -> OUTLINE;
            case 3 -> RULES;
            default -> "{\"targets\":[{\"key\":\"o" + ownOrg + "\"}]}";
        };
        as((String) step.get("owner_user_id"), () -> external.propose(((Number) step.get("session_id")).longValue(),
            number, tree(proposal)));

        return true;
    }

    private JsonNode tree(String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private MockHttpServletRequestBuilder session(long id) {
        return get(SESSIONS + "/{id}", id);
    }

    @Test
    void anInstructorWithoutTheAssistantFunctionIsRefused() {
        long created = start();
        // A temporary password empties the user's rights, AI_ASSISTANT included.
        jdbc.update("UPDATE learning_hub.users SET must_change_password = true WHERE user_id = ?", INSTRUCTOR);
        try {
            api.http(INSTRUCTOR, session(created), 403, "CORE-ACCESS_DENIED");
        } finally {
            jdbc.update("UPDATE learning_hub.users SET must_change_password = false WHERE user_id = ?", INSTRUCTOR);
        }
    }

    // ---- confirming step 1 (ticket 04) -------------------------------------------------------------------------------

    @Test
    void confirmingStepOneCreatesTheDraftOnceLinksItAndQueuesStepTwo() {
        long id = proposedSession();
        Map<String, Object> body = basics("AI-CONFIRM01");

        JsonNode confirmed = api.ok(INSTRUCTOR, confirm(id, 1, body));

        long courseId = confirmed.path("courseId").asLong();
        assertThat(courseId).isPositive();
        assertThat(confirmed.path("revisionId").asLong()).isPositive();
        assertThat(confirmed.path("currentStep").asInt()).isEqualTo(2);
        assertThat(confirmed.path("steps")).hasSize(2);
        assertThat(confirmed.path("steps").get(0).path("state").asText()).isEqualTo("confirmed");
        assertThat(confirmed.path("steps").get(1).path("step").asInt()).isEqualTo(2);
        assertThat(confirmed.path("steps").get(1).path("state").asText()).isEqualTo("proposing");
        assertThat(jdbc.queryForMap("""
            SELECT c.owner_org_id, c.owner_user_id, r.title, r.summary, r.ai_generated
              FROM learning_hub.courses c JOIN learning_hub.course_revisions r ON r.course_id = c.course_id
             WHERE c.course_id = ?
            """, courseId)).containsEntry("owner_org_id", ownOrg).containsEntry("owner_user_id", INSTRUCTOR)
            .containsEntry("title", "Mở tài khoản").containsEntry("summary", "Quy trình.")
            .containsEntry("ai_generated", false);

        // a second press creates nothing new
        JsonNode again = api.ok(INSTRUCTOR, confirm(id, 1, body));
        assertThat(again.path("courseId").asLong()).isEqualTo(courseId);
        assertThat(again.path("currentStep").asInt()).isEqualTo(2);
        assertThat(courses("AI-CONFIRM01")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_hub.course_drafting_steps WHERE session_id = ?",
            Integer.class, id)).isEqualTo(2);
    }

    @Test
    void theDraftsEditPageFindsItsSessionAgain() {
        long id = proposedSession();
        long courseId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-RESUME01"))).path("courseId").asLong();

        JsonNode resumed = api.ok(INSTRUCTOR, get(SESSIONS + "/course/{courseId}", courseId));

        assertThat(resumed.path("id").asLong()).isEqualTo(id);
        assertThat(resumed.path("currentStep").asInt()).isEqualTo(2);
        assertThat(resumed.path("steps").get(1).path("state").asText()).isEqualTo("proposing");
        // another author, or a course without a session, has none
        assertThat(api.ok(ADMIN, get(SESSIONS + "/course/{courseId}", courseId)).isNull()).isTrue();
        assertThat(api.ok(INSTRUCTOR, get(SESSIONS + "/course/{courseId}", courseId + 100_000)).isNull()).isTrue();
        api.http(LEARNER, get(SESSIONS + "/course/{courseId}", courseId), 403, "CORE-ACCESS_DENIED");
    }

    @Test
    void aTakenCodeReturnsTheFieldErrorAndTheSessionProposesANewCode() {
        long id = proposedSession();
        String taken = jdbc.queryForObject("SELECT min(code) FROM learning_hub.courses", String.class);
        int before = courses(taken);

        JsonNode refused = api.error(INSTRUCTOR, confirm(id, 1, basics(taken)), "LEARNING-DUPLICATE");

        assertThat(refused.path("errors").get(0).path("field").asText()).isEqualTo("course.code");
        assertThat(courses(taken)).isEqualTo(before);
        JsonNode view = api.ok(INSTRUCTOR, session(id));
        JsonNode step = view.path("steps").get(0);
        String proposed = step.path("proposal").path("code").asText();
        assertThat(view.path("courseId").isNull()).isTrue();
        assertThat(view.path("currentStep").asInt()).isEqualTo(1);
        assertThat(view.path("steps")).hasSize(1);
        assertThat(step.path("state").asText()).isEqualTo("proposed");
        assertThat(proposed).startsWith("AI-").isNotEqualTo("AI-TESTCODE").isNotEqualToIgnoringCase(taken);
        assertThat(step.path("proposal").path("title").asText()).isEqualTo("Mở tài khoản");
        assertThat(step.path("notes").toString()).contains(taken).contains(proposed);

        // the new code goes through
        assertThat(api.ok(INSTRUCTOR, confirm(id, 1, basics(proposed))).path("courseId").asLong()).isPositive();
    }

    @Test
    void stepOneCreatesTheCourseOnlyInTheSessionsOwnUnit() {
        long id = proposedSession();
        long otherOrg = ownOrg + 100_000;
        Map<String, Object> body = new HashMap<>(basics("AI-OWNER001"));
        @SuppressWarnings("unchecked")
        Map<String, Object> course = new HashMap<>((Map<String, Object>) body.get("course"));
        course.put("ownerOrgId", otherOrg);
        body.put("course", course);

        JsonNode refused = api.error(INSTRUCTOR, confirm(id, 1, body), "CORE-VALIDATION_FAILED");

        assertThat(refused.path("errors").get(0).path("field").asText()).isEqualTo("course.ownerOrgId");
        assertThat(refused.path("errors").get(0).path("code").asText()).isEqualTo("OWNER_MISMATCH");
        assertThat(courses("AI-OWNER001")).isZero();
        assertThat(api.ok(INSTRUCTOR, session(id)).path("courseId").isNull()).isTrue();
        // an admin, who may manage other units, is held to the session's unit as well
        long adminSession = start(ADMIN);
        proposeNext();
        api.error(ADMIN, confirm(adminSession, 1, body), "CORE-VALIDATION_FAILED");
        assertThat(courses("AI-OWNER001")).isZero();
    }

    @Test
    void aTakenCodeOnAStepFilledByHandStillGetsANewCode() {
        long id = start();
        api.ok(INSTRUCTOR, stop(id));
        String taken = jdbc.queryForObject("SELECT min(code) FROM learning_hub.courses", String.class);

        api.error(INSTRUCTOR, confirm(id, 1, basics(taken)), "LEARNING-DUPLICATE");

        JsonNode step = api.ok(INSTRUCTOR, session(id)).path("steps").get(0);
        assertThat(step.path("state").asText()).isEqualTo("manual");
        assertThat(step.path("proposal").path("code").asText()).startsWith("AI-").isNotEqualToIgnoringCase(taken);
        assertThat(step.path("notes").toString()).contains(taken);
        assertThat(api.ok(INSTRUCTOR, confirm(id, 1, basics(step.path("proposal").path("code").asText())))
            .path("courseId").asLong()).isPositive();
    }

    @Test
    void aStepIsConfirmedOnlyWhenItIsTheCurrentOneAndHasBeenProposed() {
        long id = start();

        JsonNode early = api.error(INSTRUCTOR, confirm(id, 1, basics("AI-EARLY001")), "CORE-VALIDATION_FAILED");
        assertThat(early.path("errors").get(0).path("field").asText()).isEqualTo("step");
        assertThat(early.path("errors").get(0).path("code").asText()).isEqualTo("INVALID_STATE");

        proposeNext();
        api.error(INSTRUCTOR, confirm(id, 2, Map.of()), "CORE-VALIDATION_FAILED");
        api.error(INSTRUCTOR, confirm(id, 5, basics("AI-EARLY002")), "CORE-VALIDATION_FAILED");
        assertThat(courses("AI-EARLY001") + courses("AI-EARLY002")).isZero();
        assertThat(api.ok(INSTRUCTOR, session(id)).path("courseId").isNull()).isTrue();
    }

    @Test
    void anInvalidBodyAnotherAuthorOrALearnerCreateNothing() {
        long id = proposedSession();
        int before = jdbc.queryForObject("SELECT count(*) FROM learning_hub.courses", Integer.class);

        JsonNode invalid = api.error(INSTRUCTOR, confirm(id, 1, Map.of("course", Map.of("ownerOrgId", ownOrg))),
            "CORE-VALIDATION_FAILED");
        assertThat(invalid.path("errors").toString()).contains("course.code");
        api.error(INSTRUCTOR, confirm(id, 1, Map.of()), "CORE-VALIDATION_FAILED");
        api.error(ADMIN, confirm(id, 1, basics("AI-FOREIGN1")), "CORE-RESOURCE_NOT_FOUND");
        api.http(LEARNER, confirm(id, 1, basics("AI-FOREIGN2")), 403, "CORE-ACCESS_DENIED");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_hub.courses", Integer.class)).isEqualTo(before);
    }

    // ---- step 2, the outline (ticket 05) -----------------------------------------------------------------------------

    @Test
    void confirmingStepTwoSavesEmptyLessonsMarksTheRevisionAndQueuesStepThree() {
        long id = proposedSession();
        JsonNode created = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-OUTLINE1")));
        long revisionId = created.path("revisionId").asLong();
        assertThat(proposeNext()).isTrue();
        JsonNode proposed = api.ok(INSTRUCTOR, session(id)).path("steps").get(1);
        assertThat(proposed.path("state").asText()).isEqualTo("proposed");
        assertThat(proposed.path("proposal").path("chapters").get(0).path("lessons").get(1).path("sourceSection")
            .asText()).isEqualTo("Hồ sơ và giấy tờ");

        // the page sends the outline as written, plus a lesson the author added: all of them without content
        JsonNode confirmed = api.ok(INSTRUCTOR, confirm(id, 2, outlineBody(revisionId,
            lesson("Điều kiện mở tài khoản", List.of()), lesson("Hồ sơ", List.of()),
            lesson("Bài tác giả thêm", List.of()))));

        assertThat(confirmed.path("currentStep").asInt()).isEqualTo(3);
        assertThat(confirmed.path("steps")).hasSize(3);
        JsonNode outline = confirmed.path("steps").get(1);
        assertThat(outline.path("state").asText()).isEqualTo("confirmed");
        assertThat(outline.path("proposal").has("lessonNotes")).isFalse();
        assertThat(confirmed.path("steps").get(2).path("step").asInt()).isEqualTo(3);
        assertThat(confirmed.path("steps").get(2).path("state").asText()).isEqualTo("proposing");
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM learning_hub.course_lessons l
              JOIN learning_hub.course_chapters c ON c.chapter_id = l.chapter_id WHERE c.revision_id = ?
            """, Integer.class, revisionId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM learning_hub.lesson_blocks b
              JOIN learning_hub.course_lessons l ON l.lesson_id = b.lesson_id
              JOIN learning_hub.course_chapters c ON c.chapter_id = l.chapter_id WHERE c.revision_id = ?
            """, Integer.class, revisionId)).isZero();
        assertThat(jdbc.queryForObject("SELECT ai_generated FROM learning_hub.course_revisions WHERE revision_id = ?",
            Boolean.class, revisionId)).isTrue();

        // each proposed lesson keeps its description and source on the session, by saved lesson id
        JsonNode notes = outline.path("lessonNotes");
        assertThat(notes).hasSize(2);
        long savedId = jdbc.queryForObject("""
            SELECT l.lesson_id FROM learning_hub.course_lessons l
              JOIN learning_hub.course_chapters c ON c.chapter_id = l.chapter_id
             WHERE c.revision_id = ? AND l.title = 'Hồ sơ'
            """, Long.class, revisionId);
        assertThat(notes.get(1).path("lessonId").asLong()).isEqualTo(savedId);
        assertThat(notes.get(1).path("description").asText()).isEqualTo("Giấy tờ khách hàng nộp.");
        assertThat(notes.get(1).path("sourceSection").asText()).isEqualTo("Hồ sơ và giấy tờ");
        assertThat(api.ok(INSTRUCTOR, session(id)).path("steps").get(1).path("lessonNotes")).isEqualTo(notes);

        // step 2 cannot be confirmed twice
        api.error(INSTRUCTOR, confirm(id, 2, outlineBody(revisionId)), "CORE-VALIDATION_FAILED");
    }

    @Test
    void lessonContentTheAuthorAlreadyWroteIsSavedWithTheOutline() {
        long id = proposedSession();
        long revisionId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-OUTLINE2"))).path("revisionId").asLong();
        proposeNext();
        Map<String, Object> block = new HashMap<>();
        block.put("blockType", "text");
        block.put("title", "Giới thiệu");
        block.put("body", "Nội dung.");
        block.put("bodyFormat", "markdown");
        block.put("completionMode", "manual");
        block.put("isRequired", true);
        block.put("assets", List.of());
        block.put("steps", List.of());

        // the page sends what it holds: a proposed lesson the author already wrote content for
        JsonNode confirmed = api.ok(INSTRUCTOR, confirm(id, 2, outlineBody(revisionId,
            lesson("Điều kiện mở tài khoản", List.of(block)), lesson("Hồ sơ", List.of()))));

        assertThat(confirmed.path("currentStep").asInt()).isEqualTo(3);
        assertThat(confirmed.path("steps").get(1).path("state").asText()).isEqualTo("confirmed");
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM learning_hub.lesson_blocks b
              JOIN learning_hub.course_lessons l ON l.lesson_id = b.lesson_id
              JOIN learning_hub.course_chapters c ON c.chapter_id = l.chapter_id WHERE c.revision_id = ?
            """, Integer.class, revisionId)).isEqualTo(1);
    }

    /** Phần cấu trúc của {@code draft}: trang từ bản này chỉ gửi vậy khi chốt bước, không gửi nội dung bài. */
    private Map<String, Object> structureOf(long courseId, Map<String, Object> draft) {
        JsonNode detail = api.ok(INSTRUCTOR, ApiClient.get("/api/v1/courses/{c}", courseId));
        Map<String, Object> structure = new HashMap<>(draft);
        structure.remove("expectedVersion");
        structure.put("expectedStructureVersion", detail.at("/revision/structureVersion").asLong());
        List<Map<String, Object>> chapters = new ArrayList<>();
        for (JsonNode chapter : detail.path("chapters")) {
            List<Map<String, Object>> lessons = new ArrayList<>();
            chapter.path("lessons").forEach(row -> lessons.add(Map.of("lessonId",
                row.at("/lesson/id").asLong())));
            chapters.add(Map.of("chapterId", chapter.at("/chapter/id").asLong(), "title",
                chapter.at("/chapter/title").asText(), "lessons", lessons));
        }
        if (!chapters.isEmpty()) {
            structure.put("chapters", chapters);
        }
        return structure;
    }

    @Test
    @SuppressWarnings("unchecked")
    void confirmingTheStepsWithTheStructureLeavesAColleaguesLessonAlone() {
        long id = proposedSession();
        JsonNode created = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-CO-0001")));
        long courseId = created.path("courseId").asLong();
        long revisionId = created.path("revisionId").asLong();
        proposeNext();
        Map<String, Object> outline = structureOf(courseId, (Map<String, Object>) outlineBody(revisionId,
            Map.of("title", "Điều kiện mở tài khoản", "lessonType", "content")).get("draft"));

        api.ok(INSTRUCTOR, confirm(id, 2, Map.of("structure", outline)));
        assertThat(proposeNext()).isTrue();
        JsonNode detail = api.ok(INSTRUCTOR, ApiClient.get("/api/v1/courses/{c}", courseId));
        JsonNode lesson = detail.at("/chapters/0/lessons/0/lesson");
        Map<String, Object> block = new HashMap<>(Map.of("blockType", "text", "title", "Mở đầu", "body",
            "Đồng nghiệp viết", "bodyFormat", "markdown", "completionMode", "manual", "isRequired", true, "assets",
            List.of(), "steps", List.of()));
        Map<String, Object> theirs = lesson("Điều kiện mở tài khoản", List.of(block));
        api.ok(ADMIN, api.put(Map.of("expectedVersion", lesson.path("rowVersion").asLong(), "lesson", theirs),
            "/api/v1/courses/{c}/revisions/{r}/lessons/{l}", courseId, revisionId, lesson.path("id").asLong()));

        Map<String, Object> rules = rulesBody(revisionId, 45, competency, List.of());
        rules.put("structure", structureOf(courseId, (Map<String, Object>) rules.remove("draft")));
        // Người khác đổi cấu trúc trước khi chốt: bị từ chối, đề xuất còn nguyên.
        Map<String, Object> stale = new HashMap<>(rules);
        Map<String, Object> old = new HashMap<>((Map<String, Object>) rules.get("structure"));
        old.put("expectedStructureVersion", (long) old.get("expectedStructureVersion") - 1);
        stale.put("structure", old);
        api.error(INSTRUCTOR, confirm(id, 3, stale), "LEARNING-CONFLICT");
        assertThat(api.ok(INSTRUCTOR, session(id)).at("/steps/2/state").asText()).isEqualTo("proposed");

        api.ok(INSTRUCTOR, confirm(id, 3, rules));

        JsonNode after = api.ok(INSTRUCTOR, ApiClient.get("/api/v1/courses/{c}", courseId));
        assertThat(after.at("/chapters/0/lessons/0/blocks/0/block/body").asText()).isEqualTo("Đồng nghiệp viết");
        assertThat(after.at("/completionRule/rewardPoints").asInt()).isEqualTo(45);
        api.error(ADMIN, confirm(id, 4, Map.of()), "CORE-RESOURCE_NOT_FOUND");
    }

    @Test
    void anOutlineProposalMarksTheDraftAsAiMadeBeforeAnyConfirm() {
        long id = proposedSession();
        long revisionId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-AIMARK01"))).path("revisionId").asLong();
        assertThat(aiGenerated(revisionId)).isFalse();

        proposeNext();

        // "Lưu nháp" and publishing on the page, without "Đã chốt", must still ask for the review
        assertThat(aiGenerated(revisionId)).isTrue();
    }

    @Test
    void confirmingStepTwoMarksTheDraftOnlyWhenAProposedLessonIsKept() {
        long id = proposedSession();
        long revisionId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-AIMARK02"))).path("revisionId").asLong();
        proposeNext();
        // as if the proposal had not marked it: only the confirm decides here
        jdbc.update("UPDATE learning_hub.course_revisions SET ai_generated = false WHERE revision_id = ?", revisionId);

        // the author removed every proposed lesson
        api.ok(INSTRUCTOR, confirm(id, 2, outlineBody(revisionId)));

        assertThat(aiGenerated(revisionId)).isFalse();
        // step 3 of this session would be the next step proposed: stopped, so the next session's step 1 is
        api.ok(INSTRUCTOR, stop(id));

        long other = proposedSession();
        long otherRevision = api.ok(INSTRUCTOR, confirm(other, 1, basics("AI-AIMARK03"))).path("revisionId")
            .asLong();
        proposeNext();
        jdbc.update("UPDATE learning_hub.course_revisions SET ai_generated = false WHERE revision_id = ?",
            otherRevision);

        api.ok(INSTRUCTOR, confirm(other, 2, outlineBody(otherRevision, lesson("Hồ sơ", List.of()))));

        assertThat(aiGenerated(otherRevision)).isTrue();
    }

    @Test
    void stepTwoIsConfirmedOnlyOnceProposedAndWithAValidDraft() {
        long id = proposedSession();
        long revisionId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-OUTLINE3"))).path("revisionId").asLong();

        // still being proposed
        api.error(INSTRUCTOR, confirm(id, 2, outlineBody(revisionId)), "CORE-VALIDATION_FAILED");
        proposeNext();
        api.error(INSTRUCTOR, confirm(id, 2, Map.of()), "CORE-VALIDATION_FAILED");
        api.error(ADMIN, confirm(id, 2, outlineBody(revisionId)), "CORE-RESOURCE_NOT_FOUND");
        api.error(INSTRUCTOR, confirm(id, 3, outlineBody(revisionId)), "CORE-VALIDATION_FAILED");

        assertThat(api.ok(INSTRUCTOR, session(id)).path("currentStep").asInt()).isEqualTo(2);
    }

    // ---- step 3, rules and draft questions (ticket 06) ---------------------------------------------------------------

    /** A session at step 3 with its rules proposed; returns {sessionId, courseId, revisionId}. */
    private long[] rulesProposed(String code) {
        long id = proposedSession();
        JsonNode created = api.ok(INSTRUCTOR, confirm(id, 1, basics(code)));
        long courseId = created.path("courseId").asLong();
        long revisionId = created.path("revisionId").asLong();
        proposeNext();
        api.ok(INSTRUCTOR, confirm(id, 2, outlineBody(revisionId, lesson("Điều kiện mở tài khoản", List.of()))));
        assertThat(proposeNext()).isTrue();
        return new long[] {id, courseId, revisionId};
    }

    @Test
    void stepThreeProposesQuestionsThatStayOutOfTheBankUntilConfirmed() {
        int bankBefore = bank();
        long[] ids = rulesProposed("AI-RULES001");

        JsonNode step = api.ok(INSTRUCTOR, session(ids[0])).path("steps").get(2);
        assertThat(step.path("state").asText()).isEqualTo("proposed");
        assertThat(step.path("proposal").path("rewardPoints").asInt()).isEqualTo(30);
        assertThat(step.path("proposal").path("questions")).hasSize(3);
        assertThat(step.path("proposal").path("questions").get(1).path("sourceSection").asText())
            .isEqualTo("Hồ sơ và giấy tờ");
        assertThat(bank()).isEqualTo(bankBefore);
        assertThat(finalExams(ids[1])).isZero();
    }

    @Test
    void confirmingStepThreeCreatesANewFinalExamFromTheKeptQuestionsOnly() {
        long[] ids = rulesProposed("AI-RULES002");
        JsonNode proposed = api.ok(INSTRUCTOR, session(ids[0])).path("steps").get(2).path("proposal");
        int bankBefore = bank();
        // the author removed the second question and edited the third
        ObjectNode edited = proposed.path("questions").get(2).deepCopy();
        edited.put("content", "Hồ sơ mở tài khoản gồm những gì?");
        List<JsonNode> kept = List.of(proposed.path("questions").get(0), edited);

        JsonNode confirmed = api.ok(INSTRUCTOR, confirm(ids[0], 3, rulesBody(ids[2], 45, competency, kept)));

        assertThat(confirmed.path("currentStep").asInt()).isEqualTo(4);
        assertThat(confirmed.path("steps").get(2).path("state").asText()).isEqualTo("confirmed");
        assertThat(confirmed.path("steps").get(3).path("step").asInt()).isEqualTo(4);
        assertThat(confirmed.path("steps").get(3).path("state").asText()).isEqualTo("proposing");
        assertThat(bank()).isEqualTo(bankBefore + 2);
        assertThat(jdbc.queryForList("SELECT content FROM learning_hub.questions WHERE course_id = ? ORDER BY "
            + "question_id", String.class, ids[1])).containsExactly("Ai được mở tài khoản?",
            "Hồ sơ mở tài khoản gồm những gì?");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_hub.questions WHERE course_id = ? AND "
            + "content = 'Giấy tờ nào bắt buộc?'", Integer.class, ids[1])).isZero();
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT competency_id) FROM learning_hub.questions "
            + "WHERE course_id = ? AND competency_id = ?", Integer.class, ids[1], competency)).isEqualTo(1);

        // the new exam is a fixed final exam of the kept questions, selected to complete the course
        Map<String, Object> rule = jdbc.queryForMap("SELECT final_quiz_id, reward_points "
            + "FROM learning_hub.course_completion_rules WHERE revision_id = ?", ids[2]);
        assertThat(rule).containsEntry("reward_points", 45);
        long quizId = ((Number) rule.get("final_quiz_id")).longValue();
        assertThat(jdbc.queryForMap("SELECT course_id, quiz_type, selection_mode, question_count "
            + "FROM learning_hub.quizzes WHERE quiz_id = ?", quizId)).containsEntry("course_id", ids[1])
            .containsEntry("quiz_type", "FINAL_EXAM").containsEntry("selection_mode", "FIXED")
            .containsEntry("question_count", 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM learning_hub.quiz_questions WHERE quiz_id = ?",
            Integer.class, quizId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT ai_generated FROM learning_hub.course_revisions WHERE revision_id = ?",
            Boolean.class, ids[2])).isTrue();

        // confirmed once only
        api.error(INSTRUCTOR, confirm(ids[0], 3, rulesBody(ids[2], 45, competency, kept)), "CORE-VALIDATION_FAILED");
        assertThat(bank()).isEqualTo(bankBefore + 2);
    }

    @Test
    void keptQuestionsNeedACompetencyAndAProgrammeAndAFailedSaveLeavesNothingBehind() {
        long[] ids = rulesProposed("AI-RULES003");
        List<JsonNode> kept = List.of(api.ok(INSTRUCTOR, session(ids[0])).path("steps").get(2).path("proposal")
            .path("questions").get(0));
        int bankBefore = bank();

        JsonNode noCompetency = api.error(INSTRUCTOR, confirm(ids[0], 3, rulesBody(ids[2], 10, null, kept)),
            "CORE-VALIDATION_FAILED");
        assertThat(noCompetency.path("errors").get(0).path("field").asText()).isEqualTo("competencyId");
        Map<String, Object> noProgramme = rulesBody(ids[2], 10, competency, kept);
        @SuppressWarnings("unchecked")
        Map<String, Object> draft = (Map<String, Object>) noProgramme.get("draft");
        draft.remove("programId");
        JsonNode refused = api.error(INSTRUCTOR, confirm(ids[0], 3, noProgramme), "CORE-VALIDATION_FAILED");
        assertThat(refused.path("errors").get(0).path("field").asText()).isEqualTo("draft.programId");
        // a competency that is not in the list: the bank refuses it and the draft save rolls back with it
        api.error(INSTRUCTOR, confirm(ids[0], 3, rulesBody(ids[2], 10, competency + 100_000, kept)),
            "ASSESSMENT-INVALID_REFERENCE");

        assertThat(bank()).isEqualTo(bankBefore);
        assertThat(finalExams(ids[1])).isZero();
        assertThat(jdbc.queryForObject("SELECT reward_points FROM learning_hub.course_completion_rules "
            + "WHERE revision_id = ?", Integer.class, ids[2])).isZero();
        JsonNode view = api.ok(INSTRUCTOR, session(ids[0]));
        assertThat(view.path("currentStep").asInt()).isEqualTo(3);
        assertThat(view.path("steps").get(2).path("state").asText()).isEqualTo("proposed");
    }

    @Test
    void removingEveryQuestionSavesTheRulesWithoutAnExam() {
        long[] ids = rulesProposed("AI-RULES004");
        int bankBefore = bank();

        JsonNode confirmed = api.ok(INSTRUCTOR, confirm(ids[0], 3, rulesBody(ids[2], 20, null, List.of())));

        assertThat(confirmed.path("currentStep").asInt()).isEqualTo(4);
        assertThat(bank()).isEqualTo(bankBefore);
        assertThat(finalExams(ids[1])).isZero();
        assertThat(jdbc.queryForObject("SELECT reward_points FROM learning_hub.course_completion_rules "
            + "WHERE revision_id = ?", Integer.class, ids[2])).isEqualTo(20);
    }

    // ---- step 4, audience and publish check (ticket 07) -----------------------------------------------------------------

    /** A session at step 4 with its audience proposed; returns {sessionId, courseId, revisionId}. */
    private long[] audienceProposed(String code) {
        long[] ids = rulesProposed(code);
        List<JsonNode> kept = List.of(api.ok(INSTRUCTOR, session(ids[0])).path("steps").get(2).path("proposal")
            .path("questions").get(0));
        api.ok(INSTRUCTOR, confirm(ids[0], 3, rulesBody(ids[2], 20, competency, kept)));
        assertThat(proposeNext()).isTrue();
        return ids;
    }

    @Test
    void confirmingStepFourEndsTheFlowAndAssignsSharesAndPublishesNothing() {
        long[] ids = audienceProposed("AI-AUDIENCE1");
        JsonNode proposed = api.ok(INSTRUCTOR, session(ids[0])).path("steps").get(3);
        assertThat(proposed.path("state").asText()).isEqualTo("proposed");
        assertThat(proposed.path("proposal").path("targets").get(0).path("orgId").asLong()).isEqualTo(ownOrg);
        assertThat(proposed.path("proposal").path("publishBlockers")).hasSize(2);
        Map<String, Object> before = courseState(ids[1], ids[2]);

        JsonNode confirmed = api.ok(INSTRUCTOR, confirm(ids[0], 4, Map.of()));

        assertThat(confirmed.path("status").asText()).isEqualTo("finished");
        assertThat(confirmed.path("currentStep").asInt()).isEqualTo(4);
        assertThat(confirmed.path("steps")).hasSize(4);
        assertThat(confirmed.path("steps").get(3).path("state").asText()).isEqualTo("confirmed");
        assertThat(courseState(ids[1], ids[2])).isEqualTo(before)
            .containsEntry("assignments", 0L).containsEntry("shares", 0L)
            .containsEntry("published_revision_id", null).containsEntry("state", "draft");
        // the flow is over: nothing more to confirm or propose
        api.error(INSTRUCTOR, confirm(ids[0], 4, Map.of()), "CORE-VALIDATION_FAILED");
        assertThat(proposeNext()).isFalse();
    }

    @Test
    void stepFourIsConfirmedOnlyOnceProposedAndOnlyByItsAuthor() {
        long[] ids = rulesProposed("AI-AUDIENCE2");
        api.ok(INSTRUCTOR, confirm(ids[0], 3, rulesBody(ids[2], 20, null, List.of())));

        api.error(INSTRUCTOR, confirm(ids[0], 4, Map.of()), "CORE-VALIDATION_FAILED");
        proposeNext();
        api.error(ADMIN, confirm(ids[0], 4, Map.of()), "CORE-RESOURCE_NOT_FOUND");
        api.http(LEARNER, confirm(ids[0], 4, Map.of()), 403, "CORE-ACCESS_DENIED");
        assertThat(api.ok(INSTRUCTOR, session(ids[0])).path("status").asText()).isEqualTo("active");
    }

    @Test
    void thePublishCheckOfADraftFromTheFlowNamesItsEmptyLessonsLikeThePage() {
        long[] ids = audienceProposed("AI-AUDIENCE3");

        // the saved draft has one empty lesson, a programme, a level and the step 3 exam (a draft, published with
        // the course): only the lessons block publishing
        assertThat(publishCheck.blockers(ids[2])).containsExactly(
            "Mọi bài học có nội dung, đủ tệp hoặc đã chọn bài kiểm tra", "1 bài chưa có nội dung");
    }

    @Test
    void theAudienceIsOfferedOnlyUnitsTheAuthorMayAssign() {
        long root = jdbc.queryForObject("""
            WITH RECURSIVE up(org_id, parent_id) AS (
                SELECT org_id, parent_id FROM learning_hub.orgs WHERE org_id = ?
                UNION SELECT o.org_id, o.parent_id FROM learning_hub.orgs o JOIN up ON o.org_id = up.parent_id)
            SELECT org_id FROM up WHERE parent_id IS NULL
            """, Long.class, ownOrg);

        List<DraftingTargets.Target> own = targets.assignable(INSTRUCTOR, ownOrg, 100);
        assertThat(own).anySatisfy(target -> {
            assertThat(target.targetType()).isEqualTo("org");
            assertThat(target.id()).isEqualTo(ownOrg);
            assertThat(target.withDescendants()).isTrue();
        });
        // the instructor manages their own unit only: from the top unit down, the top one is not offered
        List<DraftingTargets.Target> fromRoot = targets.assignable(INSTRUCTOR, root, 1000);
        assertThat(fromRoot).extracting(DraftingTargets.Target::id).contains(ownOrg);
        if (root != ownOrg) {
            assertThat(fromRoot).noneMatch(target -> "org".equals(target.targetType()) && target.id() == root);
        }
        // a learner may assign nothing
        assertThat(targets.assignable(LEARNER, ownOrg, 100)).isEmpty();
    }

    // ---- propose again and stop (ticket 08) ---------------------------------------------------------------

    @Test
    void proposingAgainRequeuesOnlyThatStepAndLeavesTheOtherStepsAndTheDraftAlone() {
        long id = proposedSession();
        long revisionId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-AGAIN001"))).path("revisionId").asLong();
        assertThat(proposeNext()).isTrue();
        long version = rowVersion(revisionId);

        JsonNode again = api.ok(INSTRUCTOR, proposeAgain(id, 2));

        assertThat(again.path("status").asText()).isEqualTo("active");
        assertThat(again.path("currentStep").asInt()).isEqualTo(2);
        assertThat(again.path("steps").get(0).path("state").asText()).isEqualTo("confirmed");
        assertThat(again.path("steps").get(1).path("state").asText()).isEqualTo("proposing");
        assertThat(again.path("steps").get(1).path("proposal").isNull()).isTrue();
        assertThat(rowVersion(revisionId)).isEqualTo(version);
        assertThat(courses("AI-AGAIN001")).isEqualTo(1);

        assertThat(proposeNext()).isTrue();
        assertThat(proposeNext()).isFalse();
        JsonNode view = api.ok(INSTRUCTOR, session(id));
        assertThat(view.path("steps").get(0).path("state").asText()).isEqualTo("confirmed");
        assertThat(view.path("steps").get(1).path("state").asText()).isEqualTo("proposed");
        assertThat(view.path("steps").get(1).path("proposal").path("chapters")).hasSize(1);
        assertThat(rowVersion(revisionId)).isEqualTo(version);
    }

    @Test
    void onlyTheSessionsCurrentStepIsProposedAgain() {
        long id = proposedSession();
        long courseId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-AGAIN002"))).path("courseId").asLong();

        // step 1 is confirmed and the session is at step 2: a new step 1 proposal would reach no form
        JsonNode refused = api.error(INSTRUCTOR, proposeAgain(id, 1), "CORE-VALIDATION_FAILED");

        assertThat(refused.path("errors").get(0).path("field").asText()).isEqualTo("step");
        assertThat(refused.path("errors").get(0).path("code").asText()).isEqualTo("INVALID_STATE");
        assertThat(refused.path("errors").get(0).path("message").asText()).contains("bước đang soạn");
        JsonNode view = api.ok(INSTRUCTOR, session(id));
        assertThat(view.path("currentStep").asInt()).isEqualTo(2);
        assertThat(view.path("courseId").asLong()).isEqualTo(courseId);
        assertThat(view.path("steps").get(0).path("state").asText()).isEqualTo("confirmed");
        // a step not reached yet is refused the same way
        api.error(INSTRUCTOR, proposeAgain(id, 3), "CORE-VALIDATION_FAILED");
    }

    @Test
    void aStepIsNotProposedAgainWithoutEnd() {
        long id = proposedSession();
        jdbc.update("UPDATE learning_hub.course_drafting_steps SET attempts = 100 WHERE session_id = ?", id);

        JsonNode refused = api.error(INSTRUCTOR, proposeAgain(id, 1), "CORE-VALIDATION_FAILED");

        assertThat(refused.path("errors").get(0).path("code").asText()).isEqualTo("REPROPOSE_LIMIT");
        assertThat(api.ok(INSTRUCTOR, session(id)).path("steps").get(0).path("state").asText())
            .isEqualTo("proposed");
    }

    @Test
    void aSessionOfTheFormerInHouseAssistantIsMissingAndItsDraftIsAnOrdinaryOne() {
        long id = proposedSession();
        long courseId = api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-INHOUSE1"))).path("courseId").asLong();
        jdbc.update("UPDATE learning_hub.course_drafting_sessions SET proposer = 'assistant' WHERE session_id = ?", id);

        api.error(INSTRUCTOR, session(id), "CORE-RESOURCE_NOT_FOUND");
        api.error(INSTRUCTOR, stop(id), "CORE-RESOURCE_NOT_FOUND");
        api.error(INSTRUCTOR, confirm(id, 2, Map.of()), "CORE-RESOURCE_NOT_FOUND");
        assertThat(api.ok(INSTRUCTOR, get(SESSIONS + "/course/{courseId}", courseId)).isNull()).isTrue();
        assertThat(api.ok(INSTRUCTOR, get("/api/v1/courses/{c}", courseId)).at("/revision/state").asText())
            .isEqualTo("draft");
    }

    @Test
    void onlyItsAuthorProposesAgainAndOnlyAStepNotBeingProposed() {
        long id = start();

        JsonNode busy = api.error(INSTRUCTOR, proposeAgain(id, 1), "CORE-VALIDATION_FAILED");
        assertThat(busy.path("errors").get(0).path("field").asText()).isEqualTo("step");
        assertThat(busy.path("errors").get(0).path("code").asText()).isEqualTo("INVALID_STATE");
        proposeNext();
        api.error(INSTRUCTOR, proposeAgain(id, 2), "CORE-VALIDATION_FAILED");
        api.error(ADMIN, proposeAgain(id, 1), "CORE-RESOURCE_NOT_FOUND");
        api.http(LEARNER, proposeAgain(id, 1), 403, "CORE-ACCESS_DENIED");
        api.error(ADMIN, stop(id), "CORE-RESOURCE_NOT_FOUND");
        api.http(LEARNER, stop(id), 403, "CORE-ACCESS_DENIED");

        JsonNode view = api.ok(INSTRUCTOR, session(id));
        assertThat(view.path("status").asText()).isEqualTo("active");
        assertThat(view.path("steps").get(0).path("state").asText()).isEqualTo("proposed");
    }

    @Test
    void stoppingAWaitingStepLeavesItToTheAuthor() {
        long id = start();

        JsonNode stopped = api.ok(INSTRUCTOR, stop(id));

        assertThat(stopped.path("status").asText()).isEqualTo("active");
        assertThat(stopped.path("steps").get(0).path("state").asText()).isEqualTo("manual");
        assertThat(proposeNext()).isFalse();
        // the author fills the step in and confirms it as usual
        assertThat(api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-STOP0001"))).path("currentStep").asInt())
            .isEqualTo(2);
    }

    @Test
    void aProposalSentAfterStopIsRefused() {
        long id = proposedSession();
        api.ok(INSTRUCTOR, confirm(id, 1, basics("AI-STOP0002")));
        api.ok(INSTRUCTOR, stop(id));

        assertThatThrownBy(() -> as(INSTRUCTOR, () -> external.propose(id, 2, tree(OUTLINE))))
            .isInstanceOf(ExternalDrafting.ProposalRefused.class).hasMessageContaining("manual");

        JsonNode view = api.ok(INSTRUCTOR, session(id));
        assertThat(view.path("status").asText()).isEqualTo("active");
        assertThat(view.path("steps").get(1).path("state").asText()).isEqualTo("manual");
        assertThat(view.path("steps").get(1).path("proposal").isNull()).isTrue();
        // nothing is being proposed now: stopping again changes nothing
        assertThat(api.ok(INSTRUCTOR, stop(id)).path("steps").get(1).path("state").asText()).isEqualTo("manual");
    }

    private boolean aiGenerated(long revisionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT ai_generated FROM learning_hub.course_revisions WHERE revision_id = ?", Boolean.class, revisionId));
    }

    private MockHttpServletRequestBuilder proposeAgain(long id, int step) {
        return post(SESSIONS + "/{id}/steps/{step}/propose-again", id, step);
    }

    private MockHttpServletRequestBuilder stop(long id) {
        return post(SESSIONS + "/{id}/stop", id);
    }

    private long rowVersion(long revisionId) {
        return jdbc.queryForObject("SELECT row_version FROM learning_hub.course_revisions WHERE revision_id = ?",
            Long.class, revisionId);
    }

    /** What step 4 must leave alone: the course's assignments, shares, published pointer and draft state. */
    private Map<String, Object> courseState(long courseId, long revisionId) {
        Map<String, Object> state = new HashMap<>(jdbc.queryForMap("""
            SELECT c.published_revision_id, r.state, r.ai_generated, r.row_version,
                   (SELECT count(*) FROM learning_hub.course_assignments a WHERE a.course_id = c.course_id)
                       AS assignments,
                   (SELECT count(*) FROM learning_hub.course_shares s WHERE s.course_id = c.course_id) AS shares
              FROM learning_hub.courses c JOIN learning_hub.course_revisions r ON r.revision_id = ?
             WHERE c.course_id = ?
            """, revisionId, courseId));
        return state;
    }

    /** What the page sends for step 3: the draft with the outline, the rules and the kept questions. */
    private Map<String, Object> rulesBody(long revisionId, int rewardPoints, Long competencyId, List<JsonNode> kept) {
        @SuppressWarnings("unchecked")
        Map<String, Object> draft = new HashMap<>((Map<String, Object>) outlineBody(revisionId,
            lesson("Điều kiện mở tài khoản", List.of())).get("draft"));
        draft.put("programId", ownProgramme);
        draft.put("rewardPoints", rewardPoints);
        Map<String, Object> body = new HashMap<>();
        body.put("draft", draft);
        body.put("competencyId", competencyId);
        body.put("questions", kept);
        return body;
    }

    private int bank() {
        return jdbc.queryForObject("SELECT count(*) FROM learning_hub.questions", Integer.class);
    }

    private int finalExams(long courseId) {
        return jdbc.queryForObject("SELECT count(*) FROM learning_hub.quizzes WHERE course_id = ? "
            + "AND quiz_type = 'FINAL_EXAM'", Integer.class, courseId);
    }

    private Map<String, Object> lesson(String title, List<Object> blocks) {
        Map<String, Object> lesson = new HashMap<>();
        lesson.put("title", title);
        lesson.put("lessonType", "content");
        lesson.put("estimatedDurationSeconds", 0);
        lesson.put("isRequired", true);
        lesson.put("blocks", blocks);
        return lesson;
    }

    /** What the page sends for step 2: the draft as saved by step 1 with the outline's chapter. */
    private Map<String, Object> outlineBody(long revisionId, Object... lessons) {
        Map<String, Object> draft = new HashMap<>();
        draft.put("expectedVersion", jdbc.queryForObject(
            "SELECT row_version FROM learning_hub.course_revisions WHERE revision_id = ?", Long.class, revisionId));
        draft.put("title", "Mở tài khoản");
        draft.put("summary", "Quy trình.");
        draft.put("level", "basic");
        draft.put("defaultRequirement", "mandatory");
        draft.put("objectives", List.of("Thực hiện được"));
        draft.put("chapters", lessons.length == 0 ? List.of()
            : List.of(Map.of("title", "Chuẩn bị", "lessons", List.of(lessons))));
        draft.put("rewardPoints", 0);
        return Map.of("draft", draft);
    }

    private long proposedSession() {
        long id = start();
        assertThat(proposeNext()).isTrue();
        return id;
    }

    private MockHttpServletRequestBuilder confirm(long id, int step, Object body) {
        return api.post(body, SESSIONS + "/{id}/steps/{step}/confirm", id, step);
    }

    /** What the page sends for step 1: the create command with the form's draft. */
    private Map<String, Object> basics(String code) {
        Map<String, Object> draft = new HashMap<>();
        draft.put("title", "Mở tài khoản");
        draft.put("summary", "Quy trình.");
        draft.put("level", "basic");
        draft.put("defaultRequirement", "mandatory");
        draft.put("objectives", List.of("Thực hiện được"));
        draft.put("chapters", List.of());
        draft.put("rewardPoints", 0);
        return Map.of("course", Map.of("ownerOrgId", ownOrg, "code", code, "title", "Mở tài khoản", "draft", draft));
    }

    private int courses(String code) {
        return jdbc.queryForObject("SELECT count(*) FROM learning_hub.courses WHERE lower(code) = lower(?)",
            Integer.class, code);
    }
}
