package vn.com.coreacademy.assistant.drafting;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.ItemStatus;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.QuizType;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.ReviewPolicy;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.ScoreMethod;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.ScoringMode;
import vn.com.coreacademy.assessment.constants.AssessmentCodes.SelectionMode;
import vn.com.coreacademy.assessment.constants.AssessmentLimits;
import vn.com.coreacademy.assessment.dto.AssessmentRequests.OptionInput;
import vn.com.coreacademy.assessment.dto.AssessmentRequests.PoolItem;
import vn.com.coreacademy.assessment.dto.AssessmentRequests.PoolRequest;
import vn.com.coreacademy.assessment.dto.AssessmentRequests.QuestionRequest;
import vn.com.coreacademy.assessment.dto.AssessmentRequests.QuizRequest;
import vn.com.coreacademy.assessment.dto.DraftExamRequest;
import vn.com.coreacademy.assessment.service.CourseExamService;
import vn.com.coreacademy.assessment.service.QuestionService;
import vn.com.coreacademy.assistant.course.CourseDraftService;
import vn.com.coreacademy.assistant.course.GenerationAllowance;
import vn.com.coreacademy.assistant.course.GenerationSchemas;
import vn.com.coreacademy.assistant.drafting.CourseDraftingRepository.DraftingStepRow;
import vn.com.coreacademy.assistant.drafting.CourseDraftingRepository.SessionRow;
import vn.com.coreacademy.assistant.drafting.DraftingViews.BasicsConfirm;
import vn.com.coreacademy.assistant.drafting.DraftingViews.DraftQuestion;
import vn.com.coreacademy.assistant.drafting.DraftingViews.OutlineConfirm;
import vn.com.coreacademy.assistant.drafting.DraftingViews.RulesConfirm;
import vn.com.coreacademy.assistant.drafting.DraftingViews.SessionView;
import vn.com.coreacademy.assistant.drafting.DraftingViews.StepView;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.identity.constants.RoleCodes;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Actor;
import vn.com.coreacademy.learning.dto.LearningDetails.CourseDetail;
import vn.com.coreacademy.learning.dto.LearningRequests.DraftContent;
import vn.com.coreacademy.learning.dto.LearningRequests.DraftRequest;
import vn.com.coreacademy.learning.dto.LearningRequests.StructureRequest;
import vn.com.coreacademy.learning.dto.LearningViews.CourseLessonView;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.service.LearningAccessPolicy;
import vn.com.coreacademy.learning.service.LearningContentService;
import vn.com.coreacademy.security.SecurityContextUtils;

/**
 * The drafting sessions a Trợ lý ngoài drives (ADR 0004): it proposes the course one step at a time and the author
 * confirms each step on the page. Only roles that manage courses may use it, and the owner unit is decided here, never
 * by the model or a later request. Confirming step 1 creates the draft course through the course service's own create
 * path, so its checks (scope, code) apply as on the page. Sessions of the in-house assistant, which no longer drafts,
 * stay in the tables but answer as missing: their drafts are ordinary drafts now.
 */
@Service
@RequiredArgsConstructor
public class CourseDraftingService {
    /** Where a confirmed outline keeps its lesson notes in the step's proposal. */
    static final String LESSON_NOTES = "lessonNotes";
    /** The code of the refusal when the user already has the most Trợ lý ngoài sessions going. */
    public static final String TOO_MANY_ACTIVE = "TOO_MANY_ACTIVE";
    private static final Set<String> ADMINS = Set.of(RoleCodes.SUPER_ADMIN, RoleCodes.ADMIN);
    // The final exam step 3 creates gets the defaults the page's own new final exam form offers.
    private static final String FINAL_EXAM_TITLE = "Thi cuối khóa";
    private static final int FINAL_EXAM_MINUTES = 15;
    private static final BigDecimal FINAL_EXAM_PASS_PERCENT = BigDecimal.valueOf(70);
    private static final int FINAL_EXAM_ATTEMPTS = 3;

    private final CourseDraftingRepository drafting;
    private final LearningAccessPolicy access;
    private final GenerationAllowance allowance;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final LearningContentService courses;
    private final Validator validator;
    private final QuestionService questions;
    private final CourseExamService exams;
    private final LearningIdentityService identity;

