package vn.com.coreacademy.learning;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import vn.com.coreacademy.learning.config.LearningPathTaskProperties;
import vn.com.coreacademy.learning.service.LearningPathMemberService;
import vn.com.coreacademy.learning.service.LearningPathMemberService.RunResult;
import vn.com.coreacademy.learning.service.LearningPathTask;
import vn.com.coreacademy.security.SecurityConstants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.unique;

/**
 * Tác vụ nền của lộ trình nhóm: ai là người mới và họ được giao gì. Mỗi ca dùng nhóm riêng, gọi thẳng một lượt với thời
 * điểm cho trước và kiểm qua API của học viên và API giao học.
 */
class TeamPathTaskIT extends AssessmentIntegrationTest {
    private static final String TEMPORARY = "Temp@123";
    private static final String PASSWORD = "Demo@456";
    private static final Instant NOW = Instant.parse("2026-01-05T03:00:00Z");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private LearningPathMemberService members;

    private ApiClient api;
    private AssessmentFixtures fixtures;
    private long org;
    private long learnerRole;

    @BeforeAll
    void setUp() {
        api = new ApiClient(mvc, json);
        fixtures = new AssessmentFixtures(api, jdbc);
        org = fixtures.orgId();
        learnerRole = jdbc.queryForObject("select role_id from learning_hub.roles where code = 'LEARNER'", Long.class);
    }

    @Test
    void someoneWhoJoinsAfterPublishingGetsTheFirstStage() {
        long team = team();
        String before = member(team);
        Course required = fixtures.course();
        Course optional = fixtures.course();
        Course later = fixtures.course();
        long path = publishedPath(team, stage(7, required, true, optional, false), stage(3, later, true));
        String joined = member(team);

        run();

        JsonNode mine = path(joined, path);
        assertThat(mine.path("own").asBoolean()).isTrue();
        assertThat(actions(mine)).containsExactly("study", "study", "enroll");
        assertThat(mine.path("stages").get(0).path("openedAt").asText()).isEqualTo("2026-01-05T03:00:00Z");
        assertThat(mine.path("stages").get(0).path("dueAt").asText()).isEqualTo("2026-01-12T16:59:59Z");
        assertThat(mine.path("stages").get(0).path("overdue").asBoolean()).isTrue();
        assertThat(mine.path("stages").get(1).path("openedAt").isNull()).isTrue();
        assertThat(obligation(joined, required)).isEqualTo("mandatory until 2026-01-12T16:59:59Z");
        assertThat(obligation(joined, optional)).isEqualTo("optional until null");
        assertThat(obligation(joined, later)).isNull();

        assertThat(path(before, path).path("own").asBoolean()).isFalse();
        assertThat(actions(path(before, path))).doesNotContain("study");
        assertThat(obligation(before, required)).isNull();
    }

    @Test
    void aTemporaryPasswordDelaysThePathUntilItIsChanged() {
        long team = team();
        Course course = fixtures.course();
        publishedPath(team, stage(1, course, true));
        String joined = account(team);

        run();
        assertThat(obligation(joined, course)).isNull();

        changePassword(joined);
        members.reconcileAll(NOW.plus(3, ChronoUnit.DAYS));
        assertThat(obligation(joined, course)).isEqualTo("mandatory until 2026-01-09T16:59:59Z");
    }

    @Test
    void anOldMemberWhoseAccountIsReactivatedIsNotNew() {
        long team = team();
        String old = member(team);
        status(old, "inactive");
        Course course = fixtures.course();
        long path = publishedPath(team, stage(1, course, true));
        status(old, "active");

        run();

        assertThat(obligation(old, course)).isNull();
        assertThat(path(old, path).path("own").asBoolean()).isFalse();
    }

    @Test
    void theDueDateFollowsTheVietnamDayTheStageOpened() {
        long team = team();
        Course course = fixtures.course();
        long path = publishedPath(team, stage(7, course, true));
        String lateEvening = member(team);
        members.reconcileAll(Instant.parse("2026-02-10T16:59:59Z"));
        String afterMidnight = member(team);
        members.reconcileAll(Instant.parse("2026-02-10T17:00:00Z"));

        assertThat(obligation(lateEvening, course)).isEqualTo("mandatory until 2026-02-17T16:59:59Z");
        assertThat(obligation(afterMidnight, course)).isEqualTo("mandatory until 2026-02-18T16:59:59Z");
        assertThat(path(afterMidnight, path).path("stages").get(0).path("dueAt").asText())
            .isEqualTo("2026-02-18T16:59:59Z");
    }

    @Test
    void aStageWithoutDaysHasNoDueDate() {
        long team = team();
        Course course = fixtures.course();
        long path = publishedPath(team, stage(null, course, true));
        String joined = member(team);

        run();

        assertThat(obligation(joined, course)).isEqualTo("mandatory until null");
        JsonNode stage = path(joined, path).path("stages").get(0);
        assertThat(stage.path("dueAt").isNull()).isTrue();
        assertThat(stage.path("overdue").asBoolean()).isFalse();
    }

