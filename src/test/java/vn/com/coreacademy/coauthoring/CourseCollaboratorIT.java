package vn.com.coreacademy.coauthoring;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.learning.CourseDraftIntegrationTest;
import vn.com.coreacademy.learning.RoleplayFixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static vn.com.coreacademy.assessment.support.ApiClient.delete;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.unique;

/** Người cùng soạn: viết được những gì bảng quyền cho phép, và server từ chối từng việc bảng quyền không cho. */
class CourseCollaboratorIT extends CourseDraftIntegrationTest {
    private static final String COLLABORATORS = "/api/v1/courses/{c}/collaborators";
    private static final String DENIED = "CORE-ACCESS_DENIED";

    /** Giảng viên của Nhóm khác trong cùng đơn vị, quyền chỉ trong nhóm mình. */
    private static final String GUEST = "910001";
    private static final String OTHER = "910002";
    private static final String ELSEWHERE = "910003";
    private static final String LOCKED = "910004";

    @BeforeAll
    void addInstructors() {
        person(GUEST, "Giảng viên Tiền vay", "active");
        person(OTHER, "Giảng viên Tiền vay hai", "active");
        person(ELSEWHERE, "Giảng viên đơn vị khác", "active");
        person(LOCKED, "Giảng viên bị khóa", "locked");
        jdbc.update("""
            update learning_hub.users set org_id = (select min(org_id) from learning_hub.orgs where org_id <> ?)
            where user_id = ?
            """, fixtures.orgId(), ELSEWHERE);
    }

    private void person(String id, String name, String status) {
        jdbc.update("""
            insert into learning_hub.users(user_id, user_name, full_name, email, position_name, org_id, team_id,
                auth_provider, password_hash, must_change_password, status, auth_ver)
            select ?, ?, ?, ?, 'Chuyên gia', t.org_id, t.team_id, 'LOCAL', 'x', false, ?, 0
            from learning_hub.teams t where t.code = 'BIDV110B803104'
            """, id, "gv" + id, name, id + "@example.test", status);
        jdbc.update("""
            insert into learning_hub.user_roles(user_id, role_id, scope, org_id, team_id, granted_by)
            select u.user_id, r.role_id, 'TEAM', u.org_id, u.team_id, '000001'
            from learning_hub.users u, learning_hub.roles r where u.user_id = ? and r.code = 'INSTRUCTOR'
            """, id);
    }

    private JsonNode invite(JsonNode page, String user) {
        return api.ok(INSTRUCTOR, api.post(Map.of("userId", user), COLLABORATORS, courseId(page)));
    }

    private JsonNode invited() {
        JsonNode page = threeLessons();
        invite(page, GUEST);
        return page;
    }

    private JsonNode as(String user, JsonNode page) {
        return api.ok(user, get("/api/v1/courses/{c}", courseId(page)));
    }

    private List<String> audited(JsonNode page) {
        return jdbc.queryForList("""
            select action from learning_hub.audit_log where entity_id = ? and action like 'LEARNING_COLLABORATOR%'
            order by 1
            """, String.class, Long.toString(courseId(page)));
    }

    // ---- mời, gỡ, rời ----------------------------------------------------------------------------

    @Test
    void anInvitationWorksAtOnceAndEndsWhenRemovedOrLeft() {
        JsonNode page = threeLessons();
        api.http(GUEST, get("/api/v1/courses/{c}", courseId(page)), 403, DENIED);

        JsonNode list = invite(page, GUEST);
        assertThat(list).hasSize(1);
        assertThat(list.at("/0/fullName").asText()).isEqualTo("Giảng viên Tiền vay");
        assertThat(list.at("/0/teamName").asText()).isEqualTo("Nhóm BA&QC Tiền vay");
        assertThat(list.at("/0/active").asBoolean()).isTrue();
        assertThat(invite(page, GUEST)).hasSize(1);
        JsonNode seen = as(GUEST, page);
        assertThat(seen.at("/authoring/manages").asBoolean()).isFalse();
        assertThat(seen.at("/authoring/programName").asText()).startsWith("Danh mục P");
        assertThat(as(INSTRUCTOR, page).at("/authoring/manages").asBoolean()).isTrue();

        JsonNode saved = api.ok(GUEST, putLesson(page, 0, 0, text("Chữ của người được mời")));
        api.ok(INSTRUCTOR, delete(COLLABORATORS + "/{u}", courseId(page), GUEST));
        api.http(GUEST, putLesson(saved, 0, 0, text("Sau khi bị gỡ")), 403, DENIED);
        assertThat(latest(page).at("/chapters/0/lessons/0/blocks/0/block/body").asText())
            .isEqualTo("Chữ của người được mời");

        invite(page, GUEST);
        invite(page, OTHER);
        api.http(GUEST, delete(COLLABORATORS + "/{u}", courseId(page), OTHER), 403, DENIED);
        api.ok(GUEST, delete(COLLABORATORS + "/{u}", courseId(page), GUEST));
        api.http(GUEST, get("/api/v1/courses/{c}", courseId(page)), 403, DENIED);
        assertThat(audited(page)).containsExactly("LEARNING_COLLABORATOR_INVITED", "LEARNING_COLLABORATOR_INVITED",
            "LEARNING_COLLABORATOR_INVITED", "LEARNING_COLLABORATOR_LEFT", "LEARNING_COLLABORATOR_REMOVED");
    }

