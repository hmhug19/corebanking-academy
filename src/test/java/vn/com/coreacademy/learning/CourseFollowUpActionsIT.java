package vn.com.coreacademy.learning;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.REPORT_VIEWER;

/** Nhắc và gia hạn từng người tại trang theo dõi khóa: ai được làm, làm với ai và những ai không bị ảnh hưởng. */
class CourseFollowUpActionsIT extends AssessmentIntegrationTest {
    private static final String FOLLOW_UP = "/api/v1/instructor/courses/{c}/follow-up";
    private static final String DUE = "2090-03-01T16:59:59Z";
    private static final String LATER = "2090-06-01T16:59:59Z";
    private static final String LATEST = "2090-09-01T16:59:59Z";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    private ApiClient api;
    private AssessmentFixtures fixtures;
    private long team;

    @BeforeAll
    void setUp() {
        api = new ApiClient(mvc, json);
        fixtures = new AssessmentFixtures(api, jdbc);
        team = jdbc.queryForObject("""
            insert into learning_hub.teams (org_id, code, name) values (?, ?, 'Nhóm theo dõi') returning team_id
            """, Long.class, fixtures.orgId(), AssessmentFixtures.unique("FU"));
    }

    /** Người của bài test này thuộc đơn vị dùng chung; bỏ vai trò để họ không vào bảng xếp hạng của bài test khác. */
    @AfterAll
    void leaveNoLearnersInTheSharedOrg() {
        jdbc.update("""
            delete from learning_hub.user_roles
            where user_id in (select user_id from learning_hub.users where team_id = ?)
            """, team);
    }

    @Test
    void remindingAnswersForEachPersonAndHappensOncePerDay() {
        Course course = fixtures.course();
        String plain = learner();
        String reminded = learner();
        String ofPath = learner();
        String finished = learner();
        String withoutDue = learner();
        String notOpen = learner();
        assign(INSTRUCTOR, course, DUE, plain, reminded, finished);
        assign(INSTRUCTOR, course, null, withoutDue);
        assignFrom("2080-01-01T00:00:00Z", INSTRUCTOR, course, DUE, notOpen);
        ofPath(assign(INSTRUCTOR, course, DUE, ofPath));
        jdbc.update("update learning_hub.course_enrollments set status = 'completed', completed_at = now() "
            + "where user_id = ?", finished);
        assertThat(codes(remind(INSTRUCTOR, course, reminded))).isEqualTo(Map.of(reminded, "DONE"));

        JsonNode result = remind(INSTRUCTOR, course, plain, reminded, ofPath, finished, withoutDue, notOpen, "nobody");

        assertThat(codes(result)).isEqualTo(Map.of(plain, "DONE", reminded, "ALREADY_REMINDED_TODAY",
            ofPath, "MANAGED_BY_PATH", finished, "COMPLETED", withoutDue, "NO_DUE_DATE", notOpen, "NOT_OPEN_YET",
            "nobody", "NOT_A_LEARNER"));
        assertThat(result.path("emailExpected").isNull()).isTrue();
        assertThat(notices(plain)).isEqualTo(1);
        assertThat(codes(remind(INSTRUCTOR, course, plain))).isEqualTo(Map.of(plain, "ALREADY_REMINDED_TODAY"));
        assertThat(notices(plain)).isEqualTo(1);
        assertThat(notices(ofPath)).isZero();
        assertThat(learnerRow(INSTRUCTOR, course, plain).path("remindBlockedBy").asText())
            .isEqualTo("ALREADY_REMINDED_TODAY");
        assertThat(audits("LEARNING_ASSIGNMENT_REMINDED", plain)).isEqualTo(1);
    }

    @Test
    void theDailyLimitIsSharedWithRemindingAWholeAssignment() {
        Course course = fixtures.course();
        String first = learner();
        String second = learner();
        long assignment = assign(INSTRUCTOR, course, DUE, first, second);
        remind(INSTRUCTOR, course, first);

        JsonNode whole = api.ok(INSTRUCTOR, api.post(Map.of(), "/api/v1/learning-assignments/{id}/remind", assignment));

        assertThat(whole.path("reminded").asInt()).isEqualTo(1);
        assertThat(notices(first)).isEqualTo(1);
        assertThat(codes(remind(INSTRUCTOR, course, second))).isEqualTo(Map.of(second, "ALREADY_REMINDED_TODAY"));
    }

