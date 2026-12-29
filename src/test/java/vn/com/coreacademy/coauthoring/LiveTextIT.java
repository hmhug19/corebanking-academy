package vn.com.coreacademy.coauthoring;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.coauthoring.EditingInstances.Page;
import vn.com.coreacademy.learning.CourseDraftIntegrationTest;
import vn.com.coreacademy.learning.service.LearningWriteLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;

/** Gõ chung trên hai instance cùng một DB. Backend không đọc Yjs nên thay đổi ở đây chỉ là vài byte phân biệt được. */
@TestPropertySource(properties = "app.coauthoring.live-text=true")
class LiveTextIT extends CourseDraftIntegrationTest {
    private static final String TEXT = REVISION + "/blocks/{b}/text";
    private static final String HTML = TEXT + "/html";
    private static final String PREPARE = REVISION + "/publish/prepare";

    @Autowired
    private Environment environment;

    @Autowired
    private LearningWriteLock writeLock;

    @Autowired
    private PlatformTransactionManager transactions;

    private EditingInstances instances;

    @BeforeAll
    void startInstances() {
        instances = new EditingInstances(environment, json, "--app.coauthoring.check-interval=1s",
            "--app.coauthoring.live-text=true");
    }

    @AfterAll
    void stopInstances() {
        instances.stopAll();
    }

    // ---- công cụ ---------------------------------------------------------------------------------

    private static long block(JsonNode page, int chapter, int lesson) {
        return page.at("/chapters/" + chapter + "/lessons/" + lesson + "/blocks/0/block/id").asLong();
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(JsonNode base64) {
        return new String(Base64.getDecoder().decode(base64.asText()), StandardCharsets.UTF_8);
    }

    private static List<String> changes(JsonNode message) {
        List<String> values = new ArrayList<>();
        message.path("changes").forEach(change -> values.add(text(change)));
        return values;
    }

    private Page page(int instance, JsonNode draft, String user) {
        long version = jdbc.queryForObject("select auth_ver from learning_hub.users where user_id = ?", Long.class,
            user);
        JsonNode ticket = api.ok(null, api.post(Map.of(), REVISION + "/editing/tickets", courseId(draft),
            revisionId(draft)).with(jwt().jwt(token -> token.subject(user).claim("av", version)
            .claim("sid", UUID.randomUUID().toString()).expiresAt(Instant.now().plusSeconds(600)))));
        Page page = instances.open(instance, ticket.path("ticket").asText());
        page.next("hello");
        return page;
    }

    private JsonNode read(JsonNode draft, long block, String user) {
        return api.ok(user, ApiClient.get(TEXT, courseId(draft), revisionId(draft), block));
    }

    private JsonNode create(JsonNode draft, long block, String user, String state) {
        long version = read(draft, block, user).path("blockVersion").asLong();
        return api.ok(user, api.post(Map.of("schemaVersion", 1, "blockVersion", version, "state", bytes(state)), TEXT,
            courseId(draft), revisionId(draft), block));
    }

    private JsonNode saveHtml(JsonNode draft, long block, long number, String html) {
        return api.ok(INSTRUCTOR, api.put(Map.of("schemaVersion", 1, "number", number, "html", html), HTML,
            courseId(draft), revisionId(draft), block));
    }

    private static Map<String, Object> open(long block, long from) {
        return Map.of("t", "text", "block", block, "from", from);
    }

    private static Map<String, Object> edit(JsonNode opened, long block, int seq, String change) {
        return Map.of("t", "edit", "block", block, "document", opened.at("/document/documentId").asText(), "schema", 1,
            "seq", seq, "change", bytes(change));
    }

    private String body(long block) {
        return jdbc.queryForObject("select body from learning_hub.lesson_blocks where block_id = ?", String.class,
            block);
    }

    private long documents(JsonNode draft) {
        return jdbc.queryForObject("select count(*) from learning_hub.draft_texts where revision_id = ?", Long.class,
            revisionId(draft));
    }

    // ---- mở và gõ --------------------------------------------------------------------------------

    @Test
    void theFirstPageCreatesTheTextAndTheSecondOneGetsTheSame() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode unopened = read(draft, block, INSTRUCTOR);
        assertThat(unopened.path("live").asBoolean()).isTrue();
        assertThat(unopened.path("document").isNull()).isTrue();
        assertThat(unopened.path("body").asText()).isEqualTo(body(block));

        List<Supplier<JsonNode>> both = List.of(() -> create(draft, block, INSTRUCTOR, "của Lan"),
            () -> create(draft, block, ADMIN, "của Minh"));
        List<JsonNode> kept = both.stream().map(CompletableFuture::supplyAsync).toList().stream()
            .map(CompletableFuture::join).toList();

        assertThat(kept.get(0).at("/document/documentId")).isEqualTo(kept.get(1).at("/document/documentId"));
        assertThat(text(kept.get(0).at("/document/state"))).isEqualTo(text(kept.get(1).at("/document/state")));
    }