    @Test
    void onlyActiveInstructorsOfTheUnitWhoDoNotManageTheCourseAreOffered() {
        JsonNode page = threeLessons();
        JsonNode found = api.ok(INSTRUCTOR, get(COLLABORATORS + "/candidates", courseId(page)));

        assertThat(found.findValuesAsText("userId")).contains(GUEST, OTHER)
            .doesNotContain(ELSEWHERE, LOCKED, LEARNER, INSTRUCTOR, ADMIN, "000003", "000006");
        found.forEach(row -> assertThat(row.properties()).extracting(Map.Entry::getKey)
            .containsExactlyInAnyOrder("userId", "fullName", "teamName"));
        assertThat(api.ok(INSTRUCTOR, get(COLLABORATORS + "/candidates?q={q}", courseId(page), "tiền vay HAI"))
            .findValuesAsText("userId")).containsExactly(OTHER);

        invite(page, GUEST);
        assertThat(api.ok(INSTRUCTOR, get(COLLABORATORS + "/candidates", courseId(page)))
            .findValuesAsText("userId")).doesNotContain(GUEST);
        for (String user : List.of(ELSEWHERE, LOCKED, LEARNER, ADMIN, "khong-co")) {
            api.error(INSTRUCTOR, api.post(Map.of("userId", user), COLLABORATORS, courseId(page)),
                "LEARNING-INVALID_REFERENCE");
        }
    }

    @Test
    void losingTheRoleOrMovingToAnotherUnitEndsItWithoutAnyAction() {
        JsonNode page = invited();
        long org = fixtures.orgId();

        jdbc.update("update learning_hub.user_roles set active = false where user_id = ?", GUEST);
        try {
            api.http(GUEST, get("/api/v1/courses/{c}", courseId(page)), 403, DENIED);
            assertThat(api.ok(INSTRUCTOR, get(COLLABORATORS, courseId(page))).at("/0/active").asBoolean()).isFalse();
        } finally {
            jdbc.update("update learning_hub.user_roles set active = true where user_id = ?", GUEST);
        }
        as(GUEST, page);

        jdbc.update("""
            update learning_hub.users set org_id = (select min(org_id) from learning_hub.orgs where org_id <> ?)
            where user_id = ?
            """, org, GUEST);
        try {
            api.http(GUEST, get("/api/v1/courses/{c}", courseId(page)), 403, DENIED);
        } finally {
            jdbc.update("update learning_hub.users set org_id = ? where user_id = ?", org, GUEST);
        }
    }

    // ---- được phép -------------------------------------------------------------------------------

    @Test
    void aCoauthorWritesLessonsChaptersAndAQuizForALesson() {
        JsonNode page = invited();
        JsonNode lesson = api.ok(GUEST, putLesson(page, 0, 1, row -> row.put("lessonType", "quiz").putArray("blocks")));
        JsonNode ordered = api.ok(GUEST, putStructure(lesson, body -> {
            ((ObjectNode) body.at("/chapters/0")).put("title", "Chương do người được mời đặt tên");
            ((ArrayNode) body.path("chapters")).addObject().put("title", "Chương mới").putArray("lessons");
        }));
        assertThat(ordered.path("chapters")).hasSize(3);

        long target = lesson(ordered, 0, 1).path("id").asLong();
        JsonNode quizzed = api.ok(GUEST, putExam(ordered, exam(ordered, "PRACTICE", target)));
        long quiz = lesson(quizzed, 0, 1).path("quizId").asLong();
        assertThat(quiz).isPositive();
        JsonNode stored = api.ok(GUEST, get("/api/v1/quizzes/{id}", quiz));

        Map<String, Object> again = exam(quizzed, "PRACTICE", target);
        again.put("quizId", quiz);
        again.put("replacedQuizId", quiz);
        again.put("expectedQuizVersion", stored.at("/quiz/rowVersion").asLong());
        api.ok(GUEST, putExam(quizzed, again));
        long program = page.at("/revision/programId").asLong();
        assertThat(api.ok(GUEST, get("/api/v1/questions?courseId={c}&programId={p}", courseId(page), program))
            .path("items")).isNotEmpty();
        api.http(GUEST, get("/api/v1/questions?programId={p}", program), 403, DENIED);
    }