    /**
     * {@code start_course_drafting} of a Trợ lý ngoài, as the caller (the connection's user). An instructor drafts for
     * their own unit; an admin too, when it is inside their scope. The server never receives the document, only
     * {@code sourceName} to show. Step 1 waits in {@code proposing} for the {@code propose_step} tool. A user has at
     * most {@code maxActive} such sessions going at once; one stopped, finished or filled by hand frees its place.
     */
    public SessionView startExternal(String sourceName, int maxActive) {
        String userId = SecurityContextUtils.getUserId();
        Actor actor = identity.actor(userId);
        requireManager(actor);
        long ownerOrgId = ownerOrg(actor);
        String name = blankToNull(sourceName);
        if (name == null || name.length() > GenerationSchemas.MAX_TITLE) {
            throw BusinessException.validation("source_name", "INVALID_LENGTH",
                "Tên tài liệu từ 1 đến " + GenerationSchemas.MAX_TITLE + " ký tự.");
        }
        long sessionId = transaction.execute(status -> {
            // The allowance lock serialises the user's starts, so two cannot both take the last place.
            allowance.lock(userId);
            if (drafting.activeExternalSessions(userId) >= maxActive) {
                throw BusinessException.validation("session", TOO_MANY_ACTIVE,
                    "Đã có " + maxActive + " phiên Trợ lý ngoài đang soạn; dừng hoặc hoàn tất một phiên trước.");
            }
            long created = drafting.insertExternalSession(userId, ownerOrgId, name);
            drafting.insertStep(created, DraftingStates.FIRST_STEP);
            return created;
        });

        return view(drafting.session(sessionId).orElseThrow());
    }

    /**
     * {@code stop_course_drafting}: the Trợ lý ngoài's part of the session ends (status manual). What it already proposed and what the author confirmed stay; a step still waiting for a proposal is the
     * author's to fill. A session already over is returned as it is.
     */
    public SessionView stopExternal(long sessionId) {
        requireManager(access.actor());
        owned(sessionId);
        return view(transaction.execute(status -> {
            SessionRow session = drafting.lockSession(sessionId).orElseThrow();
            if (open(session)) {
                drafting.stopProposing(sessionId);
                drafting.endAsManual(sessionId);
            }
            return drafting.session(sessionId).orElseThrow();
        }));
    }

    /** The unit a Trợ lý ngoài session of the caller is for: their own, as {@link #startExternal} decides it. */
    long externalOwnerOrg(Actor actor) {
        requireManager(actor);
        return ownerOrg(actor);
    }

    public SessionView get(long sessionId) {
        requireManager(access.actor());
        return view(owned(sessionId));
    }

    /** The caller's latest session of the course, so its edit page resumes at the right step; null when it has none. */
    public SessionView forCourse(long courseId) {
        requireManager(access.actor());
        return drafting.latestForCourse(courseId, SecurityContextUtils.getUserId()).map(this::view).orElse(null);
    }

    /**
     * Chốt bước: the step is saved with what is on the page now ({@code body}) and the next one is queued. Only the
     * current step, once proposed (or filled by hand), may be confirmed; confirming step 1 again after it
     * created the draft returns the session as it is.
     */
    public SessionView confirm(long sessionId, int step, JsonNode body) {
        requireManager(access.actor());
        owned(sessionId);
        return switch (step) {
            case DraftingStates.BASICS_STEP -> confirmBasicsStep(sessionId, body);
            case DraftingStates.OUTLINE_STEP -> {
                OutlineConfirm outline = checked(body, OutlineConfirm.class, "draft");
                yield view(transaction.execute(status -> confirmOutline(sessionId, outline)));
            }
            case DraftingStates.RULES_STEP -> {
                RulesConfirm rules = checked(body, RulesConfirm.class, "draft");
                yield view(transaction.execute(status -> confirmRules(sessionId, rules)));
            }
            case DraftingStates.AUDIENCE_STEP -> view(transaction.execute(status -> confirmAudience(sessionId)));
            default -> throw notReady();
        };
    }

    private SessionView confirmBasicsStep(long sessionId, JsonNode body) {
        BasicsConfirm basics = checked(body, BasicsConfirm.class, "course");
        try {
            return view(transaction.execute(status -> confirmBasics(sessionId, basics)));
        } catch (BusinessException exception) {
            if (exception.getResponseCode() != LearningResponseCode.DUPLICATE) {
                throw exception;
            }
            proposeFreeCode(sessionId, basics.course().code().strip());
            throw BusinessException.field(LearningResponseCode.DUPLICATE, "course.code", "DUPLICATE",
                "Mã khóa học đã có. Trợ lý đã đề xuất mã mới.");
        }
    }

