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
import vn.com.coreacademy.scorm.dto.ScormDtos.RuntimeRequest;
import vn.com.coreacademy.scorm.service.ScormService;
import vn.com.coreacademy.security.SecurityConstants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.unique;

/**
 * Tác vụ nền của lộ trình nhóm: ai là người mới, họ được giao gì và khi nào sang chặng tiếp theo. Mỗi ca dùng nhóm riêng, gọi thẳng một lượt với thời
 * điểm cho trước và kiểm qua API của học viên và API giao học.
 */
class TeamPathTaskIT extends AssessmentIntegrationTest {
    private static final String TEMPORARY = "Temp@123";
    private static final String PASSWORD = "Demo@456";
    private static final Instant NOW = Instant.parse("2026-01-05T03:00:00Z");
    private static final Instant LATER = Instant.parse("2026-02-10T03:00:00Z");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private LearningPathMemberService members;

    @Autowired
    private ScormService scorm;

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
    void movingToAnotherTeamStopsTheOldPathAndStartsTheNewOne() throws Exception {
        long from = team();
        long to = team();
        Course done = fixtures.course();
        Course shared = fixtures.course();
        Course oldOnly = fixtures.course();
        Course later = fixtures.course();
        long oldPath = publishedPath(from, stage(7, done, true, shared, true, oldOnly, true));
        long newPath = publishedPath(to, stage(3, done, true, shared, true), stage(3, later, true));
        String moved = member(from);
        run();
        complete(moved, done);

        move(moved, to);
        assertThat(members.reconcileAll(LATER)).isEqualTo(new RunResult(1, 0, 1, 1, 0));

        assertThat(path(moved, oldPath).path("own").asBoolean()).isFalse();
        assertThat(learner(oldPath, moved).path("state").asText()).isEqualTo("left");
        assertThat(obligation(moved, oldOnly)).isNull();
        assertThat(obligations(moved, done)).as("chỉ lượt đã học xong của lộ trình cũ")
            .containsExactly("mandatory until 2026-01-12T16:59:59Z");
        assertThat(obligation(moved, shared)).isEqualTo("mandatory until 2026-02-13T16:59:59Z");
        JsonNode mine = path(moved, newPath);
        assertThat(mine.path("own").asBoolean()).isTrue();
        assertThat(states(mine)).containsExactly("open", "locked");
        assertThat(mine.path("requiredDone").asInt()).isEqualTo(1);
        assertThat(mine.path("stages").get(0).path("dueAt").asText()).isEqualTo("2026-02-13T16:59:59Z");
        assertThat(members.reconcileAll(LATER)).isEqualTo(new RunResult(0, 0, 0, 0, 0));
    }

    @Test
    void returningGoesOnWithTheSameStagesAndDueDates() throws Exception {
        long team = team();
        long other = team();
        Course first = fixtures.course();
        Course second = fixtures.course();
        Course third = fixtures.course();
        long path = publishedPath(team, stage(7, first, true), stage(3, second, true), stage(5, third, true));
        long otherPath = publishedPath(other, stage(9, third, true));
        String person = member(team);
        run();
        complete(person, first);
        members.reconcileAll(NOW.plus(1, ChronoUnit.DAYS));
        JsonNode before = path(person, path).path("stages");

        move(person, other);
        members.reconcileAll(NOW.plus(2, ChronoUnit.DAYS));
        assertThat(obligation(person, second)).isNull();
        move(person, team);
        assertThat(members.reconcileAll(LATER)).isEqualTo(new RunResult(0, 1, 0, 1, 0));

        JsonNode after = path(person, path);
        assertThat(after.path("own").asBoolean()).isTrue();
        assertThat(states(after)).containsExactly("completed", "open", "locked");
        for (int i = 0; i < 3; i++) {
            assertThat(after.path("stages").get(i).path("openedAt")).isEqualTo(before.get(i).path("openedAt"));
            assertThat(after.path("stages").get(i).path("dueAt")).isEqualTo(before.get(i).path("dueAt"));
        }
        assertThat(obligation(person, second)).isEqualTo("mandatory until 2026-01-09T16:59:59Z");
        assertThat(obligation(person, third)).as("lộ trình của nhóm vừa rời đã dừng").isNull();
        assertThat(learner(otherPath, person).path("state").asText()).isEqualTo("left");
        assertThat(members.reconcileAll(LATER)).isEqualTo(new RunResult(0, 0, 0, 0, 0));
    }