    @Test
    void theReminderGoesToTheManualObligationDueFirst() {
        Course course = fixtures.course();
        String user = learner();
        assign(INSTRUCTOR, course, LATER, user);
        long earliest = assign(INSTRUCTOR, course, DUE, user);
        ofPath(assign(INSTRUCTOR, course, "2090-01-01T16:59:59Z", user));

        assertThat(codes(remind(INSTRUCTOR, course, user))).isEqualTo(Map.of(user, "DONE"));

        assertThat(jdbc.queryForList("""
            select r.assignment_id from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id where r.user_id = ?
            """, Long.class, user)).containsExactly(earliest);
    }

    @Test
    void whoeverManagesTheCourseMayRemindAndNobodyElse() {
        Course course = fixtures.course();
        String user = learner();
        assign(INSTRUCTOR, course, DUE, user);
        String owner = instructor("OWN");
        jdbc.update("update learning_hub.courses set owner_user_id = ? where course_id = ?", owner, course.id());

        for (String outsider : List.of(instructor("OWN"), instructor("TEAM"), user, REPORT_VIEWER)) {
            api.http(outsider, api.post(Map.of("userIds", List.of(user)), FOLLOW_UP + "/remind", course.id()), 403,
                "CORE-ACCESS_DENIED");
            api.http(outsider, api.post(extension(LATER, user, DUE), FOLLOW_UP + "/extend", course.id()), 403,
                "CORE-ACCESS_DENIED");
            for (String part : List.of("", "/learners", "/lessons", "/questions")) {
                api.http(outsider, get(FOLLOW_UP + part, course.id()), 403, "CORE-ACCESS_DENIED");
            }
        }
        assertThat(notices(user)).isZero();
        assertThat(due(user)).isEqualTo(DUE);

        assertThat(learnerRow(owner, course, user).path("extendBlockedBy").asText()).isEqualTo("NOT_ALLOWED");
        assertThat(codes(remind(owner, course, user))).isEqualTo(Map.of(user, "DONE"));
        assertThat(codes(extend(owner, course, LATER, user, DUE))).isEqualTo(Map.of(user, "NOT_ALLOWED"));
        assertThat(due(user)).isEqualTo(DUE);
    }

    @Test
    void extendingChangesOnlyTheChosenPersonAndMovesTheirReminder() {
        Course course = fixtures.course();
        String chosen = learner();
        String other = learner();
        long assignment = assign(INSTRUCTOR, course, DUE, chosen, other);
        jdbc.update("update learning_hub.course_assignments set reminder_enabled = true, reminder_days_before = 3 "
            + "where assignment_id = ?", assignment);

        assertThat(codes(extend(INSTRUCTOR, course, LATER, chosen, DUE))).isEqualTo(Map.of(chosen, "DONE"));

        assertThat(due(chosen)).isEqualTo(LATER);
        assertThat(due(other)).isEqualTo(DUE);
        assertThat(learnerRow(INSTRUCTOR, course, chosen).path("dueAt").asText()).isEqualTo(LATER);
        assertThat(jdbc.queryForObject("select due_at from learning_hub.course_assignments where assignment_id = ?",
            Timestamp.class, assignment).toInstant()).isEqualTo(Instant.parse(DUE));
        JsonNode mine = api.ok(INSTRUCTOR, get("/api/v1/reports/learning/enrollments?courseId={c}&userId={u}",
            course.id(), chosen)).path("items").get(0);
        assertThat(mine.path("enrollment").path("dueAt").asText()).isEqualTo(LATER);
        assertThat(jdbc.queryForObject("""
            select m.scheduled_at from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id
            where r.user_id = ? and m.status = 'pending'
            """, Timestamp.class, chosen).toInstant())
            .isEqualTo(Instant.parse(LATER).minus(3, ChronoUnit.DAYS));
        assertThat(jdbc.queryForMap("""
            select actor_id, details ->> 'fromDueAt' as from_due, details ->> 'toDueAt' as to_due,
                   details ->> 'reason' as reason
            from learning_hub.audit_log where action = 'LEARNING_DUE_DATE_EXTENDED' and details ->> 'userId' = ?
            """, chosen)).containsEntry("actor_id", INSTRUCTOR).containsEntry("from_due", DUE)
            .containsEntry("to_due", LATER).containsEntry("reason", "Nghỉ ốm");
    }

    @Test
    void anInstructorOfATeamExtendsOnlyWhatTheyAssigned() {
        Course course = fixtures.course();
        jdbc.update("update learning_hub.courses set owner_team_id = ? where course_id = ?", team, course.id());
        String teacher = instructor("TEAM");
        String own = learner();
        String others = learner();
        long assignment = assign(teacher, course, DUE, own);
        assign(INSTRUCTOR, course, DUE, others);

        JsonNode result = extend(teacher, course, LATER, own, DUE, others, DUE);

        assertThat(codes(result)).isEqualTo(Map.of(own, "DONE", others, "NOT_ALLOWED"));
        assertThat(due(own)).isEqualTo(LATER);
        assertThat(due(others)).isEqualTo(DUE);
        // Quyền sửa cả đợt giao ở Giao học không nới theo.
        api.http(teacher, api.post(Map.of(), "/api/v1/learning-assignments/{id}/remind", assignment), 403,
            "CORE-ACCESS_DENIED");
    }