    @Test
    void aCourseCompletedBeforeMovingInIsNotAssignedAgain() throws Exception {
        long team = team();
        Course done = fixtures.course();
        Course open = fixtures.course();
        long path = publishedPath(team, stage(7, done, true, open, true));
        String moved = member(team());
        fixtures.assign(done.id(), done.revisionId(), moved);
        complete(moved, done);
        api.ok(ADMIN, api.patch(Map.of("teamId", team), "/api/v1/users/{u}", moved));

        run();

        assertThat(obligations(moved, done)).as("chỉ còn lượt giao tay cũ").containsExactly(
            "mandatory until 2099-12-31T16:59:59Z");
        assertThat(obligation(moved, open)).isEqualTo("mandatory until 2026-01-12T16:59:59Z");
        assertThat(path(moved, path).path("requiredDone").asInt()).isEqualTo(1);
    }

    @Test
    void runningAgainCreatesNothingMore() {
        long team = team();
        Course course = fixtures.course();
        publishedPath(team, stage(7, course, true));
        String joined = member(team);

        assertThat(run()).isEqualTo(new RunResult(1, 0));
        assertThat(members.reconcileAll(NOW.plus(1, ChronoUnit.DAYS))).isEqualTo(new RunResult(0, 0));

        assertThat(obligations(joined, course)).containsExactly("mandatory until 2026-01-12T16:59:59Z");
    }

    @Test
    void twoRunsAtOnceAssignEveryoneOnce() {
        long team = team();
        Course course = fixtures.course();
        publishedPath(team, stage(7, course, true));
        List<String> joined = List.of(member(team), member(team), member(team), member(team));

        CompletableFuture<RunResult> first = CompletableFuture.supplyAsync(this::run);
        CompletableFuture<RunResult> second = CompletableFuture.supplyAsync(this::run);

        assertThat(first.join().added() + second.join().added()).isEqualTo(4);
        assertThat(first.join().failed() + second.join().failed()).isZero();
        assertThat(joined).allSatisfy(user -> assertThat(obligations(user, course)).hasSize(1));
    }

    @Test
    void oneFailingMemberStopsNeitherTheOthersNorNewAccounts() {
        long team = team();
        Course course = fixtures.course();
        publishedPath(team, stage(7, course, true));
        String failing = member(team);
        String other = member(team);
        jdbc.execute("""
            create function learning_hub.refuse_member() returns trigger language plpgsql as
            $$ begin raise exception 'refused by the test'; end $$
            """);
        jdbc.execute("""
            create trigger refuse_member before insert on learning_hub.assignment_recipients
            for each row when (new.user_id = '%s') execute function learning_hub.refuse_member()
            """.formatted(failing));
        try {
            assertThat(run()).isEqualTo(new RunResult(1, 1));
            assertThat(obligation(other, course)).isNotNull();
            assertThat(obligation(failing, course)).isNull();
            assertThat(member(team)).as("tạo tài khoản khi tác vụ đang lỗi").isNotNull();
        } finally {
            jdbc.execute("drop function learning_hub.refuse_member() cascade");
        }

        assertThat(run()).isEqualTo(new RunResult(2, 0));
        assertThat(obligations(failing, course)).hasSize(1);
    }

    @Test
    void theSettingPausesTheTask() {
        long team = team();
        Course course = fixtures.course();
        publishedPath(team, stage(null, course, true));
        String joined = member(team);

        new LearningPathTask(new LearningPathTaskProperties(false, Duration.ofMinutes(1)), members).run();
        assertThat(obligation(joined, course)).isNull();

        new LearningPathTask(new LearningPathTaskProperties(true, Duration.ofMinutes(1)), members).run();
        assertThat(obligation(joined, course)).isEqualTo("mandatory until null");
    }

    private RunResult run() {
        return members.reconcileAll(NOW);
    }

    private void status(String user, String status) {
        api.ok(ADMIN, api.patch(Map.of("status", status), "/api/v1/users/{u}/status", user));
    }

    /** Học hết khối duy nhất của khóa fixture; phiên học yêu cầu claim auth-version như access token thật. */
    private void complete(String user, Course course) throws Exception {
        long enrollment = jdbc.queryForObject("""
            select enrollment_id from learning_hub.course_enrollments where course_id = ? and user_id = ?
            """, Long.class, course.id(), user);
        long block = jdbc.queryForObject("select block_id from learning_hub.lesson_blocks where lesson_id = ?",
            Long.class, course.lessonId());
        JsonNode session = learningCall(user, api.post(Map.of("enrollmentId", enrollment, "blockId", block,
            "takeover", true), "/api/v1/me/learning/sessions"));
        learningCall(user, api.put(Map.of("sessionId", session.path("sessionId").asText(),
            "sessionFence", session.path("sessionFence").asLong(),
            "expectedVersion", session.path("expectedVersion").asLong(),
            "sequence", session.path("lastAcceptedSequence").asLong() + 1, "eventType", "CLOSE", "complete", true),
            "/api/v1/me/learning/enrollments/{e}/blocks/{b}/progress", enrollment, block));
    }

