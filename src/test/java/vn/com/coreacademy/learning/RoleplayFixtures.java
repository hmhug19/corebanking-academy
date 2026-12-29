package vn.com.coreacademy.learning;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.assessment.support.AssessmentFixtures;
import vn.com.coreacademy.assessment.support.AssessmentFixtures.Course;

import static vn.com.coreacademy.assessment.support.ApiClient.get;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;

/**
 * Một khóa có một khối Mô phỏng luồng mang Kịch bản, thao tác qua API như trình soạn khóa. Mọi trường thuộc đáp án
 * mang tiền tố {@link #SECRET} để test tìm được chúng trong bất kỳ response nào.
 */
public final class RoleplayFixtures {
    static final String COURSE = "/api/v1/courses/{c}";
    static final String REVISION = "/api/v1/courses/{c}/revisions/{r}";
    static final String SECRET = "DAPAN-";

    private final ApiClient api;
    private final AssessmentFixtures fixtures;

    RoleplayFixtures(ApiClient api, JdbcTemplate jdbc) {
        this.api = api;
        this.fixtures = new AssessmentFixtures(api, jdbc);
    }

    static final class Draft {
        final long courseId;
        final long orgId;
        final long programId;
        final long moduleId;
        long revisionId;
        long version;

        Draft(long courseId, long orgId, JsonNode detail) {
            this.courseId = courseId;
            this.orgId = orgId;
            this.programId = detail.path("revision").path("programId").asLong();
            this.moduleId = detail.path("revision").path("moduleId").asLong();
            track(detail);
        }

        void track(JsonNode detail) {
            revisionId = detail.path("revision").path("id").asLong();
            version = detail.path("revision").path("rowVersion").asLong();
        }
    }

    Draft draft() {
        Course course = fixtures.course();
        return new Draft(course.id(), course.ownerOrgId(), nextDraft(course.id()));
    }

    JsonNode nextDraft(long courseId) {
        return api.ok(INSTRUCTOR, api.post(Map.of(), COURSE + "/draft", courseId));
    }