    @Test
    void everyEarlierObligationMovesOrNoneDoes() {
        Course course = fixtures.course();
        String both = learner();
        String withPath = learner();
        String pathIsLater = learner();
        assign(INSTRUCTOR, course, DUE, both, withPath, pathIsLater);
        assign(INSTRUCTOR, course, LATER, both);
        ofPath(assign(INSTRUCTOR, course, LATER, withPath));
        ofPath(assign(INSTRUCTOR, course, LATEST, pathIsLater));

        JsonNode result = extend(INSTRUCTOR, course, "2090-08-01T16:59:59Z", both, DUE, withPath, DUE, pathIsLater,
            DUE);

        assertThat(codes(result)).isEqualTo(Map.of(both, "DONE", withPath, "MANAGED_BY_PATH", pathIsLater, "DONE"));
        assertThat(due(both)).isEqualTo("2090-08-01T16:59:59Z");
        assertThat(due(withPath)).isEqualTo(DUE);
        assertThat(due(pathIsLater)).isEqualTo("2090-08-01T16:59:59Z");
    }

    @Test
    void anExtensionThatDoesNotFitChangesNothing() {
        Course course = fixtures.course();
        String user = learner();
        String finished = learner();
        assign(INSTRUCTOR, course, LATER, user, finished);
        jdbc.update("update learning_hub.course_enrollments set status = 'completed', completed_at = now() "
            + "where user_id = ?", finished);

        assertThat(codes(extend(INSTRUCTOR, course, DUE, user, LATER))).isEqualTo(Map.of(user, "NOT_LATER"));
        assertThat(codes(extend(INSTRUCTOR, course, LATER, user, LATER))).isEqualTo(Map.of(user, "NOT_LATER"));
        assertThat(codes(extend(INSTRUCTOR, course, LATEST, user, DUE, finished, LATER)))
            .isEqualTo(Map.of(user, "CHANGED", finished, "COMPLETED"));
        refused(course, extension("2020-01-01T00:00:00Z", user, LATER));
        Map<String, Object> withoutReason = new HashMap<>(extension(LATEST, user, LATER));
        withoutReason.put("reason", "  ");
        refused(course, withoutReason);

        assertThat(due(user)).isEqualTo(LATER);
        assertThat(due(finished)).isEqualTo(LATER);
    }

    @Test
    void anObligationNotYetOpenMovesToo() {
        Course course = fixtures.course();
        String user = learner();
        assign(INSTRUCTOR, course, DUE, user);
        assignFrom("2080-01-01T00:00:00Z", INSTRUCTOR, course, DUE, user);

        assertThat(codes(extend(INSTRUCTOR, course, LATER, user, DUE))).isEqualTo(Map.of(user, "DONE"));

        assertThat(jdbc.queryForObject("""
            select count(*) from learning_hub.assignment_recipients where user_id = ? and effective_due_at = ?
            """, Long.class, user, Timestamp.from(Instant.parse(LATER)))).isEqualTo(2);
    }

    @Test
    void aPausedCourseAndTooManyPeopleAreRefusedAsAWhole() {
        Course course = fixtures.course();
        String user = learner();
        assign(INSTRUCTOR, course, DUE, user);
        List<String> many = IntStream.range(0, 101).mapToObj(i -> "u" + i).toList();
        api.error(INSTRUCTOR, api.post(Map.of("userIds", many), FOLLOW_UP + "/remind", course.id()),
            "CORE-VALIDATION_FAILED");
        api.error(INSTRUCTOR, api.post(Map.of("userIds", List.of()), FOLLOW_UP + "/remind", course.id()),
            "CORE-VALIDATION_FAILED");

        jdbc.update("update learning_hub.courses set lifecycle_status = 'paused' where course_id = ?", course.id());

        api.error(INSTRUCTOR, api.post(Map.of("userIds", List.of(user)), FOLLOW_UP + "/remind", course.id()),
            "LEARNING-NOT_AVAILABLE");
        api.error(INSTRUCTOR, api.post(extension(LATER, user, DUE), FOLLOW_UP + "/extend", course.id()),
            "LEARNING-NOT_AVAILABLE");
        assertThat(api.ok(INSTRUCTOR, get(FOLLOW_UP, course.id())).path("open").asBoolean()).isFalse();
        assertThat(notices(user)).isZero();
    }