    /**
     * The confirmed code was taken and the create rolled back: in a transaction of its own, step 1 proposes a free code
     * (also when it holds no proposal, so the page still offers it). Nothing is written when step 1 stopped being
     * current meanwhile (another confirm went through).
     */
    private void proposeFreeCode(long sessionId, String taken) {
        String code = ExternalProposals.freeCode(drafting);
        transaction.executeWithoutResult(status -> {
            SessionRow session = drafting.lockSession(sessionId).orElseThrow();
            if (session.courseId() == null && isCurrent(session, DraftingStates.BASICS_STEP)) {
                drafting.proposeCode(sessionId, DraftingStates.BASICS_STEP, code,
                    "Mã " + taken + " đã có; trợ lý đề xuất mã " + code + ".");
            }
        });
    }

    /**
     * The draft course is created for the session's own unit, never for one the body names: the unit was decided and
     * checked when the session started. A confirm once the draft exists returns the session as it is.
     */
    private SessionRow confirmBasics(long sessionId, BasicsConfirm basics) {
        SessionRow session = drafting.lockSession(sessionId).orElseThrow();
        if (session.courseId() != null) {
            return session;
        }
        requireCurrent(session, DraftingStates.BASICS_STEP);
        if (!basics.course().ownerOrgId().equals(session.ownerOrgId())) {
            throw BusinessException.validation("course.ownerOrgId", "OWNER_MISMATCH",
                "Khóa học được tạo cho đơn vị đã chọn khi bắt đầu soạn; không đổi đơn vị ở bước này.");
        }

        CourseDetail created = courses.create(basics.course());
        drafting.linkCourse(sessionId, created.course().id(), created.revision().id(), DraftingStates.OUTLINE_STEP);
        drafting.confirmStep(sessionId, DraftingStates.BASICS_STEP);
        keepConfirmed(sessionId, DraftingStates.BASICS_STEP, ExternalConfirmed.basics(basics.course()));
        drafting.insertStep(sessionId, DraftingStates.OUTLINE_STEP);

        return drafting.session(sessionId).orElseThrow();
    }

    /**
     * Chốt bước 2: the page's draft is saved through the course service, so its checks apply as with "Lưu nháp". It
     * takes what is on the page, lesson content the author already wrote included (the assistant writes none: its
     * proposal has no content field); lessons left empty never block the step (only publishing checks content). When a
     * proposed lesson is among the saved ones the revision is marked as AI made, so publishing asks the author to
     * confirm the review; each such lesson's description and source stay on the session by saved lesson id (lessons
     * have no description of their own). Step 3 is queued.
     */
    private SessionRow confirmOutline(long sessionId, OutlineConfirm outline) {
        int step = DraftingStates.OUTLINE_STEP;
        SessionRow session = drafting.lockSession(sessionId).orElseThrow();
        DraftingStepRow row = requireCurrent(session, step);
        JsonNode proposal = row.proposal() == null ? null : read(row.proposal(), new TypeReference<JsonNode>() { });

        CourseDetail saved = save(session, outline.draft(), outline.structure());
        ArrayNode notes = lessonNotes(proposal, proposedLessons(proposal), saved);
        if (!notes.isEmpty()) {
            drafting.markAiGenerated(session.revisionId());
        }
        drafting.confirmOutline(sessionId, step, write(notes));
        keepConfirmed(sessionId, step, ExternalConfirmed.outline(saved));
        drafting.advance(sessionId, DraftingStates.RULES_STEP);
        drafting.insertStep(sessionId, DraftingStates.RULES_STEP);

        return drafting.session(sessionId).orElseThrow();
    }

