package vn.com.coreacademy.coauthoring;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.com.coreacademy.assessment.support.ApiClient;
import vn.com.coreacademy.coauthoring.EditingInstances.Page;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.CourseDraftIntegrationTest;
import vn.com.coreacademy.learning.RoleplayFixtures;
import vn.com.coreacademy.learning.dto.LearningRequests.LessonRequest;
import vn.com.coreacademy.learning.service.LearningContentService;
import vn.com.coreacademy.learning.service.LearningWriteLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.ADMIN;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.INSTRUCTOR;
import static vn.com.coreacademy.assessment.support.AssessmentFixtures.LEARNER;

/** Kênh trực tiếp của bản nháp trên hai instance cùng một DB: ai đang có mặt và tin "vừa lưu". */
class EditingChannelIT extends CourseDraftIntegrationTest {
    private static final String TICKETS = REVISION + "/editing/tickets";

    private static final String MARK = REVISION + "/blocks/{b}/editing";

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
            "--app.coauthoring.silence-timeout=3s");
    }

    @AfterAll
    void stopInstances() {
        instances.stopAll();
    }

    private static long lessonId(JsonNode page, int chapter, int lesson) {
        return lesson(page, chapter, lesson).path("id").asLong();
    }

    private MockHttpServletRequestBuilder ticketRequest(JsonNode page, String user, String session) {
        long version = jdbc.queryForObject("select auth_ver from learning_hub.users where user_id = ?",
            Long.class, user);
        return api.post(Map.of(), TICKETS, courseId(page), revisionId(page)).with(jwt().jwt(token -> token.subject(user)
            .claim("av", version).claim("sid", session).expiresAt(Instant.now().plusSeconds(600))));
    }

    private String ticket(JsonNode page, String user) {
        return ticket(page, user, UUID.randomUUID().toString());
    }

    private String ticket(JsonNode page, String user, String session) {
        return api.ok(null, ticketRequest(page, user, session)).path("ticket").asText();
    }

    /** Danh sách đúng bằng các tên này, và người nhận được đánh dấu là chính mình. */
    private Predicate<JsonNode> names(String... users) {
        List<String> expected = List.of(users).stream().map(this::fullName).toList();
        return message -> message.path("people").findValuesAsText("name").equals(expected);
    }

    private JsonNode saveFirstLesson(JsonNode page, String user, String text) {
        return api.ok(user, putLesson(page, 0, 0, text(text)));
    }

    // ---- ai đang ở đây ---------------------------------------------------------------------------

    @Test
    void peopleOnTwoInstancesSeeEachOtherAndTheLessonEachHasOpen() {
        JsonNode draft = threeLessons();
        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));
        assertThat(lan.next("hello").path("version")).isEqualTo(draft.at("/revision/rowVersion"));
        Page minh = instances.open(1, ticket(draft, ADMIN));

        JsonNode seenByLan = lan.next("people", names(INSTRUCTOR, ADMIN));
        assertThat(seenByLan.at("/people/0/me").asBoolean()).isTrue();
        assertThat(seenByLan.at("/people/1/me").asBoolean()).isFalse();
        minh.next("people", names(INSTRUCTOR, ADMIN));

        minh.say(Map.of("t", "at", "lesson", lessonId(draft, 0, 1)));
        lan.next("people", message -> message.at("/people/1/lessons/0").asLong() == lessonId(draft, 0, 1));

        minh.close();
        lan.next("people", names(INSTRUCTOR));
        lan.close();
    }

    @Test
    void twoTabsOfOnePersonAreOneName() {
        JsonNode draft = threeLessons();
        Page first = instances.open(0, ticket(draft, INSTRUCTOR));
        Page second = instances.open(1, ticket(draft, INSTRUCTOR));
        first.say(Map.of("t", "at", "lesson", lessonId(draft, 0, 0)));
        second.say(Map.of("t", "at", "lesson", lessonId(draft, 1, 0)));

        JsonNode people = first.next("people", message -> message.at("/people/0/lessons").size() == 2);

        assertThat(people.path("people")).hasSize(1);
        first.close();
        second.close();
    }

    @Test
    void aPageThatFallsSilentDisappearsForTheOthers() {
        JsonNode draft = threeLessons();
        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));
        Page minh = instances.open(1, ticket(draft, ADMIN));
        lan.next("people", names(INSTRUCTOR, ADMIN));

        minh.fallSilent();

        lan.next("people", names(INSTRUCTOR));
        lan.close();
    }

    @Test
    void peopleOfAnotherDraftAreNotShown() {
        JsonNode draft = threeLessons();
        JsonNode other = threeLessons();
        Page elsewhere = instances.open(1, ticket(other, ADMIN));
        elsewhere.next("people", names(ADMIN));

        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));

        lan.next("people", names(INSTRUCTOR));
        lan.close();
        elsewhere.close();
    }

    // ---- vừa lưu ---------------------------------------------------------------------------------

    @Test
    void aSaveIsAnnouncedOnBothInstancesAndARefusedOneIsNot() {
        JsonNode draft = threeLessons();
        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));
        Page minh = instances.open(1, ticket(draft, ADMIN));
        minh.next("hello");

        JsonNode saved = saveFirstLesson(draft, INSTRUCTOR, "Chữ mới");

        long version = saved.at("/revision/rowVersion").asLong();
        assertThat(lan.next("saved").path("version").asLong()).isEqualTo(version);
        assertThat(minh.next("saved").path("version").asLong()).isEqualTo(version);

        api.error(ADMIN, put(draft, body -> body.put("title", "Trang cũ")), "LEARNING-CONFLICT");
        JsonNode again = saveFirstLesson(saved, INSTRUCTOR, "Chữ mới hơn");
        assertThat(minh.next("saved").path("version")).isEqualTo(again.at("/revision/rowVersion"));
        lan.close();
        minh.close();
    }

    @Test
    void afterItsInstanceRestartsAPageReconnectsAndLearnsTheVersionItMissed() {
        JsonNode draft = threeLessons();
        Page minh = instances.open(1, ticket(draft, ADMIN));
        minh.next("hello");

        instances.stop(1);
        assertThat(minh.closeStatus()).isNotEqualTo(1000);
        JsonNode saved = saveFirstLesson(draft, INSTRUCTOR, "Lưu lúc máy chủ kia tắt");
        Page elsewhere = instances.open(0, ticket(draft, ADMIN));
        assertThat(elsewhere.next("hello").path("version")).isEqualTo(saved.at("/revision/rowVersion"));

        instances.start(1);
        Page back = instances.open(1, ticket(draft, ADMIN));
        JsonNode later = saveFirstLesson(saved, INSTRUCTOR, "Lưu sau khi máy chủ trở lại");
        assertThat(back.next("saved").path("version")).isEqualTo(later.at("/revision/rowVersion"));
        elsewhere.close();
        back.close();
    }

    @Test
    void ofTwoInstancesSavingOneLessonFromTheSameVersionExactlyOneSucceeds() throws Exception {
        JsonNode draft = threeLessons();
        LessonRequest request = json.treeToValue(lessonBody(draft, 0, 0, text("Cùng lúc")), LessonRequest.class);
        CyclicBarrier start = new CyclicBarrier(2);
        List<CompletableFuture<String>> saves = List.of(0, 1).stream()
            .map(instance -> CompletableFuture.supplyAsync(() -> saveOn(instance, draft, request, start))).toList();

        assertThat(saves).extracting(CompletableFuture::join).containsExactlyInAnyOrder("saved", "LEARNING-CONFLICT");
    }

    private String saveOn(int instance, JsonNode draft, LessonRequest request, CyclicBarrier start) {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
            Jwt.withTokenValue("t").header("alg", "none").subject(INSTRUCTOR).build(), List.of()));
        try {
            start.await();
            instances.bean(instance, LearningContentService.class)
                .saveLesson(courseId(draft), revisionId(draft), lessonId(draft, 0, 0), request);
            return "saved";
        } catch (BusinessException refused) {
            return refused.getResponseCode().getCode();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    // ---- đang sửa mô phỏng luồng -----------------------------------------------------------------

    /** Bài đầu có một khối chữ và một khối Mô phỏng luồng. */
    private JsonNode withFlow() {
        return api.ok(INSTRUCTOR, putLesson(threeLessons(), 0, 0, lesson -> ((ArrayNode) lesson.path("blocks"))
            .add(json.valueToTree(RoleplayFixtures.block(null)))));
    }

    private static long flow(JsonNode draft) {
        return draft.at("/chapters/0/lessons/0/blocks/1/block/id").asLong();
    }

    private JsonNode take(JsonNode draft, String user, boolean takeOver) {
        return api.ok(user, api.post(Map.of("takeOver", takeOver), MARK, courseId(draft), revisionId(draft),
            flow(draft)));
    }

    private Predicate<JsonNode> marked(String... users) {
        List<String> expected = List.of(users).stream().map(this::fullName).toList();
        return message -> message.path("marks").findValuesAsText("name").equals(expected);
    }

    @Test
    void oneNameIsOnAFlowForEverybodyUntilItIsGivenUp() {
        JsonNode draft = withFlow();
        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));
        Page minh = instances.open(1, ticket(draft, ADMIN));
        minh.next("marks", marked());

        assertThat(take(draft, INSTRUCTOR, false).path("mine").asBoolean()).isTrue();
        JsonNode seen = minh.next("marks", marked(INSTRUCTOR)).at("/marks/0");
        assertThat(seen.path("block").asLong()).isEqualTo(flow(draft));
        assertThat(seen.path("lesson").asLong()).isEqualTo(lessonId(draft, 0, 0));
        assertThat(seen.path("me").asBoolean()).isFalse();
        assertThat(lan.next("marks", marked(INSTRUCTOR)).at("/marks/0/me").asBoolean()).isTrue();

        JsonNode refused = take(draft, ADMIN, false);
        assertThat(refused.path("mine").asBoolean()).isFalse();
        assertThat(refused.path("name").asText()).isEqualTo(fullName(INSTRUCTOR));
        // Người đến sau trả dấu không được làm mất dấu của người đang sửa.
        api.ok(ADMIN, ApiClient.delete(MARK, courseId(draft), revisionId(draft), flow(draft)));
        assertThat(take(draft, INSTRUCTOR, false).path("mine").asBoolean()).isTrue();

        Page late = instances.open(1, ticket(draft, ADMIN));
        late.next("marks", marked(INSTRUCTOR));
        api.ok(INSTRUCTOR, ApiClient.delete(MARK, courseId(draft), revisionId(draft), flow(draft)));
        minh.next("marks", marked());
        List.of(lan, minh, late).forEach(Page::close);
    }

    @Test
    void aMarkNobodyRenewsEndsByItselfAndTheHolderCanStillSave() {
        JsonNode draft = withFlow();
        Page minh = instances.open(1, ticket(draft, ADMIN));
        take(draft, INSTRUCTOR, false);
        minh.next("marks", marked(INSTRUCTOR));

        jdbc.update("update learning_hub.draft_block_marks set expires_at = now() where block_id = ?", flow(draft));
        minh.next("marks", marked());

        saveFirstLesson(draft, INSTRUCTOR, "Vẫn lưu được vì chưa ai đổi bài");
        minh.close();
    }

    @Test
    void aManagerTakesAFlowOverAndTheOldHoldersRenewalDoesNotTakeItBack() {
        JsonNode draft = withFlow();
        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));
        take(draft, INSTRUCTOR, false);
        assertThat(take(draft, ADMIN, false).path("canTakeOver").asBoolean()).isTrue();

        assertThat(take(draft, ADMIN, true).path("mine").asBoolean()).isTrue();

        assertThat(lan.next("marks", marked(ADMIN)).at("/marks/0/me").asBoolean()).isFalse();
        JsonNode renewal = take(draft, INSTRUCTOR, false);
        assertThat(renewal.path("mine").asBoolean()).isFalse();
        assertThat(renewal.path("name").asText()).isEqualTo(fullName(ADMIN));
        lan.close();
    }

    @Test
    void takingAndRenewingAMarkDoesNotWaitForTheSharedWriteLock() {
        JsonNode draft = withFlow();
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            writeLock.acquire();
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                take(draft, INSTRUCTOR, false);
                take(draft, INSTRUCTOR, false);
            });
        });
    }

    @Test
    void onlyAFlowOfThisDraftCanBeMarkedAndOnlyByThoseWhoMayWrite() {
        JsonNode draft = withFlow();
        long text = draft.at("/chapters/0/lessons/0/blocks/0/block/id").asLong();
        api.error(INSTRUCTOR, api.post(Map.of("takeOver", false), MARK, courseId(draft), revisionId(draft), text),
            "LEARNING-NOT_FOUND");
        api.error(INSTRUCTOR, api.post(Map.of("takeOver", false), MARK, courseId(draft), revisionId(draft),
            flow(withFlow())), "LEARNING-NOT_FOUND");
        api.http(LEARNER, api.post(Map.of("takeOver", false), MARK, courseId(draft), revisionId(draft), flow(draft)),
            403, "CORE-ACCESS_DENIED");
    }

    // ---- vé và quyền -----------------------------------------------------------------------------

    @Test
    void aTicketWorksOnceForItsOwnDraftAndOnlyForAShortTime() {
        JsonNode draft = threeLessons();
        String ticket = ticket(draft, INSTRUCTOR);
        Page lan = instances.open(1, ticket);
        assertThatThrownBy(() -> instances.open(0, ticket)).hasMessage("handshake refused");
        assertThatThrownBy(() -> instances.open(0, "not-a-ticket")).hasMessage("handshake refused");

        String late = ticket(draft, INSTRUCTOR);
        jdbc.update("update learning_hub.draft_editing_tickets set expires_at = now()");
        assertThatThrownBy(() -> instances.open(0, late)).hasMessage("handshake refused");

        String foreign = ticket(draft, INSTRUCTOR);
        assertThatThrownBy(() -> instances.open(0, foreign, "http://evil.test")).hasMessage("handshake refused");
        lan.close();
    }

    @Test
    void theDatabaseNeverHoldsAUsableTicket() {
        String ticket = ticket(threeLessons(), INSTRUCTOR);

        assertThat(jdbc.queryForList("select ticket_hash from learning_hub.draft_editing_tickets", String.class))
            .isNotEmpty().doesNotContain(ticket);
    }

    @Test
    void withoutTheRightToWriteThereIsNoTicket() {
        JsonNode draft = threeLessons();

        api.http(null, ticketRequest(draft, LEARNER, "s"), 403, "CORE-ACCESS_DENIED");

        publish(draft);
        api.error(null, ticketRequest(draft, INSTRUCTOR, "s"), "LEARNING-CONFLICT");
    }

    @Test
    void signingOutClosesThatSessionOnly() {
        JsonNode draft = threeLessons();
        String ended = UUID.randomUUID().toString();
        Page left = instances.open(0, ticket(draft, INSTRUCTOR, ended));
        Page stays = instances.open(1, ticket(draft, INSTRUCTOR));

        jdbc.update("""
            insert into learning_hub.revoked_sessions(session_id, user_id, expires_at)
            values (?, ?, now() + interval '1 hour')
            """, ended, INSTRUCTOR);

        assertThat(left.closeStatus()).isEqualTo(4401);
        assertThat(stays.open()).isTrue();
        stays.close();
    }

    @Test
    void losingTheCourseClosesTheConnectionAndTheNameGoes() {
        JsonNode draft = threeLessons();
        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));
        Page minh = instances.open(1, ticket(draft, ADMIN));
        minh.next("people", names(INSTRUCTOR, ADMIN));

        setInstructorRole(false);
        try {
            assertThat(lan.closeStatus()).isEqualTo(4403);
            minh.next("people", names(ADMIN));
        } finally {
            setInstructorRole(true);
        }
        minh.close();
    }

    private void setInstructorRole(boolean active) {
        jdbc.update("""
            update learning_hub.user_roles set active = ?
            where user_id = ? and role_id = (select role_id from learning_hub.roles where code = 'INSTRUCTOR')
            """, active, INSTRUCTOR);
    }

    @Test
    void publishingEndsTheChannelOfThatDraft() {
        JsonNode draft = threeLessons();
        Page lan = instances.open(0, ticket(draft, INSTRUCTOR));
        lan.next("hello");

        publish(draft);

        assertThat(lan.closeStatus()).isEqualTo(4409);
    }

    // ---- gõ chung đang tắt -----------------------------------------------------------------------

    /** Tắt cờ thì khối lưu theo version như trước, và văn bản cũ bị bỏ để lần bật sau không đè lên nội dung mới. */
    @Test
    void withTheSwitchOffTextIsSavedByVersionAndLeftoverLiveTextIsDropped() {
        JsonNode draft = threeLessons();
        JsonNode lesson = lesson(draft, 0, 0);
        long block = draft.at("/chapters/0/lessons/0/blocks/0/block/id").asLong();
        JsonNode opened = api.ok(INSTRUCTOR, ApiClient.get(REVISION + "/blocks/{b}/text", courseId(draft),
            revisionId(draft), block));
        assertThat(opened.path("live").asBoolean()).isFalse();
        jdbc.update("""
            insert into learning_hub.draft_texts(block_id, lesson_id, revision_id, schema_version, state, last_number,
                size_bytes, updated_by)
            values (?, ?, ?, 1, 'x', 3, 1, ?)
            """, block, lesson.path("id").asLong(), revisionId(draft), ADMIN);

        JsonNode saved = saveFirstLesson(draft, INSTRUCTOR, "Lưu theo version");

        assertThat(saved.toString()).contains("Lưu theo version");
        assertThat(jdbc.queryForObject("select count(*) from learning_hub.draft_texts where block_id = ?",
            Integer.class, block)).isZero();
    }

    @Test
    void aPageThatFloodsIsCutOff() {
        Page lan = instances.open(0, ticket(threeLessons(), INSTRUCTOR));
        for (int i = 0; i < 40 && lan.open(); i++) {
            lan.say(Map.of("t", "at"));
        }
        assertThat(lan.closeStatus()).isEqualTo(1008);
    }
}