    @Test
    void aCoauthorOpensANewDraftJoinsTheChannelAndSeesTheFilesOfTheCourse() {
        JsonNode page = invited();
        long asset = jdbc.queryForObject("""
            insert into learning_hub.assets (owner_org_id, uploaded_by, storage_type, original_name, mime_type,
                size_bytes, status, created_by, updated_by)
            values (?, ?, 'external', 'bia.png', 'image/png', 1000, 'ready', ?, ?) returning asset_id
            """, Long.class, fixtures.orgId(), INSTRUCTOR, INSTRUCTOR, INSTRUCTOR);
        api.http(GUEST, get("/api/v1/learning-assets/{id}/content", asset), 403, DENIED);
        jdbc.update("update learning_hub.course_revisions set cover_asset_id = ? where revision_id = ?", asset,
            revisionId(page));
        // Qua được bước quyền: tệp thử không nằm ở kho thật nên dừng ở kiểu lưu trữ.
        api.error(GUEST, get("/api/v1/learning-assets/{id}/content", asset),
            "LEARNING-ASSET_STORAGE_UNSUPPORTED");

        api.ok(null, api.post(Map.of(), REVISION + "/editing/tickets", courseId(page), revisionId(page))
            .with(jwt().jwt(token -> token.subject(GUEST).claim("av", 0L).claim("sid", UUID.randomUUID().toString())
                .expiresAt(Instant.now().plusSeconds(600)))));

        publish(latest(page));
        assertThat(api.ok(GUEST, api.post(Map.of(), DRAFT, courseId(page))).at("/revision/state").asText())
            .isEqualTo("draft");
    }

    @Test
    void theCourseListShowsInvitedCoursesWithRightCountsAndFilters() {
        String list = "/api/v1/instructor/courses?size=1&sort=id,desc";
        long before = api.ok(GUEST, get(list)).path("totalElements").asLong();
        JsonNode first = invited();
        JsonNode second = invited();
        threeLessons();

        JsonNode page = api.ok(GUEST, get(list));

        assertThat(page.path("totalElements").asLong()).isEqualTo(before + 2);
        assertThat(page.at("/items/0/courseId").asLong()).isEqualTo(courseId(second));
        assertThat(page.at("/items/0/invited").asBoolean()).isTrue();
        assertThat(api.ok(GUEST, get(list + "&page=1")).at("/items/0/courseId").asLong()).isEqualTo(courseId(first));
        String code = first.at("/course/code").asText();
        assertThat(api.ok(GUEST, get(list + "&q={q}", code)).path("totalElements").asInt()).isEqualTo(1);
        assertThat(api.ok(INSTRUCTOR, get(list + "&q={q}", code)).at("/items/0/invited").asBoolean()).isFalse();
    }

    // ---- bị từ chối, từng việc một ---------------------------------------------------------------

    private record Action(String name, MockHttpServletRequestBuilder request) {
    }