    private void refused(Course course, Map<String, Object> body) {
        api.error(INSTRUCTOR, api.post(body, FOLLOW_UP + "/extend", course.id()), "CORE-VALIDATION_FAILED");
    }

    private JsonNode remind(String actor, Course course, String... users) {
        return api.ok(actor, api.post(Map.of("userIds", Arrays.asList(users)), FOLLOW_UP + "/remind", course.id()));
    }

    /** peopleAndDues là các cặp mã cán bộ và hạn đang thấy. */
    private JsonNode extend(String actor, Course course, String dueAt, String... peopleAndDues) {
        return api.ok(actor, api.post(extension(dueAt, peopleAndDues), FOLLOW_UP + "/extend", course.id()));
    }

    private static Map<String, Object> extension(String dueAt, String... peopleAndDues) {
        List<Map<String, Object>> learners = new ArrayList<>();
        for (int i = 0; i < peopleAndDues.length; i += 2) {
            learners.add(Map.of("userId", peopleAndDues[i], "shownDueAt", peopleAndDues[i + 1]));
        }
        return Map.of("learners", learners, "dueAt", dueAt, "reason", " Nghỉ ốm ");
    }

    private static Map<String, String> codes(JsonNode result) {
        Map<String, String> codes = new HashMap<>();
        result.path("results").forEach(row -> codes.put(row.path("userId").asText(), row.path("code").asText()));
        return codes;
    }

    private JsonNode learnerRow(String actor, Course course, String user) {
        JsonNode items = api.ok(actor, get(FOLLOW_UP + "/learners?q={q}", course.id(), user)).path("items");
        assertThat(items).hasSize(1);
        return items.get(0);
    }

    /** Hạn mà báo cáo và học viên thấy: sớm nhất trong các nghĩa vụ đang hiệu lực đã mở. */
    private String due(String user) {
        return jdbc.queryForObject("""
            select min(effective_due_at) from learning_hub.assignment_recipients
            where user_id = ? and status = 'active' and effective_start_at <= now()
            """, Timestamp.class, user).toInstant().toString();
    }

    private long notices(String user) {
        return jdbc.queryForObject("""
            select count(*) from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id where r.user_id = ?
            """, Long.class, user);
    }

    private long audits(String action, String user) {
        return jdbc.queryForObject("select count(*) from learning_hub.audit_log where action = ? "
            + "and details ->> 'userId' = ?", Long.class, action, user);
    }

    private void ofPath(long assignment) {
        jdbc.update("update learning_hub.course_assignments set path_id = ? where assignment_id = ?",
            assignment, assignment);
    }

    private long assign(String actor, Course course, String dueAt, String... users) {
        return assignFrom("2020-01-01T00:00:00Z", actor, course, dueAt, users);
    }

    private long assignFrom(String startAt, String actor, Course course, String dueAt, String... users) {
        Map<String, Object> body = new HashMap<>();
        body.put("revisionId", course.revisionId());
        body.put("assigningOrgId", course.ownerOrgId());
        body.put("title", "Đợt theo dõi");
        body.put("startAt", startAt);
        body.put("dueAt", dueAt);
        body.put("requirement", "mandatory");
        body.put("enrollmentMode", "continue");
        body.put("reminderEnabled", false);
        body.put("reminderDaysBefore", 0);
        body.put("idempotencyKey", AssessmentFixtures.unique("follow"));
        body.put("targets", Arrays.stream(users)
            .map(user -> Map.of("targetType", "user", "userId", user, "includeDescendants", false)).toList());
        return api.ok(actor, api.post(body, "/api/v1/courses/{c}/assignments", course.id())).path("assignment")
            .path("id").asLong();
    }

    private String learner() {
        return person("LEARNER", "OWN");
    }

    private String instructor(String scope) {
        return person("INSTRUCTOR", scope);
    }

    private String person(String role, String scope) {
        String user = "f" + jdbc.queryForObject("select nextval('learning_hub.teams_team_id_seq')", Long.class);
        jdbc.update("""
            insert into learning_hub.users (user_id, user_name, full_name, org_id, team_id, auth_provider, password_hash)
            values (?, ?, ?, ?, ?, 'LOCAL', 'x')
            """, user, user, "Người " + user, fixtures.orgId(), team);
        jdbc.update("""
            insert into learning_hub.user_roles (user_id, role_id, scope, team_id, org_id)
            select ?, role_id, ?, ?, ? from learning_hub.roles where code = ?
            """, user, scope, "TEAM".equals(scope) ? team : null, "TEAM".equals(scope) ? fixtures.orgId() : null, role);
        return user;
    }
}
