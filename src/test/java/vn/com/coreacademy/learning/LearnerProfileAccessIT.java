package vn.com.coreacademy.learning;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentIntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;

/**
 * Ai mở được Hồ sơ học tập của ai: xét nơi làm việc hiện tại của người được mở, giống nhau ở mọi API của trang.
 * Cây đơn vị: parent có child (hai nhóm A, B) và closed (đã ngưng); sister ngang hàng với parent.
 */
class LearnerProfileAccessIT extends AssessmentIntegrationTest {
    private static final String PROFILE = "/api/v1/reports/learners/{u}";
    private static final String COURSES = PROFILE + "/courses";
    private static final List<String> ENDPOINTS = List.of(PROFILE, COURSES, PROFILE + "/attempts");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    private ApiClient api;
    private AssessmentFixtures fixtures;
    private long parent;
    private long child;
    private long closed;
    private long sister;
    private long teamA;
    private long teamB;

    @BeforeAll
    void setUp() {
        api = new ApiClient(mvc, json);
        fixtures = new AssessmentFixtures(api, jdbc);
        parent = org(fixtures.orgId(), "active");
        child = org(parent, "active");
        closed = org(parent, "inactive");
        sister = org(fixtures.orgId(), "active");
        teamA = team("Nhóm A");
        teamB = team("Nhóm B");
    }

    /** Bỏ vai trò để người của bài test này không vào bảng xếp hạng của bài test khác trên cùng database. */
    @AfterAll
    void leaveNoRolesBehind() {
        jdbc.update("""
            delete from learning_hub.user_roles where user_id in (
                select user_id from learning_hub.users where user_name like 'lp%' and full_name like 'Hồ sơ %')
            """);
    }

    @Test
    void aTeamViewerOpensOnlyPeopleNowInTheTeam() {
        String viewer = viewer("TEAM", child, teamA);

        opens(viewer, learner(child, teamA));
        refusedAlike(viewer, learner(child, teamB));
    }

    @Test
    void withoutAReportGrantNobodyIsOpened() {
        String target = learner(child, teamA);
        String learner = learner(child, teamA);
        String instructor = person(child, teamA);
        grant(instructor, "INSTRUCTOR", "OWN", null, null);

        for (String endpoint : ENDPOINTS) {
            api.http(learner, get(endpoint, target), 403, "CORE-ACCESS_DENIED");
            api.http(learner, get(endpoint, learner), 403, "CORE-ACCESS_DENIED");
            api.http(instructor, get(endpoint, target), 403, "CORE-ACCESS_DENIED");
            api.http(null, get(endpoint, target), 401, "CORE-UNAUTHENTICATED");
        }
    }

    @Test
    void aUnitReachesItsActiveUnitsBelowAndNotASisterUnit() {
        String viewer = viewer("ORG", parent, null);
        String withoutUnit = learner(null, null);

        opens(viewer, learner(parent, null));
        opens(viewer, learner(child, teamB));
        refusedAlike(viewer, learner(sister, null));
        refusedAlike(viewer, learner(fixtures.orgId(), null));
        refusedAlike(viewer, learner(closed, null));
        refusedAlike(viewer, withoutUnit);
        opens(ADMIN, withoutUnit);
    }

    @Test
    void afterAMoveOnlyTheNewManagerOpensThePersonWithTheFullHistory() {
        String oldManager = viewer("TEAM", child, teamA);
        String newManager = viewer("TEAM", child, teamB);
        String moved = learner(child, teamA);
        fixtures.course(moved);
        opens(oldManager, moved);
        refusedAlike(newManager, moved);

        jdbc.update("update learning_hub.users set team_id = ? where user_id = ?", teamB, moved);

        refusedAlike(oldManager, moved);
        opens(newManager, moved);
        JsonNode profile = api.ok(newManager, get(PROFILE, moved));
        assertThat(profile.path("teamName").asText()).isEqualTo("Nhóm B");
        assertThat(profile.path("counts").path("courses").asLong()).isEqualTo(1);
        assertThat(api.ok(newManager, get(COURSES, moved)).path("items").path(0).path("enrolledTeamName").asText())
            .isEqualTo("Nhóm A");
        assertThat(api.ok(oldManager, get("/api/v1/reports/learning/enrollments?userId={u}", moved))
            .path("totalElements").asLong()).as("báo cáo vẫn theo nhóm lúc ghi danh").isEqualTo(1);
    }