    /**
     * Chốt bước 3, all or nothing: the page's draft is saved (completion rules, bonus points), the kept questions are
     * created in the course's question bank with the chosen competency, and a new fixed final exam of exactly those
     * questions is created and selected to complete the course, through the same exam service as the page. Questions
     * the author removed are never created; before this they lived only in the session. Kept proposals mark the
     * revision as AI made. Step 4 is queued.
     */
    private SessionRow confirmRules(long sessionId, RulesConfirm rules) {
        int step = DraftingStates.RULES_STEP;
        SessionRow session = drafting.lockSession(sessionId).orElseThrow();
        DraftingStepRow row = requireCurrent(session, step);
        DraftContent draft = rules.content();
        List<DraftQuestion> kept = rules.questions();
        if (!kept.isEmpty() && rules.competencyId() == null) {
            throw BusinessException.validation("competencyId", "REQUIRED",
                "Chọn năng lực cho các câu hỏi trước khi chốt bước này.");
        }
        if (!kept.isEmpty() && draft.programId() == null) {
            throw BusinessException.validation("draft.programId", "REQUIRED",
                "Chọn chương trình đào tạo để tạo bài kiểm tra từ các câu hỏi.");
        }

        CourseDetail saved = save(session, rules.draft(), rules.structure());
        if (!kept.isEmpty()) {
            // The bank of a course is its saved programme's, so the draft is saved before the questions are created.
            List<PoolItem> pool = new ArrayList<>();
            for (DraftQuestion question : kept) {
                long questionId = questions.create(new QuestionRequest(session.courseId(), null,
                    rules.competencyId(), null, question.type(), question.content().strip(),
                    blankToNull(question.explanation()), question.difficulty(), BigDecimal.ONE, ItemStatus.ACTIVE,
                    question.options().stream().map(option -> new OptionInput(null, option.content().strip(),
                        option.correct())).toList())).id();
                pool.add(new PoolItem(questionId, pool.size(), null));
            }
            exams.save(session.courseId(), session.revisionId(), new DraftExamRequest(null, null, null,
                saved.finalQuizId(), finalExam(session.courseId(), draft.title(), pool.size()),
                new PoolRequest(pool)));
            if (row.proposal() != null) {
                drafting.markAiGenerated(session.revisionId());
            }
        }
        drafting.confirmStep(sessionId, step);
        keepConfirmed(sessionId, step, ExternalConfirmed.rules(rules));
        drafting.advance(sessionId, DraftingStates.AUDIENCE_STEP);
        drafting.insertStep(sessionId, DraftingStates.AUDIENCE_STEP);

        return drafting.session(sessionId).orElseThrow();
    }

    /**
     * Chốt bước 4 ends the flow and stores nothing on the course: the proposed targets only filled the page's assign
     * form, and assigning, sharing and publishing stay the author's own actions (publishing still asks to confirm the
     * review of AI content). The body is ignored: whatever the page holds for step 4 is saved by publishing, not here.
     */
    private SessionRow confirmAudience(long sessionId) {
        int step = DraftingStates.AUDIENCE_STEP;
        SessionRow session = drafting.lockSession(sessionId).orElseThrow();
        requireCurrent(session, step);
        drafting.confirmStep(sessionId, step);
        keepConfirmed(sessionId, step, ExternalConfirmed.audience());
        drafting.finish(sessionId);

        return drafting.session(sessionId).orElseThrow();
    }

    /**
     * "Đề xuất lại": the session's current step waits for its next {@code propose_step}, its last proposal dropped; the
     * other steps and the draft course stay as they are, and the page writes the new proposal into that step's fields
     * only. Only the current step can be: a new proposal for a confirmed step would reach no form and no "Đã chốt".
     * Neither can a step being proposed or filled by hand, or one of a session that is over. A step that has used every
     * attempt is left to the author.
     */
    public SessionView proposeAgain(long sessionId, int step) {
        requireManager(access.actor());
        owned(sessionId);
        return view(transaction.execute(status -> {
            SessionRow session = drafting.lockSession(sessionId).orElseThrow();
            if (open(session) && session.currentStep() != step) {
                throw BusinessException.validation("step", "INVALID_STATE",
                    "Chỉ đề xuất lại được bước đang soạn; bước đã chốt giữ nguyên như đã lưu.");
            }
            DraftingStepRow row = stepRow(sessionId, step);
            if (!open(session) || row == null || !DraftingStates.PROPOSED.equals(row.state())) {
                throw BusinessException.validation("step", "INVALID_STATE",
                    "Bước này không đề xuất lại được lúc này.");
            }
            if (row.attempts() >= CourseDraftService.MAX_STEP_ATTEMPTS) {
                throw BusinessException.validation("step", "REPROPOSE_LIMIT",
                    "Bước này đã được đề xuất lại quá nhiều lần, hãy tự điền.");
            }
            drafting.reopenStep(sessionId, step);
            return drafting.session(sessionId).orElseThrow();
        }));
    }