    @Test
    void whatWasFinishedWhileAwayCountsOnReturn() throws Exception {
        long team = team();
        Course first = fixtures.course();
        Course second = fixtures.course();
        long path = publishedPath(team, stage(7, first, true), stage(3, second, true));
        String person = member(team);
        fixtures.assign(first.id(), first.revisionId(), person);
        run();
        move(person, team());
        run();
        complete(person, first);

        move(person, team);
        assertThat(members.reconcileAll(LATER)).isEqualTo(new RunResult(0, 1, 1, 0, 0));

        assertThat(states(path(person, path))).containsExactly("completed", "open");
        assertThat(obligation(person, second)).isEqualTo("mandatory until 2026-02-13T16:59:59Z");
    }

    @Test
    void returningToARetiredPathGoesOnUnlessTheTeamHasANewOne() {
        long team = team();
        Course old = fixtures.course();
        Course renewed = fixtures.course();
        long retired = publishedPath(team, stage(7, old, true));
        String back = member(team);
        String late = member(team);
        run();
        move(back, null);
        move(late, null);
        run();
        archive(retired);

        move(back, team);
        run();
        assertThat(path(back, retired).path("own").asBoolean()).isTrue();
        assertThat(obligation(back, old)).isEqualTo("mandatory until 2026-01-12T16:59:59Z");

        long current = publishedPath(team, stage(3, renewed, true));
        move(late, team);
        assertThat(run()).isEqualTo(new RunResult(1, 0, 1, 0, 0));
        assertThat(run()).as("không mở lại lộ trình cũ ở lượt sau").isEqualTo(new RunResult(0, 0, 0, 0, 0));
        assertThat(path(late, current).path("own").asBoolean()).isTrue();
        assertThat(obligation(late, old)).isNull();
        assertThat(obligation(late, renewed)).isNotNull();

        move(back, null);
        run();
        move(back, team);
        run();
        assertThat(obligation(back, old)).as("đã có mặt khi phát hành lộ trình mới nên đi tiếp lộ trình cũ")
            .isEqualTo("mandatory until 2026-01-12T16:59:59Z");
        assertThat(obligation(back, renewed)).isNull();
    }