    static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    static List<Object> list(Object... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    /** Khách hàng → App → Core (tự kiểm tra) → Sổ cái. */
    static Map<String, Object> flow() {
        return map("version", 1,
            "objects", list(object("kh", "Khách hàng", "customer", -3), object("app", "SmartBanking", "channel", 0),
                object("core", "Core Banking", "system", 3), object("so-cai", "Sổ cái", "database", 6)),
            "steps", list(step("s1", "kh", "app", "Nhập lệnh"), step("s2", "app", "core", "Gửi yêu cầu"),
                step("s3", "core", null, "Kiểm tra số dư"), step("s4", "core", "so-cai", "Ghi nợ tài khoản")));
    }

    private static Map<String, Object> object(String id, String name, String kind, int x) {
        return map("id", id, "name", name, "kind", kind, "x", x, "z", 0);
    }

    private static Map<String, Object> step(String id, String from, String to, String title) {
        return map("id", id, "from", from, "to", to, "title", title, "description", null);
    }

    /** Vai Core Banking; hai quyết định ở s3 và s4, mỗi quyết định lựa chọn thứ nhất sai, thứ hai đúng. */
    public static Map<String, Object> roleplay(String key) {
        return map("version", 1, "key", key, "role", "core", "context", "Khách chuyển 50 triệu.",
            "decisions", list(
                decision("d1", "s3", option("d1a", "Ghi nợ ngay", "so-cai", false),
                    option("d1b", "Kiểm tra số dư", null, true)),
                decision("d2", "s4", option("d2a", "Báo khách thành công", "app", false),
                    option("d2b", "Ghi nợ tài khoản", "so-cai", true))));
    }

    static Map<String, Object> decision(String id, String step, Object... options) {
        return map("id", id, "step", step, "situation", null, "prompt", "Bạn làm gì tiếp?", "options",
            list(options));
    }

    static Map<String, Object> option(String id, String label, String target, boolean right) {
        return map("id", id, "label", label, "target", target, "right", right, "consequence",
            SECRET + "HQ-" + id, "why", SECRET + "VS-" + id);
    }

    @SuppressWarnings("unchecked")
    static List<Object> items(Map<String, Object> owner, String list) {
        return (List<Object>) owner.get(list);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> at(Map<String, Object> owner, String list, int index) {
        return (Map<String, Object>) items(owner, list).get(index);
    }

    public static Map<String, Object> block(Map<String, Object> roleplay) {
        Map<String, Object> block = map("blockType", "flow", "title", "Chuyển tiền", "body", null, "bodyFormat", null,
            "completionMode", "manual", "completionThreshold", null, "isRequired", true, "assets", list(),
            "steps", list(), "flow", flow());
        if (roleplay != null) {
            block.put("roleplay", roleplay);
        }
        return block;
    }

    static Map<String, Object> tree(Draft draft, Object... blocks) {
        Map<String, Object> lesson = map("title", "Bài chuyển tiền", "lessonType", "content",
            "estimatedDurationSeconds", 300, "isRequired", true, "blocks", list(blocks));
        return map("expectedVersion", draft.version, "programId", draft.programId, "moduleId", draft.moduleId,
            "title", "Khóa nhập vai", "summary", "Khóa kiểm thử Nhập vai.", "level", "basic",
            "defaultRequirement", "optional", "coverAssetId", null, "coverIcon", null, "coverColor", null,
            "objectives", list("Mục tiêu"),
            "chapters", list(map("title", "Chương 1", "lessons", list(lesson))), "rewardPoints", 0);
    }

    JsonNode save(Draft draft, Object... blocks) {
        JsonNode saved = api.ok(INSTRUCTOR, api.put(tree(draft, blocks), REVISION, draft.courseId, draft.revisionId));
        draft.track(saved);
        return saved;
    }

    /** Lưu bị từ chối vì dữ liệu; trả field của lỗi đầu tiên. */
    String refusedField(Draft draft, Object... blocks) {
        return api.error(INSTRUCTOR, api.put(tree(draft, blocks), REVISION, draft.courseId, draft.revisionId),
            "CORE-VALIDATION_FAILED").path("errors").get(0).path("field").asText();
    }

    void publish(Draft draft) {
        api.ok(INSTRUCTOR, api.post(Map.of("expectedVersion", draft.version), REVISION + "/publish", draft.courseId,
            draft.revisionId));
    }

    JsonNode refusedPublish(Draft draft) {
        return api.error(INSTRUCTOR, api.post(Map.of("expectedVersion", draft.version), REVISION + "/publish",
            draft.courseId, draft.revisionId), "LEARNING-NOT_PUBLISHABLE");
    }

    JsonNode authorTree(Draft draft) {
        return api.ok(INSTRUCTOR, get(COURSE + "?revisionId={r}", draft.courseId, draft.revisionId));
    }

    JsonNode learnerCourse(String learner, Draft draft) {
        return api.ok(learner, get("/api/v1/me/learning/courses/{c}", draft.courseId));
    }

    static JsonNode firstBlock(JsonNode detail) {
        return detail.path("chapters").get(0).path("lessons").get(0).path("blocks").get(0).path("block");
    }

    void assign(Draft draft, String learner) {
        assign(draft, learner, "continue");
    }

    void assign(Draft draft, String learner, String mode) {
        Map<String, Object> body = map("revisionId", draft.revisionId, "assigningOrgId", draft.orgId,
            "title", "Đợt kiểm thử", "startAt", "2020-01-01T00:00:00Z", "dueAt", "2099-12-31T16:59:59Z",
            "requirement", "mandatory", "enrollmentMode", mode, "reminderEnabled", false,
            "reminderDaysBefore", 0, "idempotencyKey", AssessmentFixtures.unique("assign"),
            "targets", list(map("targetType", "user", "userId", learner, "includeDescendants", false)));
        api.ok(INSTRUCTOR, api.post(body, COURSE + "/assignments", draft.courseId));
    }

    /** Khóa có Kịch bản đã xuất bản và giao cho các học viên. */
    Draft published(Map<String, Object> roleplay, String... learners) {
        Draft draft = draft();
        save(draft, block(roleplay));
        publish(draft);
        for (String learner : learners) {
            assign(draft, learner);
        }
        return draft;
    }
}