    /**
     * "Dừng": the page no longer waits for the Trợ lý ngoài. A step that still holds a proposal keeps it, one with
     * nothing yet is the author's to fill (and confirm as usual); the session goes on. With nothing being proposed it
     * changes nothing.
     */
    public SessionView stop(long sessionId) {
        requireManager(access.actor());
        owned(sessionId);
        return view(transaction.execute(status -> {
            drafting.lockSession(sessionId).orElseThrow();
            drafting.stopProposing(sessionId);
            return drafting.session(sessionId).orElseThrow();
        }));
    }

    /** The exam the page would create with its defaults, fixed to the kept questions. */
    private static QuizRequest finalExam(long courseId, String courseTitle, int questionCount) {
        String title = courseTitle == null || courseTitle.isBlank() ? FINAL_EXAM_TITLE
            : FINAL_EXAM_TITLE + ": " + courseTitle.strip();
        return new QuizRequest(courseId, title.substring(0, Math.min(title.length(), AssessmentLimits.MAX_QUIZ_TITLE)),
            null, QuizType.FINAL_EXAM, SelectionMode.FIXED, questionCount, true, true, FINAL_EXAM_MINUTES, null, null,
            0, FINAL_EXAM_PASS_PERCENT, ScoringMode.ALL_OR_NOTHING, ScoreMethod.BEST, ReviewPolicy.AFTER_SUBMIT,
            FINAL_EXAM_ATTEMPTS, 0, false, true);
    }

    /**
     * The page sends only the structure, so lessons colleagues write meanwhile are left alone; a structure somebody
     * changed since refuses the confirm and the proposal stays. A page of the release before sends the whole draft.
     */
    private CourseDetail save(SessionRow session, DraftRequest draft, StructureRequest structure) {
        if (structure == null) {
            return courses.saveDraft(session.courseId(), session.revisionId(), draft);
        }
        courses.saveStructure(session.courseId(), session.revisionId(), structure);
        return courses.get(session.courseId(), session.revisionId());
    }

    private static List<JsonNode> proposedLessons(JsonNode proposal) {
        List<JsonNode> lessons = new ArrayList<>();
        if (proposal != null) {
            proposal.path("chapters").forEach(chapter -> chapter.path("lessons").forEach(lessons::add));
        }

        return lessons;
    }

    /**
     * Each saved lesson that came from the proposal, with the proposal's description and source section: matched by
     * title first, then, for a lesson the author renamed, by its place in the outline. Lessons the author added get
     * none.
     */
    private ArrayNode lessonNotes(JsonNode proposal, List<JsonNode> proposed, CourseDetail saved) {
        ArrayNode notes = json.createArrayNode();
        if (proposal == null) {
            return notes;
        }
        List<List<JsonNode>> byPlace = new ArrayList<>();
        proposal.path("chapters").forEach(chapter -> {
            List<JsonNode> lessons = new ArrayList<>();
            chapter.path("lessons").forEach(lessons::add);
            byPlace.add(lessons);
        });
        Set<JsonNode> used = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<Long, JsonNode> matched = new HashMap<>();
        List<CourseLessonView> savedLessons = new ArrayList<>();
        saved.chapters().forEach(chapter -> chapter.lessons().forEach(lesson -> savedLessons.add(lesson.lesson())));
        for (CourseLessonView lesson : savedLessons) {
            proposed.stream().filter(candidate -> !used.contains(candidate))
                .filter(candidate -> candidate.path("title").asText().strip().equals(lesson.title().strip()))
                .findFirst().ifPresent(candidate -> {
                    used.add(candidate);
                    matched.put(lesson.id(), candidate);
                });
        }
        for (int c = 0; c < saved.chapters().size() && c < byPlace.size(); c++) {
            var lessons = saved.chapters().get(c).lessons();
            for (int l = 0; l < lessons.size() && l < byPlace.get(c).size(); l++) {
                JsonNode candidate = byPlace.get(c).get(l);
                long lessonId = lessons.get(l).lesson().id();
                if (!matched.containsKey(lessonId) && !used.contains(candidate)) {
                    used.add(candidate);
                    matched.put(lessonId, candidate);
                }
            }
        }
        for (CourseLessonView lesson : savedLessons) {
            JsonNode from = matched.get(lesson.id());
            if (from != null) {
                notes.addObject().put("lessonId", lesson.id())
                    .put("description", from.path("description").asText())
                    .put("sourceSection", from.path("sourceSection").asText());
            }
        }

        return notes;
    }