    @Test
    void leavingToAPlaceWithoutAPathOnlyStopsTheOldOne() {
        long team = team();
        Course course = fixtures.course();
        long path = publishedPath(team, stage(7, course, true));
        String noPath = member(team);
        String noTeam = member(team);
        String otherOrg = member(team);
        run();

        move(noPath, team());
        move(noTeam, null);
        long unit = jdbc.queryForObject("""
            insert into learning_hub.orgs(parent_id, org_type, code, name, status, sort_no)
            values (?, 'UNIT', ?, 'Đơn vị khác', 'active', 0) returning org_id
            """, Long.class, org, unique("ORG"));
        Map<String, Object> elsewhere = new HashMap<>();
        elsewhere.put("orgId", unit);
        elsewhere.put("teamId", null);
        api.ok(ADMIN, api.patch(elsewhere, "/api/v1/users/{u}", otherOrg));

        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 3, 0));
        assertThat(List.of(noPath, noTeam, otherOrg)).allSatisfy(user -> {
            assertThat(learner(path, user).path("state").asText()).isEqualTo("left");
            assertThat(obligation(user, course)).isNull();
        });
        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 0, 0));
    }

    @Test
    void onlyMovingCountsAsLeavingNotALockedAccount() {
        long team = team();
        Course course = fixtures.course();
        long path = publishedPath(team, stage(7, course, true));
        String locked = member(team);
        String lockedAndMoved = member(team);
        run();
        move(lockedAndMoved, null);
        status(locked, "inactive");
        status(lockedAndMoved, "inactive");
        jdbc.update("update learning_hub.teams set status = 'inactive' where team_id = ?", team);

        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 1, 0));

        assertThat(obligation(locked, course)).isNotNull();
        assertThat(obligation(lockedAndMoved, course)).isNull();
        jdbc.update("update learning_hub.teams set status = 'active' where team_id = ?", team);
        assertThat(learner(path, locked).path("state").asText()).isEqualTo("active");
        assertThat(learner(path, lockedAndMoved).path("state").asText()).isEqualTo("left");
    }

    @Test
    void theTaskNeverRevivesAWithdrawnMember() {
        long team = team();
        Course course = fixtures.course();
        long path = publishedPath(team, stage(7, course, true));
        String person = member(team);
        run();
        api.ok(ADMIN, api.post(Map.of("reason", "Giao nhầm"), "/api/v1/learning-paths/{p}/learners/{u}/withdraw",
            path, person));

        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 0, 0));
        move(person, null);
        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 0, 0));
        move(person, team);
        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 0, 0));

        assertThat(learner(path, person).path("state").asText()).isEqualTo("withdrawn");
        assertThat(learner(path, person).path("endReason").asText()).isEqualTo("Giao nhầm");
        assertThat(obligation(person, course)).isNull();
    }

    @Test
    void aCompletedMemberStaysCompletedAfterLeaving() throws Exception {
        long team = team();
        Course required = fixtures.course();
        Course optional = fixtures.course();
        long path = publishedPath(team, stage(7, required, true, optional, false));
        String person = member(team);
        run();
        complete(person, required);
        run();

        move(person, null);
        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 0, 0));
        assertThat(path(person, path).path("state").asText()).isEqualTo("completed");
        assertThat(obligation(person, optional)).isEqualTo("optional until null");

        move(person, team);
        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 0, 0));
        assertThat(path(person, path).path("state").asText()).isEqualTo("completed");
    }

    @Test
    void someoneThereBeforePublishingGetsNothingAfterLeavingAndReturning() {
        long team = team();
        String old = member(team);
        Course course = fixtures.course();
        long path = publishedPath(team, stage(7, course, true));

        move(old, null);
        run();
        move(old, team);
        assertThat(run()).isEqualTo(new RunResult(0, 0, 0, 0, 0));

        assertThat(learner(path, old).path("state").asText()).isEqualTo("existing");
        assertThat(obligation(old, course)).isNull();
    }

    @Test
    void aCourseAssignedDirectlySurvivesTheMove() throws Exception {
        long team = team();
        Course course = fixtures.course();
        publishedPath(team, stage(7, course, true));
        String person = member(team);
        fixtures.assign(course.id(), course.revisionId(), person);
        run();
        assertThat(obligations(person, course)).containsExactlyInAnyOrder("mandatory until 2099-12-31T16:59:59Z",
            "mandatory until 2026-01-12T16:59:59Z");

        move(person, team());
        run();

        assertThat(obligations(person, course)).containsExactly("mandatory until 2099-12-31T16:59:59Z");
        complete(person, course);
    }

    @Test
    void runningAgainCreatesNothingMore() {
        long team = team();
        Course course = fixtures.course();
        publishedPath(team, stage(7, course, true));
        String joined = member(team);

        assertThat(run()).isEqualTo(new RunResult(1, 0, 1, 0, 0));
        assertThat(members.reconcileAll(NOW.plus(1, ChronoUnit.DAYS))).isEqualTo(new RunResult(0, 0, 0, 0, 0));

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
            assertThat(run()).isEqualTo(new RunResult(1, 0, 1, 0, 1));
            assertThat(obligation(other, course)).isNotNull();
            assertThat(obligation(failing, course)).isNull();
            assertThat(member(team)).as("tạo tài khoản khi tác vụ đang lỗi").isNotNull();
        } finally {
            jdbc.execute("drop function learning_hub.refuse_member() cascade");
        }

        assertThat(run()).isEqualTo(new RunResult(2, 0, 2, 0, 0));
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

    @Test
    void finishingAStageOpensTheNextOneWithItsOwnDueDate() throws Exception {
        long team = team();
        Course first = fixtures.course();
        Course optional = fixtures.course();
        Course second = fixtures.course();
        long path = publishedPath(team, stage(7, first, true, optional, false), stage(3, second, true));
        String joined = member(team);
        run();

        complete(joined, first);
        members.reconcileAll(LATER);

        assertThat(states(path(joined, path))).containsExactly("completed", "open");
        JsonNode next = path(joined, path).path("stages").get(1);
        assertThat(next.path("openedAt").asText()).isEqualTo("2026-02-10T03:00:00Z");
        assertThat(next.path("dueAt").asText()).isEqualTo("2026-02-13T16:59:59Z");
        assertThat(obligation(joined, second)).isEqualTo("mandatory until 2026-02-13T16:59:59Z");
        assertThat(obligation(joined, optional)).as("khóa tự chọn của chặng đã xong vẫn học được")
            .isEqualTo("optional until null");
    }

    @Test
    void betweenTwoStagesTheMapSaysTheNextOneIsOpeningSoon() throws Exception {
        long team = team();
        Course first = fixtures.course();
        Course second = fixtures.course();
        long path = publishedPath(team, stage(7, first, true), stage(3, second, true),
            stage(3, fixtures.course(), true));
        String joined = member(team);
        run();
        assertThat(openingSoon(path(joined, path))).containsExactly(false, false, false);

        complete(joined, first);

        JsonNode between = path(joined, path);
        assertThat(states(between)).as("chặng đã ghi là đang mở").containsExactly("open", "locked", "locked");
        assertThat(openingSoon(between)).containsExactly(false, true, false);
        assertThat(between.path("stages").get(1).path("remainingToUnlock").isNull()).isTrue();
        assertThat(between.path("stages").get(0).path("overdue").asBoolean()).as("đã học xong").isFalse();

        run();
        assertThat(states(path(joined, path))).containsExactly("completed", "open", "locked");
        assertThat(openingSoon(path(joined, path))).containsExactly(false, false, false);
        assertThat(path(joined, path).path("stages").get(2).path("remainingToUnlock").asInt()).isEqualTo(1);
    }

    @Test
    void aFinalExamAndAScormLessonAlsoLeadToTheNextStage() throws Exception {
        long team = team();
        Course exam = fixtures.course();
        long quiz = finalExam(exam);
        Course scormCourse = fixtures.course();
        long scormPackage = scormLesson(scormCourse);
        Course last = fixtures.course();
        long path = publishedPath(team, stage(7, exam, true), stage(7, scormCourse, true), stage(7, last, true));
        String joined = member(team);
        run();

        complete(joined, exam);
        run();
        assertThat(states(path(joined, path))).as("còn bài thi cuối khóa").containsExactly("open", "locked", "locked");

        passExam(joined, quiz);
        run();
        assertThat(states(path(joined, path))).containsExactly("completed", "open", "locked");

        completeScorm(joined, scormCourse, scormPackage);
        run();
        assertThat(states(path(joined, path))).containsExactly("completed", "completed", "open");
        assertThat(obligation(joined, last)).isNotNull();
    }

    @Test
    void aStageAlreadyDoneIsRecordedAndPassedOverInTheSameRun() throws Exception {
        long team = team();
        Course first = fixtures.course();
        Course known = fixtures.course();
        Course extra = fixtures.course();
        Course last = fixtures.course();
        long path = publishedPath(team, stage(7, first, true), stage(7, known, true, extra, false),
            stage(3, last, true));
        String joined = member(team);
        fixtures.assign(known.id(), known.revisionId(), joined);
        complete(joined, known);
        run();
        assertThat(states(path(joined, path))).containsExactly("open", "locked", "locked");

        complete(joined, first);
        members.reconcileAll(LATER);

        JsonNode mine = path(joined, path);
        assertThat(states(mine)).containsExactly("completed", "completed", "open");
        assertThat(mine.path("stages").get(1).path("openedAt").asText()).isEqualTo("2026-02-10T03:00:00Z");
        assertThat(obligations(joined, known)).as("chỉ còn lượt giao tay cũ").containsExactly(
            "mandatory until 2099-12-31T16:59:59Z");
        assertThat(obligation(joined, extra)).isEqualTo("optional until null");
        assertThat(obligation(joined, last)).isEqualTo("mandatory until 2026-02-13T16:59:59Z");
    }

    @Test
    void aLateLearnerGoesOnStudyingAndTheNextStageStillOpens() throws Exception {
        long team = team();
        Course first = fixtures.course();
        Course second = fixtures.course();
        long path = publishedPath(team, stage(1, first, true), stage(1, second, true));
        String joined = member(team);
        run();
        JsonNode late = path(joined, path);
        assertThat(late.path("stages").get(0).path("overdue").asBoolean()).isTrue();
        assertThat(actions(late)).startsWith("study");

        complete(joined, first);
        members.reconcileAll(LATER);

        assertThat(states(path(joined, path))).containsExactly("completed", "open");
        assertThat(obligation(joined, second)).isEqualTo("mandatory until 2026-02-11T16:59:59Z");
    }

    @Test
    void aPausedCourseHoldsItsStageUntilItIsBack() throws Exception {
        long team = team();
        Course first = fixtures.course();
        Course paused = fixtures.course();
        Course other = fixtures.course();
        Course last = fixtures.course();
        long path = publishedPath(team, stage(7, first, true), stage(7, paused, true, other, true),
            stage(7, last, true));
        String joined = member(team);
        run();
        complete(joined, first);
        courseState(paused, "paused");

        run();
        assertThat(obligation(joined, paused)).isNull();
        complete(joined, other);
        run();
        JsonNode waiting = path(joined, path);
        assertThat(states(waiting)).containsExactly("completed", "open", "locked");
        assertThat(openingSoon(waiting)).containsExactly(false, false, false);
        assertThat(waiting.path("stages").get(1).path("courses").get(0).path("blockedReason").asText())
            .isEqualTo("unavailable");

        courseState(paused, "active");
        members.reconcileAll(LATER);
        assertThat(obligation(joined, paused)).as("hạn của chặng, không phải của lượt này")
            .isEqualTo("mandatory until 2026-01-12T16:59:59Z");

        complete(joined, paused);
        members.reconcileAll(LATER);
        assertThat(states(path(joined, path))).containsExactly("completed", "completed", "open");
    }

    @Test
    void aCompletedPathStaysCompleted() throws Exception {
        long team = team();
        Course only = fixtures.course();
        long path = publishedPath(team, stage(7, only, true));
        String joined = member(team);
        run();
        complete(joined, only);
        run();
        assertThat(path(joined, path).path("state").asText()).isEqualTo("completed");

        // Chưa sửa được lộ trình đang dùng qua API; chèn thẳng để có khóa bắt buộc thêm sau khi đã xong.
        jdbc.update("""
            insert into learning_hub.learning_path_courses (path_id, stage_id, course_id, is_required, sort_no,
                created_by, updated_by)
            select path_id, stage_id, ?, true, 2, created_by, updated_by
            from learning_hub.learning_path_courses where path_id = ?
            """, fixtures.course().id(), path);

        assertThat(members.reconcileAll(LATER)).isEqualTo(new RunResult(0, 0, 0, 0, 0));
        JsonNode mine = path(joined, path);
        assertThat(mine.path("own").asBoolean()).isTrue();
        assertThat(mine.path("state").asText()).isEqualTo("completed");
        assertThat(states(mine)).containsExactly("completed");
        assertThat(openingSoon(mine)).containsExactly(false);
    }

    @Test
    void aLearnerCanFinishARetiredPathButNobodyNewIsAdded() throws Exception {
        long team = team();
        Course first = fixtures.course();
        Course second = fixtures.course();
        long path = publishedPath(team, stage(7, first, true), stage(3, second, true));
        String joined = member(team);
        run();
        api.ok(ADMIN, api.post(Map.of("expectedVersion", api.ok(ADMIN, get("/api/v1/learning-paths/{p}", path))
            .path("rowVersion").asLong()), "/api/v1/learning-paths/{p}/archive", path));
        String tooLate = member(team);

        complete(joined, first);
        members.reconcileAll(LATER);
        assertThat(states(path(joined, path))).containsExactly("completed", "open");
        assertThat(obligation(joined, second)).isEqualTo("mandatory until 2026-02-13T16:59:59Z");
        assertThat(obligation(tooLate, first)).isNull();

        complete(joined, second);
        members.reconcileAll(LATER);
        assertThat(path(joined, path).path("state").asText()).isEqualTo("completed");
        api.error(tooLate, get("/api/v1/me/learning/paths/{p}", path), "LEARNING-NOT_FOUND");
    }

    private RunResult run() {
        return members.reconcileAll(NOW);
    }

    private void courseState(Course course, String status) {
        long version = api.ok(ADMIN, get("/api/v1/courses/{c}", course.id())).path("course").path("rowVersion")
            .asLong();
        api.ok(ADMIN, api.patch(Map.of("expectedVersion", version, "status", status), "/api/v1/courses/{c}/state",
            course.id()));
    }

    private long finalExam(Course course) {
        Map<String, Object> body = AssessmentFixtures.quizBody(course.id());
        body.put("quizType", "FINAL_EXAM");
        long competency = fixtures.competency();
        long quiz = fixtures.quiz(body, List.of(fixtures.question(course.id(), competency, "SINGLE", 0),
            fixtures.question(course.id(), competency, "SINGLE", 0)), true);
        jdbc.update("update learning_hub.course_completion_rules set final_quiz_id = ? where revision_id = ?", quiz,
            course.revisionId());
        return quiz;
    }

    private void passExam(String user, long quiz) {
        JsonNode attempt = api.ok(user, api.post(Map.of(), "/api/v1/me/quizzes/{id}/attempts", quiz));
        long id = attempt.path("attemptId").asLong();
        JsonNode question = attempt.path("questions").get(0);
        api.ok(user, api.patch(Map.of("selectedOptionIds", List.of(question.path("options").get(0).path("id")
            .asLong())), "/api/v1/me/quiz-attempts/{a}/questions/{q}", id,
            question.path("attemptQuestionId").asLong()));
        api.ok(user, api.post(Map.of(), "/api/v1/me/quiz-attempts/{id}/submit", id));
    }

    /** Đổi bài duy nhất của khóa thành bài SCORM; gói chèn thẳng vì test không có kho file. */
    private long scormLesson(Course course) {
        long scormPackage = jdbc.queryForObject("""
            insert into learning_hub.scorm_packages (owner_org_id, uploaded_by, title, original_name,
                launch_path, files, size_bytes, file_count, published)
            select owner_org_id, owner_user_id, 'SCORM test', 'test.zip', 'index.html', '{}', 1, 1, true
            from learning_hub.courses where course_id = ? returning package_id
            """, Long.class, course.id());
        jdbc.update("""
            update learning_hub.course_lessons set lesson_type = 'scorm', scorm_package_id = ? where lesson_id = ?
            """, scormPackage, course.lessonId());
        return scormPackage;
    }

    private void completeScorm(String user, Course course, long scormPackage) throws Exception {
        JsonNode launch = learningCall(user, api.post(Map.of("preview", false, "enrollmentId",
            enrollment(user, course), "lessonId", course.lessonId()), "/api/v1/scorm/packages/{id}/launch",
            scormPackage));
        String token = launch.path("launchUrl").asText().split("/scorm-player/")[1].split("/")[0];
        scorm.runtime(token, new RuntimeRequest(1, Map.of("cmi.core.lesson_status", "completed"), false));
    }

    private long enrollment(String user, Course course) {
        return jdbc.queryForObject("""
            select enrollment_id from learning_hub.course_enrollments where course_id = ? and user_id = ?
            """, Long.class, course.id(), user);
    }

    /** team null là không thuộc nhóm nào. */
    private void move(String user, Long team) {
        Map<String, Object> body = new HashMap<>();
        body.put("teamId", team);
        api.ok(ADMIN, api.patch(body, "/api/v1/users/{u}", user));
    }

    private void archive(long path) {
        long version = api.ok(ADMIN, get("/api/v1/learning-paths/{p}", path)).path("rowVersion").asLong();
        api.ok(ADMIN, api.post(Map.of("expectedVersion", version), "/api/v1/learning-paths/{p}/archive", path));
    }

    private JsonNode learner(long path, String user) {
        return api.ok(ADMIN, get("/api/v1/learning-paths/{p}/learners?q={u}", path, user)).path("items").get(0);
    }

    private void status(String user, String status) {
        api.ok(ADMIN, api.patch(Map.of("status", status), "/api/v1/users/{u}/status", user));
    }

    /** Học hết khối duy nhất của khóa fixture; phiên học yêu cầu claim auth-version như access token thật. */
    private void complete(String user, Course course) throws Exception {
        long enrollment = enrollment(user, course);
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

    private static List<String> states(JsonNode path) {
        List<String> states = new ArrayList<>();
        path.path("stages").forEach(stage -> states.add(stage.path("state").asText()));
        return states;
    }

    private static List<Boolean> openingSoon(JsonNode path) {
        List<Boolean> flags = new ArrayList<>();
        path.path("stages").forEach(stage -> {
            assertThat(stage.has("openingSoon")).isTrue();
            flags.add(stage.path("openingSoon").asBoolean());
        });
        return flags;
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