    private JsonNode learningCall(String user, MockHttpServletRequestBuilder request) throws Exception {
        long version = jdbc.queryForObject("select auth_ver from learning_hub.users where user_id = ?", Long.class,
            user);
        var response = api.raw(null, request.with(jwt().jwt(token -> token.subject(user)
            .claim(SecurityConstants.AUTH_VERSION_CLAIM, version))));
        JsonNode body = json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.path("status").asText()).as(body.toPrettyString()).isEqualTo("SUCCESS");
        return body.path("data");
    }

    private long team() {
        // Đơn vị seed là gốc nên API không cho tạo nhóm ở đây; nhóm riêng giữ các ca không lẫn thành viên.
        return jdbc.queryForObject("insert into learning_hub.teams (org_id, name) values (?, ?) returning team_id",
            Long.class, org, unique("Nhóm"));
    }

    /** Tài khoản học viên trong nhóm, chưa đổi mật khẩu tạm. */
    private String account(long team) {
        String id = unique("U").replaceAll("[^A-Za-z0-9]", "");
        var created = api.raw(ADMIN, api.post(Map.of("userId", id, "username", id, "fullName", "Thành viên " + id,
            "orgId", org, "teamId", team, "initialPassword", TEMPORARY,
            "initialRoleGrants", List.of(Map.of("roleId", learnerRole, "scope", "OWN"))), "/api/v1/users"));
        assertThat(created.getStatus()).isEqualTo(201);
        return id;
    }

    private String member(long team) {
        String id = account(team);
        changePassword(id);
        return id;
    }

    private void changePassword(String user) {
        api.ok(user, api.put(Map.of("currentPassword", TEMPORARY, "newPassword", PASSWORD), "/api/v1/auth/password"));
    }

    /** courses là các cặp Course, required theo thứ tự. */
    private static Map<String, Object> stage(Integer dueDays, Object... courses) {
        Map<String, Object> stage = new HashMap<>();
        stage.put("stageId", null);
        stage.put("name", unique("Chặng"));
        stage.put("description", null);
        stage.put("dueDays", dueDays);
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < courses.length; i += 2) {
            items.add(Map.of("courseId", ((Course) courses[i]).id(), "required", courses[i + 1]));
        }
        stage.put("courses", items);
        return stage;
    }

    @SafeVarargs
    private long publishedPath(long team, Map<String, Object>... stages) {
        String paths = "/api/v1/learning-paths";
        JsonNode draft = api.ok(ADMIN, api.post(Map.of("teamId", team, "name", unique("Lộ trình")), paths));
        long id = draft.path("pathId").asLong();
        JsonNode saved = api.ok(ADMIN, api.put(Map.of("expectedVersion", draft.path("rowVersion").asLong(),
            "name", draft.path("name").asText(), "stages", List.of(stages)), paths + "/{p}", id));
        api.ok(ADMIN, api.post(Map.of("expectedVersion", saved.path("rowVersion").asLong()),
            paths + "/{p}/publish", id));
        return id;
    }

    private JsonNode path(String user, long path) {
        return api.ok(user, get("/api/v1/me/learning/paths/{p}", path));
    }

    private static List<String> actions(JsonNode path) {
        List<String> actions = new ArrayList<>();
        path.path("stages").forEach(stage -> stage.path("courses").forEach(course ->
            actions.add(course.path("action").isNull() ? null : course.path("action").asText())));
        return actions;
    }

    /** Nghĩa vụ còn hiệu lực của một người với một khóa, đọc qua API giao học; null khi chưa được giao. */
    private String obligation(String user, Course course) {
        List<String> found = obligations(user, course);
        assertThat(found).hasSizeLessThan(2);
        return found.isEmpty() ? null : found.get(0);
    }

    private List<String> obligations(String user, Course course) {
        List<String> found = new ArrayList<>();
        JsonNode page = api.ok(ADMIN, get("/api/v1/learning-assignments?assigningOrgId={o}&courseId={c}", org,
            course.id()));
        for (JsonNode row : page.path("items")) {
            JsonNode detail = api.ok(ADMIN, get("/api/v1/learning-assignments/{a}",
                row.path("assignment").path("id").asLong()));
            for (JsonNode recipient : detail.path("recipients")) {
                if (user.equals(recipient.path("userId").asText())
                    && "active".equals(recipient.path("status").asText())) {
                    found.add(recipient.path("requirement").asText() + " until "
                        + recipient.path("effectiveDueAt").asText());
                }
            }
        }
        return found;
    }
}