    /** The Trợ lý ngoài reads back what the author confirmed. */
    private void keepConfirmed(long sessionId, int step, ObjectNode values) {
        drafting.setConfirmed(sessionId, step, write(values));
    }

    private DraftingStepRow stepRow(long sessionId, int step) {
        return drafting.steps(sessionId).stream().filter(row -> row.stepNo() == step).findFirst().orElse(null);
    }

    /** The Trợ lý ngoài may still propose for the session. */
    private static boolean open(SessionRow session) {
        return DraftingStates.ACTIVE.equals(session.status());
    }

    private static boolean isCurrent(SessionRow session, int step) {
        return open(session) && session.currentStep() == step;
    }

    /**
     * The step may be confirmed now: it is the current step of an active session (after step 1, one with its draft
     * course) and it was proposed or is filled by hand. Returns the step.
     */
    private DraftingStepRow requireCurrent(SessionRow session, int step) {
        DraftingStepRow row = stepRow(session.id(), step);
        boolean hasCourse = step == DraftingStates.BASICS_STEP || session.courseId() != null;
        if (!isCurrent(session, step) || !hasCourse || !confirmable(row)) {
            throw notReady();
        }

        return row;
    }

    private static boolean confirmable(DraftingStepRow step) {
        return step != null && Set.of(DraftingStates.PROPOSED, DraftingStates.MANUAL).contains(step.state());
    }

    private static BusinessException notReady() {
        return BusinessException.validation("step", "INVALID_STATE", "Bước này chưa sẵn sàng để chốt.");
    }

    /** A confirm body, checked with the course rules of what it carries; errors name the field under {@code field}. */
    private <T> T checked(JsonNode body, Class<T> type, String field) {
        T value;
        try {
            value = json.treeToValue(body == null ? json.createObjectNode() : body, type);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw BusinessException.validation(field, "INVALID_FORMAT", "Kiểu dữ liệu hoặc giá trị không hợp lệ.");
        }
        Set<ConstraintViolation<T>> violations = validator.validate(value);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }

        return value;
    }

    // ---- checks ----------------------------------------------------------------------------------------------------

    private static void requireManager(Actor actor) {
        DraftingRoles.require(actor);
    }

    /** The caller's own unit; an admin's must also be inside their scope. */
    private long ownerOrg(Actor actor) {
        Long own = actor.person().orgId();
        if (own == null) {
            throw BusinessException.validation("ownerOrgId", "NO_UNIT", "Tài khoản chưa thuộc đơn vị nào.");
        }
        if (actor.grants().stream().anyMatch(grant -> ADMINS.contains(grant.roleCode()))) {
            access.requireManage(actor, own, null, null);
        }

        return own;
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    SessionRow owned(long sessionId) {
        // A session of someone else answers the same as a missing one, so an id reveals nothing.
        return drafting.session(sessionId).filter(row -> row.ownerUserId().equals(SecurityContextUtils.getUserId()))
            .orElseThrow(() -> new BusinessException(ResponseCode.RESOURCE_NOT_FOUND));
    }

    // ---- views -----------------------------------------------------------------------------------------------------

    private SessionView view(SessionRow row) {
        List<StepView> steps = drafting.steps(row.id()).stream().map(this::stepView).toList();

        return new SessionView(row.id(), row.status(), row.currentStep(), row.courseId(), row.revisionId(), steps,
            row.createTime(), row.updateTime(), row.sourceName());
    }

    private StepView stepView(DraftingStepRow step) {
        List<String> notes = step.notes() == null ? List.of() : read(step.notes(), new TypeReference<>() { });
        JsonNode proposal = step.proposal() == null ? null : read(step.proposal(), new TypeReference<>() { });
        // A confirmed outline keeps its lesson notes beside the proposal; the view sends them as their own field.
        JsonNode lessonNotes = proposal instanceof ObjectNode object ? object.remove(LESSON_NOTES) : null;

        return new StepView(step.stepNo(), step.state(), proposal, notes, step.updateTime(), lessonNotes);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private <T> T read(String text, TypeReference<T> type) {
        try {
            return json.readValue(text, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