    @Test
    void severalGrantsAddUpAndARevokedGrantStopsAtTheNextRequest() {
        String viewer = viewer("TEAM", child, teamA);
        String inTeam = learner(child, teamA);
        String inSister = learner(sister, null);
        grant(viewer, "INSTRUCTOR", "ORG", sister, null);
        opens(viewer, inTeam);
        opens(viewer, inSister);

        jdbc.update("update learning_hub.user_roles set active = false where user_id = ? and scope = 'TEAM'", viewer);

        refusedAlike(viewer, inTeam);
        opens(viewer, inSister);
    }

    /** Lỗi tham số chỉ được lộ ra với người caller mở được, nếu không nó cho biết ai đang ở trong phạm vi. */
    @Test
    void outsideTheScopeAnInvalidParameterIsNotReported() {
        String viewer = viewer("TEAM", child, teamA);
        String outside = learner(child, teamB);

        for (String query : List.of("/courses?status=sai", "/courses?sort=sai", "/courses?size=101",
                "/attempts?size=101")) {
            api.error(viewer, get(PROFILE + query, outside), "LEARNING-NOT_FOUND");
            api.error(viewer, get(PROFILE + query, learner(child, teamA)), "CORE-VALIDATION_FAILED");
        }
    }

    private void opens(String caller, String target) {
        for (String endpoint : ENDPOINTS) {
            api.ok(caller, get(endpoint, target));
        }
    }

    /** Ngoài phạm vi phải trả y hệt mã cán bộ không tồn tại, nếu không câu trả lời xác nhận người đó có thật. */
    private void refusedAlike(String caller, String target) {
        for (String endpoint : ENDPOINTS) {
            JsonNode outside = api.error(caller, get(endpoint, target), "LEARNING-NOT_FOUND");
            JsonNode unknown = api.error(caller, get(endpoint, "khong-co-ma-nay"), "LEARNING-NOT_FOUND");
            assertThat(comparable(outside)).isEqualTo(comparable(unknown));
            assertThat(outside.toString()).doesNotContain(target);
        }
    }

    /** responseId và timestamp khác nhau ở mỗi lần gọi. */
    private static JsonNode comparable(JsonNode body) {
        return ((ObjectNode) body.deepCopy()).without(List.of("responseId", "timestamp"));
    }

    private long org(Long parentId, String status) {
        return jdbc.queryForObject("""
            insert into learning_hub.orgs (parent_id, org_type, code, name, status)
            values (?, 'UNIT', ?, 'Đơn vị hồ sơ', ?) returning org_id
            """, Long.class, parentId, AssessmentFixtures.unique("LP"), status);
    }

    private long team(String name) {
        return jdbc.queryForObject("""
            insert into learning_hub.teams (org_id, code, name) values (?, ?, ?) returning team_id
            """, Long.class, child, AssessmentFixtures.unique("LP"), name);
    }

    private String viewer(String scope, Long orgId, Long teamId) {
        String user = person(null, null);
        grant(user, "REPORT_VIEWER", scope, orgId, teamId);
        return user;
    }

    private String learner(Long orgId, Long teamId) {
        String user = person(orgId, teamId);
        grant(user, "LEARNER", "OWN", null, null);
        return user;
    }

    private String person(Long orgId, Long teamId) {
        String user = "lp" + jdbc.queryForObject("select nextval('learning_hub.teams_team_id_seq')", Long.class);
        jdbc.update("""
            insert into learning_hub.users (user_id, user_name, full_name, org_id, team_id, auth_provider, password_hash)
            values (?, ?, ?, ?, ?, 'LOCAL', 'x')
            """, user, user, "Hồ sơ " + user, orgId, teamId);
        return user;
    }

    private void grant(String user, String role, String scope, Long orgId, Long teamId) {
        jdbc.update("""
            insert into learning_hub.user_roles (user_id, role_id, scope, org_id, team_id)
            select ?, role_id, ?, ?, ? from learning_hub.roles where code = ?
            """, user, scope, orgId, teamId, role);
    }
}