    @Test
    void aTextIsNotCreatedFromContentThatHasChangedSince() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        long version = read(draft, block, INSTRUCTOR).path("blockVersion").asLong();
        api.ok(ADMIN, putLesson(draft, 0, 0, text("Nội dung mới")));

        api.error(INSTRUCTOR, api.post(Map.of("schemaVersion", 1, "blockVersion", version, "state", bytes("cũ")), TEXT,
            courseId(draft), revisionId(draft), block), "LEARNING-CONFLICT");
    }

    @Test
    void whatOnePersonTypesReachesTheOtherInstanceWithinTwoSecondsAndIsNumberedInOrder() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode opened = create(draft, block, INSTRUCTOR, "gốc");
        Page lan = page(0, draft, INSTRUCTOR);
        Page minh = page(1, draft, ADMIN);
        lan.say(open(block, 0));
        minh.say(open(block, 0));
        minh.next("text");

        long start = System.nanoTime();
        lan.say(edit(opened, block, 1, "a"));
        assertThat(changes(minh.next("text", message -> message.path("number").asLong() == 1))).containsExactly("a");
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(2_000);
        assertThat(lan.next("stored").path("seq").asInt()).isEqualTo(1);

        minh.say(edit(opened, block, 1, "b"));
        assertThat(changes(lan.next("text", message -> message.path("number").asLong() == 2))).containsExactly("b");

        // Trang vào sau, hoặc nối lại, nhận đúng phần nó thiếu.
        Page back = page(0, draft, ADMIN);
        back.say(open(block, 1));
        assertThat(changes(back.next("text"))).containsExactly("b");
        List.of(lan, minh, back).forEach(Page::close);
    }

    @Test
    void changesSentAtTheSameTimeFromTwoInstancesAllArriveOnceAndInTheSameOrder() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode opened = create(draft, block, INSTRUCTOR, "gốc");
        List<Page> pages = List.of(page(0, draft, INSTRUCTOR), page(1, draft, ADMIN));
        pages.forEach(page -> page.say(open(block, 0)));

        pages.stream().map(page -> CompletableFuture.runAsync(() -> IntStream.range(0, 15)
            .forEach(i -> page.say(edit(opened, block, i, pages.indexOf(page) + "-" + i))))).toList()
            .forEach(CompletableFuture::join);

        List<List<String>> seen = pages.stream().map(page -> {
            List<String> all = new ArrayList<>();
            while (all.size() < 30) {
                all.addAll(changes(page.next("text")));
            }
            return all;
        }).toList();
        assertThat(seen.get(0)).hasSize(30).doesNotHaveDuplicates().isEqualTo(seen.get(1));
        pages.forEach(Page::close);
    }

    @Test
    void typingNeverWaitsForTheSharedWriteLock() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode opened = create(draft, block, INSTRUCTOR, "gốc");
        Page lan = page(0, draft, INSTRUCTOR);
        lan.say(open(block, 0));

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            writeLock.acquire();
            lan.say(edit(opened, block, 1, "a"));
            assertThat(lan.next("stored").path("seq").asInt()).isEqualTo(1);
            assertThat(CompletableFuture.supplyAsync(() -> saveHtml(draft, block, 1, "<p>a</p>")).join()
                .path("htmlNumber").asLong()).isEqualTo(1);
        });
        lan.close();
    }

    @Test
    void aCursorIsShownToTheOthersWithTheNameTheServerKnowsAndGoesWhenThePageLeaves() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        create(draft, block, INSTRUCTOR, "gốc");
        Page lan = page(0, draft, INSTRUCTOR);
        Page minh = page(1, draft, ADMIN);
        lan.say(open(block, 0));
        minh.say(open(block, 0));
        minh.next("text");
        lan.next("text");

        lan.say(Map.of("t", "cursor", "block", block, "cursor", "<b>x</b>"));
        lan.say(Map.of("t", "cursor", "block", block, "name", "Giả", "cursor", "QUJD"));
        JsonNode cursor = minh.next("cursor");
        assertThat(cursor.path("cursor").asText()).isEqualTo("QUJD");
        assertThat(cursor.path("name").asText()).isEqualTo(fullName(INSTRUCTOR));

        lan.close();
        JsonNode left = minh.next("cursor");
        assertThat(left.path("cursor").asText()).isEmpty();
        assertThat(left.path("from")).isEqualTo(cursor.path("from"));
        minh.close();
    }

    // ---- từ chối ---------------------------------------------------------------------------------

    @Test
    void aChangeIsRefusedWithAReasonThePageCanActOn() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode opened = create(draft, block, INSTRUCTOR, "gốc");
        Page lan = page(0, draft, INSTRUCTOR);

        jdbc.update("update learning_hub.draft_texts set schema_version = 2 where block_id = ?", block);
        lan.say(edit(opened, block, 1, "a"));
        assertThat(lan.next("refused").path("reason").asText()).isEqualTo("schema");

        jdbc.update("update learning_hub.draft_texts set schema_version = 1, size_bytes = 2097152 where block_id = ?",
            block);
        lan.say(edit(opened, block, 2, "a"));
        assertThat(lan.next("refused").path("reason").asText()).isEqualTo("size");

        jdbc.update("update learning_hub.draft_texts set document_id = gen_random_uuid(), size_bytes = 1 "
            + "where block_id = ?", block);
        lan.say(edit(opened, block, 3, "a"));
        assertThat(lan.next("refused").path("reason").asText()).isEqualTo("gone");
        lan.close();
    }

    @Test
    void theFiguresShowWhoIsConnectedAndTextThatNobodySaved() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode opened = create(draft, block, INSTRUCTOR, "gốc");
        Page lan = page(0, draft, INSTRUCTOR);
        MeterRegistry meters = instances.bean(0, MeterRegistry.class);
        double before = meters.counter("coauthoring.text.changes").count();

        lan.say(edit(opened, block, 1, "a"));
        lan.next("stored");
        jdbc.update("update learning_hub.draft_texts set update_time = now() - interval '2 hours' where block_id = ?",
            block);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(meters.get("coauthoring.people").gauge().value()).isEqualTo(1);
            assertThat(meters.get("coauthoring.drafts").gauge().value()).isEqualTo(1);
            assertThat(meters.get("coauthoring.text.oldest_unsaved").gauge().value()).isGreaterThanOrEqualTo(7200);
        });
        assertThat(meters.counter("coauthoring.text.changes").count()).isEqualTo(before + 1);
        lan.close();
    }

    @Test
    void textOfAnotherDraftCannotBeReadOrWritten() {
        JsonNode draft = threeLessons();
        JsonNode other = threeLessons();
        long block = block(other, 0, 0);
        JsonNode opened = create(other, block, INSTRUCTOR, "gốc");

        api.error(INSTRUCTOR, ApiClient.get(TEXT, courseId(draft), revisionId(draft), block), "LEARNING-NOT_FOUND");
        api.http(LEARNER, ApiClient.get(TEXT, courseId(other), revisionId(other), block), 403, "CORE-ACCESS_DENIED");
        Page lan = page(0, draft, INSTRUCTOR);
        lan.say(edit(opened, block, 1, "a"));
        assertThat(lan.next("refused").path("reason").asText()).isEqualTo("gone");
        lan.say(open(block, 0));
        assertThat(lan.next("text").path("gone").asBoolean()).isTrue();
        lan.close();
    }

    // ---- HTML ------------------------------------------------------------------------------------

    @Test
    void htmlIsCleanedKeepsTheHighestNumberAndDoesNotTouchVersions() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        typed(draft, block, 3);
        JsonNode before = latest(draft);

        assertThat(saveHtml(draft, block, 2, "<p>hai</p><script>x()</script>").path("htmlNumber").asLong())
            .isEqualTo(2);
        assertThat(saveHtml(draft, block, 1, "<p>một</p>").path("htmlNumber").asLong()).isEqualTo(2);

        assertThat(body(block)).isEqualTo("<p>hai</p>");
        JsonNode after = latest(draft);
        assertThat(after.at("/revision/rowVersion")).isEqualTo(before.at("/revision/rowVersion"));
        assertThat(lesson(after, 0, 0).path("rowVersion")).isEqualTo(lesson(before, 0, 0).path("rowVersion"));
        api.error(INSTRUCTOR, api.put(Map.of("schemaVersion", 1, "number", 9, "html", "<p>chín</p>"), HTML,
            courseId(draft), revisionId(draft), block), "LEARNING-CONFLICT");
    }

    /** Tạo văn bản và gõ count thay đổi. */
    private JsonNode typed(JsonNode draft, long block, int count) {
        JsonNode opened = create(draft, block, INSTRUCTOR, "gốc");
        Page lan = page(0, draft, INSTRUCTOR);
        for (int i = 1; i <= count; i++) {
            lan.say(edit(opened, block, i, "c" + i));
            lan.next("stored");
        }
        lan.close();
        return opened;
    }

    @Test
    void textThatIsTooLongIsKeptButNotSavedAndEveryoneLearnsWhy() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        typed(draft, block, 1);
        String stored = body(block);
        Page minh = page(1, draft, ADMIN);
        minh.say(open(block, 0));

        JsonNode answer = saveHtml(draft, block, 1, "<p>" + "a".repeat(100_001) + "</p>");

        assertThat(answer.path("problem").asText()).isEqualTo("long");
        assertThat(body(block)).isEqualTo(stored);
        minh.next("text", message -> "long".equals(message.path("problem").asText()));
        assertThat(saveHtml(draft, block, 1, "<p>ngắn</p>").path("problem").isNull()).isTrue();
        minh.next("text", message -> message.path("html").asLong() == 1 && !message.has("problem"));
        minh.close();
    }

    @Test
    void imagesInTheTextBecomeTheImagesOfTheBlock() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        typed(draft, block, 2);
        long image = image(draft, "image/png");
        long video = image(draft, "video/mp4");

        saveHtml(draft, block, 1, "<p>x</p><img data-asset-id=\"" + image + "\" alt=\"Sơ đồ\">");
        assertThat(images(block)).containsExactly(image);
        api.error(INSTRUCTOR, api.put(Map.of("schemaVersion", 1, "number", 2, "html",
            "<img data-asset-id=\"" + video + "\">"), HTML, courseId(draft), revisionId(draft), block),
            "LEARNING-ASSET_INVALID");
        assertThat(images(block)).containsExactly(image);

        saveHtml(draft, block, 2, "<p>x</p>");
        assertThat(images(block)).isEmpty();
    }

    private List<Long> images(long block) {
        return jdbc.queryForList("select asset_id from learning_hub.block_assets where block_id = ?", Long.class,
            block);
    }

    private long image(JsonNode draft, String mime) {
        return jdbc.queryForObject("""
            insert into learning_hub.assets (owner_org_id, uploaded_by, storage_type, original_name, mime_type,
                size_bytes, status, created_by, updated_by)
            select owner_org_id, ?, 's3', 'anh', ?, 1000, 'ready', ?, ? from learning_hub.courses where course_id = ?
            returning asset_id
            """, Long.class, INSTRUCTOR, mime, INSTRUCTOR, INSTRUCTOR, courseId(draft));
    }

    @Test
    void aCompactedTextStillServesAPageThatWasFarBehind() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        typed(draft, block, 3);
        api.ok(INSTRUCTOR, api.put(Map.of("schemaVersion", 1, "number", 2, "html", "<p>hai</p>", "state",
            bytes("gộp tới 2")), HTML, courseId(draft), revisionId(draft), block));

        JsonNode opened = read(draft, block, ADMIN).path("document");
        assertThat(text(opened.path("state"))).isEqualTo("gộp tới 2");
        assertThat(changes(opened)).containsExactly("c3");
        Page minh = page(1, draft, ADMIN);
        minh.say(open(block, 1));
        JsonNode caughtUp = minh.next("text");
        assertThat(text(caughtUp.path("state"))).isEqualTo("gộp tới 2");
        assertThat(changes(caughtUp)).containsExactly("c3");
        minh.close();
    }

    // ---- cách lưu khác ---------------------------------------------------------------------------

    @Test
    void savingTheRestOfTheLessonLeavesTheLiveTextAlone() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        typed(draft, block, 1);
        saveHtml(draft, block, 1, "<p>Chữ mới</p>");

        JsonNode saved = api.ok(ADMIN, putLesson(draft, 0, 0, lesson -> {
            ((ObjectNode) lesson).put("title", "Tên mới");
            ((ObjectNode) lesson.at("/blocks/0")).put("body", "chữ cũ trong trang").put("keepText", true);
        }));

        assertThat(saved.toString()).contains("Tên mới");
        assertThat(body(block)).isEqualTo("<p>Chữ mới</p>");
        assertThat(documents(draft)).isEqualTo(1);

        // Trang mở từ trước khi có người gõ chung không biết keepText: chữ nó sửa không được lặng lẽ bỏ đi.
        api.error(ADMIN, putLesson(saved, 0, 0, text("Chữ của trang cũ")), "LEARNING-CONFLICT");
        assertThat(body(block)).isEqualTo("<p>Chữ mới</p>");
    }

    @Test
    void aWholeDraftSaveIsRefusedWhileThereIsLiveText() {
        JsonNode draft = threeLessons();
        typed(draft, block(draft, 0, 0), 1);

        api.error(INSTRUCTOR, put(draft, body -> { }), "LEARNING-CONFLICT");
    }

    @Test
    void deletingTheLessonTellsThePagesTypingInIt() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        typed(draft, block, 1);
        Page lan = page(0, draft, INSTRUCTOR);
        lan.say(open(block, 0));
        lan.next("text");

        JsonNode page = latest(draft);
        api.ok(ADMIN, putStructure(page, body -> {
            ((ArrayNode) body.at("/chapters/0/lessons")).remove(0);
            body.putArray("deletedLessons").addObject().put("lessonId", lesson(page, 0, 0).path("id").asLong())
                .put("expectedVersion", lesson(page, 0, 0).path("rowVersion").asLong());
        }));

        lan.next("text", message -> message.path("gone").asBoolean());
        assertThat(documents(draft)).isZero();
        lan.close();
    }

    // ---- xuất bản --------------------------------------------------------------------------------

    @Test
    void publishingWaitsForEveryTextAndNamesTheLessonThatIsBehind() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode opened = typed(draft, block, 2);
        saveHtml(draft, block, 1, "<p>một</p>");
        Page lan = page(0, draft, INSTRUCTOR);
        Page minh = page(1, draft, ADMIN);

        JsonNode prepared = api.ok(INSTRUCTOR, api.post(Map.of(), PREPARE, courseId(draft), revisionId(draft)));
        assertThat(prepared.at("/late/0/blockId").asLong()).isEqualTo(block);
        assertThat(prepared.at("/late/0/number").asLong()).isEqualTo(2);
        assertThat(prepared.at("/late/0/lessonTitle")).isEqualTo(lesson(draft, 0, 0).path("title"));
        minh.say(edit(opened, block, 1, "muộn"));
        assertThat(minh.next("refused").path("reason").asText()).isEqualTo("stopped");
        api.error(ADMIN, api.post(Map.of(), PREPARE, courseId(draft), revisionId(draft)), "LEARNING-CONFLICT");

        JsonNode refused = api.error(INSTRUCTOR, publishRequest(draft), "LEARNING-TEXT_NOT_SAVED");
        assertThat(refused.toString()).contains(lesson(draft, 0, 0).path("title").asText());

        saveHtml(draft, block, 2, "<p>hai</p>");
        api.ok(INSTRUCTOR, publishRequest(draft));

        assertThat(body(block)).isEqualTo("<p>hai</p>");
        assertThat(documents(draft)).isZero();
        JsonNode published = minh.next("published");
        assertThat(published.path("name").asText()).isEqualTo(fullName(INSTRUCTOR));
        assertThat(published.path("me").asBoolean()).isFalse();
        assertThat(lan.next("published").path("me").asBoolean()).isTrue();
        assertThat(minh.closeStatus()).isEqualTo(4409);
    }

    private MockHttpServletRequestBuilder publishRequest(JsonNode page) {
        return api.post(Map.of("expectedVersion", page.at("/revision/rowVersion").asLong()), REVISION + "/publish",
            courseId(page), revisionId(page));
    }

    @Test
    void typingGoesOnWhenThePublisherStopsOrTheStopRunsOut() {
        JsonNode draft = threeLessons();
        long block = block(draft, 0, 0);
        JsonNode opened = typed(draft, block, 1);
        Page minh = page(1, draft, ADMIN);
        api.ok(INSTRUCTOR, api.post(Map.of(), PREPARE, courseId(draft), revisionId(draft)));

        api.ok(INSTRUCTOR, ApiClient.delete(PREPARE, courseId(draft), revisionId(draft)));
        minh.say(edit(opened, block, 1, "tiếp"));
        assertThat(minh.next("stored").path("seq").asInt()).isEqualTo(1);

        api.ok(INSTRUCTOR, api.post(Map.of(), PREPARE, courseId(draft), revisionId(draft)));
        jdbc.update("update learning_hub.draft_publish_stops set stops_until = now()");
        minh.say(edit(opened, block, 2, "tiếp nữa"));
        assertThat(minh.next("stored").path("seq").asInt()).isEqualTo(2);
        minh.close();
    }
}