    @TestFactory
    Stream<DynamicTest> everyActionTheTableDeniesIsRefused() {
        JsonNode page = api.ok(INSTRUCTOR, putLesson(invited(), 1, 0, row -> ((ArrayNode) row.path("blocks"))
            .add(json.valueToTree(RoleplayFixtures.block(RoleplayFixtures.roleplay("kb-cua-khoa"))))));
        long quiz = api.ok(INSTRUCTOR, putExam(page, exam(page, "FINAL_EXAM", null))).path("finalQuizId").asLong();
        JsonNode now = latest(page);
        long course = courseId(page);
        long revision = revisionId(page);
        long version = now.at("/revision/rowVersion").asLong();
        long org = fixtures.orgId();
        Map<String, Object> assignment = new HashMap<>(Map.of("revisionId", revision, "assigningOrgId", org,
            "startAt", "2020-01-01T00:00:00Z", "requirement", "mandatory", "enrollmentMode", "continue",
            "reminderEnabled", false, "reminderDaysBefore", 0, "idempotencyKey", unique("assign"),
            "targets", List.of(Map.of("targetType", "user", "userId", LEARNER, "includeDescendants", false))));
        Map<String, Object> finalExam = exam(now, "FINAL_EXAM", null);
        finalExam.put("replacedQuizId", quiz);
        Map<String, Object> strangeQuiz = exam(now, "PRACTICE", lesson(now, 0, 0).path("id").asLong());
        strangeQuiz.put("quizId", quiz);
        strangeQuiz.put("expectedQuizVersion", 0);

        Stream<Action> information = Stream.<Map.Entry<String, Consumer<ObjectNode>>>of(
            Map.entry("tên khóa", body -> body.put("title", "Tên khác")),
            Map.entry("tóm tắt", body -> body.put("summary", "Khác")),
            Map.entry("trình độ", body -> body.put("level", "advanced")),
            Map.entry("mục tiêu", body -> body.putArray("objectives").add("Khác")),
            Map.entry("chương trình", body -> body.putNull("programId").putNull("moduleId")),
            Map.entry("bắt buộc hay tự chọn", body -> body.put("defaultRequirement", "mandatory")),
            Map.entry("điểm thưởng", body -> body.put("rewardPoints", 50)),
            Map.entry("bỏ bài thi cuối", body -> body.putNull("finalQuizId")))
            .map(change -> new Action("sửa " + change.getKey(), putStructure(now, change.getValue())));
        Stream<Action> others = Stream.of(
            new Action("lưu cả bản nháp", put(now, body -> { })),
            new Action("bài thi cuối khóa", putExam(now, finalExam)),
            new Action("sửa đề không thuộc bài", putExam(now, strangeQuiz)),
            new Action("xuất bản đề", api.post(Map.of("expectedVersion", 0), "/api/v1/quizzes/{q}/publish", quiz)),
            new Action("xem lượt thi", get("/api/v1/quizzes/{q}/attempts", quiz)),
            new Action("tạo câu hỏi", api.post(AssessmentFixtures
                .questionBody(course, fixtures.competency(), "SINGLE", 0), "/api/v1/questions")),
            new Action("xuất bản khóa", api.post(Map.of("expectedVersion", version), REVISION + "/publish", course,
                revision)),
            new Action("giao học", api.post(assignment, "/api/v1/courses/{c}/assignments", course)),
            new Action("xem danh sách giao", get("/api/v1/courses/{c}/assignments?assigningOrgId={o}", course,
                org)),
            new Action("chia sẻ", api.put(Map.of("orgId", org, "includeDescendants", false, "canAssign", false,
                "canSelfEnroll", false, "active", true), "/api/v1/courses/{c}/shares", course)),
            new Action("xem chia sẻ", get("/api/v1/courses/{c}/shares", course)),
            new Action("tạm dừng", api.patch(Map.of("expectedVersion", now.at("/course/rowVersion").asLong(), "status",
                "paused"), "/api/v1/courses/{c}/state", course)),
            new Action("nhân bản", api.post(Map.of("code", unique("CP")), "/api/v1/courses/{c}/copy", course)),
            new Action("kết quả nhập vai", get("/api/v1/courses/{c}/roleplays/{k}/results", course, "kb-cua-khoa")),
            new Action("tìm người để mời", get(COLLABORATORS + "/candidates", course)),
            new Action("mời người", api.post(Map.of("userId", OTHER), COLLABORATORS, course)),
            new Action("tiếp quản luồng đang sửa", api.post(Map.of("takeOver", true), REVISION
                + "/blocks/{b}/editing", course, revision,
                now.at("/chapters/1/lessons/0/blocks/1/block/id").asLong())));

        return Stream.concat(information, others).map(action -> DynamicTest.dynamicTest(action.name(),
            () -> api.http(GUEST, action.request(), 403, DENIED)));
    }

    @Test
    void anUnchangedInformationBlockIsNotAChange() {
        JsonNode page = invited();
        JsonNode mine = as(GUEST, page);

        api.ok(GUEST, putStructure(mine, body -> { }));
        assertThat(api.ok(GUEST, ApiClient.get(COLLABORATORS, courseId(page))).at("/0/me").asBoolean()).isTrue();
    }
}
