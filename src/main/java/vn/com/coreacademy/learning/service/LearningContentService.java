package vn.com.coreacademy.learning.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.common.dto.FieldViolation;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.learning.constants.LearningCodes.AssetStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.AssetUsage;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.BlockType;
import vn.com.coreacademy.learning.constants.LearningCodes.BodyFormat;
import vn.com.coreacademy.learning.constants.LearningCodes.CatalogStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CompletionMode;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.LessonType;
import vn.com.coreacademy.learning.constants.LearningCodes.MediaMime;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.Requirement;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionState;
import vn.com.coreacademy.learning.constants.LearningLimits;
import vn.com.coreacademy.learning.dto.DraftSignal;
import vn.com.coreacademy.learning.dto.LearningDetails;
import vn.com.coreacademy.learning.dto.LearningRequests;
import vn.com.coreacademy.learning.dto.LearningViews;
import vn.com.coreacademy.learning.entity.AssignmentRecipient;
import vn.com.coreacademy.learning.entity.BlockAsset;
import vn.com.coreacademy.learning.entity.BusinessModule;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseAssessment;
import vn.com.coreacademy.learning.entity.CourseChapter;
import vn.com.coreacademy.learning.entity.CourseCompletionRule;
import vn.com.coreacademy.learning.entity.CourseEnrollment;
import vn.com.coreacademy.learning.entity.CourseLesson;
import vn.com.coreacademy.learning.entity.CourseObjective;
import vn.com.coreacademy.learning.entity.CourseRevision;
import vn.com.coreacademy.learning.entity.LearningAsset;
import vn.com.coreacademy.learning.entity.LearningRecord;
import vn.com.coreacademy.learning.entity.LessonBlock;
import vn.com.coreacademy.learning.entity.ProcessStep;
import vn.com.coreacademy.learning.entity.TrainingField;
import vn.com.coreacademy.learning.entity.TrainingProgram;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.mapper.LearningMapper;
import vn.com.coreacademy.learning.mapper.RoleplayModelJson;
import vn.com.coreacademy.learning.repository.LearningRepository;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LearningContentService {
    private final LearningRepository repository;
    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;
    private final LearningWriteLock writeLock;
    private final LearningMapper mapper;
    private final IdentityAuditService audit;
    private final List<LearningResourceExtension> resourceExtensions;
    private final LearningQuizDirectory quizzes;
    private final LearningScormDirectory scorm;
    private final LearningAiOwnership aiOwnership;
    private final LearningDraftTree tree;
    private final DraftTexts draftTexts;

    /**
     * Tạo định danh khóa và bản nháp đầu tiên; không lấy owner/actor từ payload.
     * Nếu payload có {@code draft} thì ghi luôn nội dung nháp trong cùng transaction; {@code draft.title} ưu tiên hơn {@code title}.
     */
    @Transactional
    public LearningDetails.CourseDetail create(LearningRequests.CreateCourse request) {
        // Bước 1: xác định caller và kiểm tra scope tổ chức/nhóm trước khi tạo tài nguyên.
        var actor = access.actor();
        writeLock.acquire();
        Long ownerTeamId = request.ownerTeamId();
        if (ownerTeamId == null
            && Objects.equals(actor.person().orgId(), request.ownerOrgId())
            && !access.canManage(actor, request.ownerOrgId(), null, actor.person().id())) {
            ownerTeamId = actor.person().teamId();
        }
        access.requireManage(actor, request.ownerOrgId(), ownerTeamId, actor.person().id());
        if (ownerTeamId != null
            && !identity.activeTeam(ownerTeamId).orgId().equals(request.ownerOrgId())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }

        // Bước 2: kiểm tra mã và INSERT dưới khóa đã lấy, giữ nguyên tử dù DB không có UNIQUE/FK.
        if (repository.courseCodeExists(request.code().strip())) {
            throw new BusinessException(LearningResponseCode.DUPLICATE);
        }
        Course course = new Course();
        course.setCode(request.code().strip());
        course.setOwnerOrgId(request.ownerOrgId());
        course.setOwnerTeamId(ownerTeamId);
        course.setOwnerUserId(actor.person().id());
        course.setLifecycleStatus(CourseStatus.ACTIVE);
        repository.save(course, actor.person().id());
        var draft = request.draft();
        String title = draft != null && draft.title() != null ? draft.title() : request.title();
        CourseRevision revision = newRevision(course, title, actor.person().id(), 1);
        if (draft != null) {
            // Cùng transaction với khóa mới: nội dung nháp lỗi thì rollback, không để lại khóa rỗng.
            applyDraft(course, revision, draft.withTitle(title), actor.person().id());
        }

        // Bước 3: lưu audit cùng transaction; flush để trả đúng rowVersion do JPA sinh.
        record(actor.person().id(), AuditAction.COURSE_CREATED, course);
        repository.flush();
        return authoredDetail(course, revision);
    }

    public LearningDetails.CourseDetail get(Long courseId, Long revisionId) {
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        access.requireWrite(actor, course);
        return authoredDetail(course, selectRevision(course, revisionId));
    }

    /**
     * PUT gửi cả cây draft; thứ tự lấy từ mảng payload. Chương/bài/khối có ID được sửa tại chỗ và chỉ ghi khi đổi,
     * không có ID là dòng mới, dòng không được gửi lại bị xóa (xem {@link LearningDraftTree}).
     */
    @Transactional
    public LearningDetails.CourseDetail saveDraft(Long courseId, Long revisionId,
                                                  LearningRequests.DraftRequest request) {
        // Bước 1: quyền được kiểm tra từ course thật, sau đó serialize ghi trước khi kiểm tra version.
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        access.requireManage(actor, course);
        writeLock.acquire();
        repository.refresh(course);
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        requireDraft(course, revision);
        version(revision, request.expectedVersion());
        draftTexts.requireNone(revisionId);

        // Bước 2: kiểm tra và thay cây draft bằng nội dung mới; khóa do AI viết giữ trạng thái từng bài.
        var aiBefore = aiOwnership.snapshot(revision.getId());
        if (aiBefore != null) {
            aiOwnership.requireStructureAllowed(revision.getId(), aiBefore, request.content());
        }
        applyDraft(course, revision, request.content(), actor.person().id());
        if (aiBefore != null) {
            repository.flush();
            aiOwnership.reconcile(revision.getId(), aiBefore, request.content());
        }

        // Bước 3: audit và flush trong cùng transaction để caller nhận version mới dùng lần lưu sau.
        record(actor.person().id(), AuditAction.DRAFT_SAVED, course);
        draftSaved(revision, actor.person().id());
        return authoredDetail(course, revision);
    }

    /**
     * Lưu một bài theo version của chính bài, nên hai người sửa hai bài không từ chối nhau. Mọi kiểm tra của lưu cả
     * bản nháp vẫn áp dụng, gồm giới hạn khối và mã Kịch bản tính trên cả khóa.
     */
    @Transactional
    public void saveLesson(Long courseId, Long revisionId, Long lessonId, LearningRequests.LessonRequest request) {
        var actor = access.actor();
        Course course = lockedDraft(courseId, revisionId);
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        CourseLesson lesson = requireLesson(revisionId, lessonId);
        version(lesson, request.expectedVersion());
        LearningRequests.LessonInput input = tree.keepTexts(lessonId, request.lesson(),
            draftTexts.lockLesson(revisionId, lessonId));
        if (input.lessonId() != null && !input.lessonId().equals(lessonId)) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }

        if (repository.blocksOutside(revisionId, lessonId) + input.blocks().size()
            > LearningLimits.MAX_BLOCKS_PER_COURSE) {
            throw tooLarge("lesson.blocks");
        }
        validateLesson(course, input, new HashSet<>(repository.roleplayKeysOutside(revisionId, lessonId)));

        var aiBefore = aiOwnership.snapshot(revisionId);
        if (!tree.writeOne(lesson, input, actor.person().id())) {
            return;
        }
        if (aiBefore != null) {
            aiOwnership.reconcile(lesson, aiBefore, input, actor.person().id());
        }
        removeDeletedTexts(revisionId);
        record(actor.person().id(), AuditAction.DRAFT_SAVED, course);
        draftSaved(revision, actor.person().id());
    }

    /** Lưu thông tin khóa, chương, thứ tự bài và điều kiện hoàn thành theo version của cấu trúc. */
    @Transactional
    public void saveStructure(Long courseId, Long revisionId, LearningRequests.StructureRequest request) {
        var actor = access.actor();
        Course course = lockedDraft(courseId, revisionId);
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        if (revision.getStructureVersion() != request.expectedStructureVersion()) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
        LearningRequests.DraftContent content = request.content();
        if (!access.canManage(actor, course)) {
            requireInfoUnchanged(revision, content);
        }
        var aiBefore = aiOwnership.snapshot(revisionId);
        if (aiBefore != null) {
            aiOwnership.requireStructureAllowed(revisionId, aiBefore, content);
        }

        var finalQuiz = validateInfo(course, revision, content);
        Set<Long> deleted = tree.writeStructure(revisionId, request, actor.person().id());
        removeLessonResources(revisionId, deleted);
        removeDeletedTexts(revisionId);
        writeInfo(revision, content, finalQuiz.orElse(null), actor.person().id());
        if (aiBefore != null) {
            repository.flush();
            aiOwnership.reconcileStructure(revisionId, actor.person().id());
        }
        record(actor.person().id(), AuditAction.DRAFT_SAVED, course);
        draftSaved(revision, actor.person().id());
    }

    private void removeDeletedTexts(Long revisionId) {
        repository.flush();
        draftTexts.removeDeleted(revisionId);
    }

    /** Người cùng soạn sửa được chương, bài và thứ tự, còn thông tin khóa và điều kiện hoàn thành thì chỉ đọc. */
    private void requireInfoUnchanged(CourseRevision revision, LearningRequests.DraftContent content) {
        CourseCompletionRule rule = repository.rules(revision.getId()).get(0);
        List<String> objectives = repository.objectives(revision.getId()).stream()
            .map(CourseObjective::getDescription).toList();
        boolean same = Objects.equals(revision.getProgramId(), content.programId())
            && Objects.equals(revision.getModuleId(), content.moduleId())
            && sameText(revision.getTitle(), content.title())
            && sameText(revision.getSummary(), content.summary())
            && sameText(revision.getLevel(), content.level())
            && Objects.equals(revision.getDefaultRequirement(), content.defaultRequirement())
            && Objects.equals(revision.getCoverAssetId(), content.coverAssetId())
            && sameText(revision.getCoverIcon(), content.coverIcon())
            && sameText(revision.getCoverColor(), content.coverColor())
            && rule.getRewardPoints() == content.rewardPoints()
            && Objects.equals(finalQuizId(revision.getId()), content.finalQuizId())
            && objectives.equals(content.objectives());
        if (!same) {
            throw new AccessDeniedException("Course information is read-only for a co-author");
        }
    }

    private static boolean sameText(String stored, String sent) {
        return Objects.requireNonNullElse(stored, "").equals(Objects.requireNonNullElse(sent, ""));
    }

    /** Bản nháp mà người gọi được viết, sau khi đã giữ khóa ghi. */
    private Course lockedDraft(Long courseId, Long revisionId) {
        Course course = repository.require(Course.class, courseId);
        access.requireWrite(access.actor(), course);
        writeLock.acquire();
        repository.refresh(course);
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        repository.refresh(revision);
        requireDraft(course, revision);
        return course;
    }

    private CourseLesson requireLesson(Long revisionId, Long lessonId) {
        CourseLesson lesson = repository.require(CourseLesson.class, lessonId);
        if (!repository.require(CourseChapter.class, lesson.getChapterId()).getRevisionId().equals(revisionId)) {
            throw new BusinessException(LearningResponseCode.NOT_FOUND);
        }
        return lesson;
    }

    /** Ghi ai vừa lưu nháp và lúc nào, rồi tăng version để mọi trang mở từ trước nhận ra bản nháp đã đổi. */
    private void draftSaved(CourseRevision revision, String actor) {
        revision.markSaved();
        repository.save(revision, actor);
        repository.flush();
        repository.incrementVersion(revision);
        repository.signal(new DraftSignal(DraftSignal.Kind.SAVED, revision.getId(), revision.getRowVersion()));
    }

    /** Gắn đề sau khi Assessment đã ghi cấu hình và pool, không ghi lại toàn bộ cây bài học lần thứ hai. */
    @Transactional
    public LearningDetails.CourseDetail attachFinalExam(Long courseId, Long revisionId, Long expectedVersion,
                                                       Long quizId) {
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        access.requireManage(actor, course);
        writeLock.acquire();
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        requireDraft(course, revision);
        version(revision, expectedVersion);
        linkFinalExam(course, revision, quizId, actor.person().id());
        return authoredDetail(course, revision);
    }

    /**
     * Gắn đề vào một bài theo ID, hoặc làm bài thi cuối khi lessonId null. Từ chối khi chỗ đó không còn giữ đề mà
     * trang đang hiện (replacedQuizId), để hai người cùng tạo đề không lặng lẽ thay đề của nhau.
     */
    @Transactional
    public void attachExam(Long courseId, Long revisionId, Long lessonId, Long replacedQuizId, Long quizId) {
        String actor = access.actor().person().id();
        Course course = lockedDraft(courseId, revisionId);
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        Long linked = lessonId == null ? finalQuizId(revisionId) : requireLesson(revisionId, lessonId).getQuizId();
        if (!Objects.equals(linked, replacedQuizId)) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
        if (lessonId == null) {
            access.requireManage(access.actor(), course);
            linkFinalExam(course, revision, quizId, actor);
        } else {
            linkLessonQuiz(course, revision, requireLesson(revisionId, lessonId), quizId, actor);
        }
    }

    private void linkFinalExam(Course course, CourseRevision revision, Long quizId, String actor) {
        var quiz = validateFinalQuiz(course, quizId);
        CourseCompletionRule rule = repository.rules(revision.getId()).get(0);
        if (!Objects.equals(rule.getFinalQuizId(), quizId)) {
            // Cấu trúc giữ lựa chọn bài thi cuối: trang còn hiện đề cũ không được lưu đè lựa chọn mới.
            revision.markStructureSaved();
        }
        rule.setFinalQuizId(quizId);
        repository.save(rule, actor);
        writeFinalAssessment(revision, quiz.orElse(null), actor);
        draftSaved(revision, actor);
        record(actor, AuditAction.DRAFT_SAVED, course);
    }

    /** Gắn đề vừa tạo vào bài học của cây nháp đã ghi trong cùng transaction. */
    @Transactional
    public LearningDetails.CourseDetail attachLessonQuiz(LearningDetails.CourseDetail saved, int chapterIndex,
                                                          int lessonIndex, Long quizId) {
        if (chapterIndex >= saved.chapters().size()
            || lessonIndex >= saved.chapters().get(chapterIndex).lessons().size()) {
            throw BusinessException.validation("lessonTarget", "INVALID_VALUE", "Không tìm thấy bài học trong bản nháp.");
        }
        var selected = saved.chapters().get(chapterIndex).lessons().get(lessonIndex).lesson();
        var actor = access.actor();
        Course course = repository.require(Course.class, saved.course().id());
        access.requireManage(actor, course);
        writeLock.acquire();
        CourseRevision revision = repository.require(CourseRevision.class, saved.revision().id());
        requireDraft(course, revision);
        version(revision, saved.revision().rowVersion());
        linkLessonQuiz(course, revision, repository.require(CourseLesson.class, selected.id()), quizId,
            actor.person().id());
        return authoredDetail(course, revision);
    }

    private void linkLessonQuiz(Course course, CourseRevision revision, CourseLesson lesson, Long quizId,
                                String actor) {
        if (!LessonType.QUIZ.equals(lesson.getLessonType())) {
            throw BusinessException.validation("lessonTarget", "INVALID_VALUE", "Chọn bài học loại bài kiểm tra.");
        }
        var quiz = quizzes.find(quizId);
        if (quiz.isEmpty() || quiz.get().deleted() || !course.getId().equals(quiz.get().courseId())) {
            throw new BusinessException(LearningResponseCode.QUIZ_INVALID);
        }
        lesson.setQuizId(quizId);
        repository.save(lesson, actor);
        draftSaved(revision, actor);
    }

    /**
     * Kiểm tra rồi ghi toàn bộ nội dung nháp vào revision; dùng chung cho lưu nháp và tạo khóa kèm nháp.
     * Lỗi bất kỳ ném ngoại lệ và transaction của caller rollback toàn bộ.
     */
    void applyDraft(Course course, CourseRevision revision, LearningRequests.DraftContent draft,
                            String actor) {
        // Bước 1: kiểm tra thông tin khóa, quy mô, tệp và quy tắc khối trước khi thay cây.
        var finalQuiz = validateInfo(course, revision, draft);
        Set<String> roleplayKeys = new HashSet<>();
        draft.chapters().forEach(chapter -> chapter.lessons()
            .forEach(lesson -> validateLesson(course, lesson, roleplayKeys)));

        // Bước 2: chỉ ghi cây draft, không đụng các revision published/enrollment/progress lịch sử.
        removeLessonResources(revision.getId(), tree.write(revision.getId(), draft, actor));
        writeInfo(revision, draft, finalQuiz.orElse(null), actor);
    }

    private void removeLessonResources(Long revisionId, Set<Long> deletedLessons) {
        if (!deletedLessons.isEmpty()) {
            resourceExtensions.forEach(extension -> extension.removeLessonResources(revisionId, deletedLessons));
        }
    }

    /** Kiểm tra bài và mọi khối của bài; roleplayKeys là các mã Kịch bản đã dùng ở phần còn lại của khóa. */
    private void validateLesson(Course course, LearningRequests.LessonInput lesson, Set<String> roleplayKeys) {
        validateLessonInput(course, lesson);
        for (var block : lesson.blocks()) {
            validateBlockInput(course, block);
            if (block.roleplay() != null && !roleplayKeys.add(block.roleplay().key())) {
                throw BusinessException.validation("roleplay.key", "DUPLICATE",
                    "Hai khối trong khóa không được dùng chung một mã kịch bản.");
            }
        }
    }

    /** Kiểm tra danh mục, quy mô, bài thi cuối và ảnh bìa; trả bài thi cuối được chọn. */
    private Optional<LearningQuizDirectory.QuizRef> validateInfo(Course course, CourseRevision revision,
                                                                 LearningRequests.DraftContent draft) {
        validateCatalog(course, draft.programId(), draft.moduleId(), false);
        if (draft.programId() != null && !Objects.equals(draft.programId(), revision.getProgramId())) {
            access.requireUsableProgram(access.actor(), repository.require(TrainingProgram.class, draft.programId()));
        }
        validateDraftSize(draft);
        var finalQuiz = validateFinalQuiz(course, draft.finalQuizId());
        if (draft.coverAssetId() != null) {
            LearningAsset cover = usableAsset(course, draft.coverAssetId());
            if (!cover.getMimeType().startsWith(MediaMime.IMAGE_PREFIX)) {
                throw new BusinessException(LearningResponseCode.ASSET_INVALID);
            }
        }
        return finalQuiz;
    }

    private void writeInfo(CourseRevision revision, LearningRequests.DraftContent draft,
                           LearningQuizDirectory.QuizRef finalQuiz, String actor) {
        revision.setProgramId(draft.programId());
        revision.setModuleId(draft.moduleId());
        revision.setTitle(draft.title());
        revision.setSummary(draft.summary());
        revision.setLevel(draft.level());
        revision.setDefaultRequirement(draft.defaultRequirement());
        revision.setCoverAssetId(draft.coverAssetId());
        revision.setCoverIcon(draft.coverIcon());
        revision.setCoverColor(draft.coverColor());
        revision.markStructureSaved();
        repository.save(revision, actor);
        CourseCompletionRule rule = repository.rules(revision.getId()).get(0);
        rule.setRewardPoints(draft.rewardPoints());
        rule.setFinalQuizId(draft.finalQuizId());
        repository.save(rule, actor);
        writeFinalAssessment(revision, finalQuiz, actor);
    }

    /**
     * Đề được chọn làm bài kiểm tra cuối khóa phải tồn tại, chưa xóa, thuộc chính khóa và là loại FINAL_EXAM.
     * Đề còn nháp vẫn được lưu; việc đề phải đã xuất bản chỉ bị chặn khi xuất bản khóa.
     */
    private Optional<LearningQuizDirectory.QuizRef> validateFinalQuiz(Course course, Long finalQuizId) {
        if (finalQuizId == null) {
            return Optional.empty();
        }
        var quiz = quizzes.find(finalQuizId);
        if (quiz.isEmpty() || quiz.get().deleted() || !course.getId().equals(quiz.get().courseId())
            || !quiz.get().finalExam()) {
            throw BusinessException.field(LearningResponseCode.QUIZ_INVALID, "finalQuizId", "INVALID_VALUE",
                LearningResponseCode.QUIZ_INVALID.getMessage());
        }
        return quiz;
    }

    /**
     * Thay các dòng bài kiểm tra của revision bằng tối đa một dòng cuối khóa. Điểm đạt, số lượt thi và cho thi lại
     * chỉ chụp từ đề tại thời điểm lưu để hiển thị; việc đạt hay không do chính đề quyết định.
     */
    private void writeFinalAssessment(CourseRevision revision, LearningQuizDirectory.QuizRef quiz, String actor) {
        repository.assessments(revision.getId()).forEach(repository::remove);
        if (quiz == null) {
            return;
        }
        repository.flush();
        CourseAssessment row = new CourseAssessment();
        row.setRevisionId(revision.getId());
        row.setAssessmentRevisionId(quiz.quizId());
        row.setPlacement(CourseAssessment.PLACEMENT_FINAL);
        row.setIsRequired(true);
        row.setPassScorePercent(quiz.passPercent());
        row.setMaxAttempts(quiz.maxAttempts());
        row.setAllowRetake(quiz.allowRetakeAfterPass());
        row.setSortNo(0);
        repository.save(row, actor);
    }

    @Transactional
    public LearningDetails.CourseDetail publish(Long courseId, Long revisionId,
                                                LearningRequests.VersionRequest request, boolean reviewConfirmed) {
        // Bước 1: chỉ người có quyền sửa khóa mới được publish; version cũ không được ghi đè.
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        access.requireManage(actor, course);
        writeLock.acquire();
        repository.refresh(course);
        CourseRevision revision = repository.require(CourseRevision.class, revisionId);
        requireDraft(course, revision);
        version(revision, request.expectedVersion());
        draftTexts.publish(revisionId);
        publishLessonQuizzes(course, revisionId);
        publishFinalExam(course, revisionId);
        requirePublishable(course, revision);
        resourceExtensions.forEach(extension -> extension.validateBeforePublish(revisionId));
        // Nội dung do AI tạo chỉ xuất bản được khi người xuất bản xác nhận đã rà soát; ghi lại ai và khi nào.
        if (revision.isAiGenerated()) {
            if (!reviewConfirmed) {
                throw BusinessException.validation("reviewConfirmed", "REVIEW_REQUIRED",
                    "Bản này có nội dung do AI tạo; hãy xác nhận đã rà soát nội dung trước khi xuất bản.");
            }
            revision.setReviewConfirmedBy(actor.person().id());
            revision.setReviewConfirmedAt(Instant.now());
        }

        // Bước 2: đóng băng bản nội dung và chuyển con trỏ; lần học đã có tương tác giữ revision_id cũ.
        publishLinkedScorm(revisionId, actor.person().id());
        revision.setState(RevisionState.PUBLISHED);
        revision.setPublishedAt(Instant.now());
        revision.setPublishedBy(actor.person().id());
        course.setPublishedRevisionId(revision.getId());
        repository.save(revision, actor.person().id());
        repository.save(course, actor.person().id());
        moveUntouchedLearning(course, revision, actor.person().id());
        if (revision.isAiGenerated()) {
            audit.record(actor.person().id(), AuditAction.COURSE_PUBLISHED, "course", course.getId().toString(),
                course.getOwnerOrgId(), Map.of("revisionId", revision.getId(), "aiGenerated", true,
                    "reviewConfirmedBy", actor.person().id(), "reviewConfirmedAt",
                    revision.getReviewConfirmedAt().toString()));
        } else {
            record(actor.person().id(), AuditAction.COURSE_PUBLISHED, course);
        }
        repository.flush();
        repository.signal(new DraftSignal(DraftSignal.Kind.PUBLISHED, revisionId, 0));
        return authoredDetail(course, revision);
    }

    @Transactional
    public LearningDetails.CourseDetail draft(Long courseId) {
        // Bước 1: trả draft đang có để retry không tạo hai bản nháp cho cùng khóa. Người cùng soạn cũng mở được bản
        // nháp mới sau khi khóa vừa xuất bản: bản nháp chưa tới học viên nào.
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        access.requireWrite(actor, course);
        writeLock.acquire();
        repository.refresh(course);
        var revisions = repository.revisions(courseId);
        var existing = revisions.stream().filter(r -> RevisionState.DRAFT.equals(r.getState())).findFirst();
        if (existing.isPresent()) {
            return authoredDetail(course, existing.get());
        }

        // Bước 2: clone từ bản công bố bằng DTO nội dung; không clone người học hoặc tiến độ.
        CourseRevision source = selectRevision(course, course.getPublishedRevisionId());
        CourseRevision target = newRevision(course, source.getTitle(), actor.person().id(),
            revisions.stream().mapToInt(CourseRevision::getRevisionNo).max().orElse(0) + 1);
        cloneContent(course, source, target, actor.person().id(), true);
        record(actor.person().id(), AuditAction.DRAFT_CREATED, course);
        repository.flush();
        return authoredDetail(course, target);
    }

    @Transactional
    public LearningDetails.CourseDetail copy(Long courseId, LearningRequests.CopyRequest request) {
        var actor = access.actor();
        Course source = repository.require(Course.class, courseId);
        access.requireManage(actor, source);
        writeLock.acquire();
        repository.refresh(source);
        if (repository.courseCodeExists(request.code().strip())) {
            throw new BusinessException(LearningResponseCode.DUPLICATE);
        }

        // Tạo khóa mới thuộc cùng tổ chức; chỉ chia sẻ immutable assets, không copy assignment/share/enrollment.
        Course target = new Course();
        target.setCode(request.code().strip());
        target.setOwnerOrgId(source.getOwnerOrgId());
        target.setOwnerTeamId(source.getOwnerTeamId());
        target.setOwnerUserId(actor.person().id());
        target.setLifecycleStatus(CourseStatus.ACTIVE);
        target.setCopiedFromCourseId(source.getId());
        repository.save(target, actor.person().id());
        CourseRevision sourceRevision = selectRevision(source, null);
        CourseRevision revision = newRevision(target, sourceRevision.getTitle(), actor.person().id(), 1);
        cloneContent(target, sourceRevision, revision, actor.person().id(), false);
        record(actor.person().id(), AuditAction.COURSE_COPIED, target);
        repository.flush();
        return authoredDetail(target, revision);
    }

    /**
     * Sao chép khóa vào một chương trình mới trong cùng transaction của việc sao chép chương trình: bản nháp,
     * mã cấp sẵn, không copy assignment/share/enrollment. Người gọi đã giữ khóa ghi.
     */
    @Transactional
    public Course copyIntoProgram(Course source, Long programId, String code) {
        var actor = access.actor();
        access.requireManage(actor, source);
        Course target = new Course();
        target.setCode(code);
        target.setOwnerOrgId(source.getOwnerOrgId());
        target.setOwnerTeamId(source.getOwnerTeamId());
        target.setOwnerUserId(actor.person().id());
        target.setLifecycleStatus(CourseStatus.ACTIVE);
        target.setCopiedFromCourseId(source.getId());
        repository.save(target, actor.person().id());
        CourseRevision sourceRevision = selectRevision(source, null);
        CourseRevision revision = newRevision(target, sourceRevision.getTitle(), actor.person().id(), 1);
        cloneContent(target, sourceRevision, revision, actor.person().id(), false);
        revision.setProgramId(programId);
        repository.save(revision, actor.person().id());
        record(actor.person().id(), AuditAction.COURSE_COPIED, target);
        return target;
    }

    /** Mã còn trống dạng {@code <mã>-COPY}, {@code <mã>-COPY2}... trong giới hạn 50 ký tự. */
    public String freeCopyCode(String code, Predicate<String> taken) {
        for (int n = 1; ; n++) {
            String suffix = n == 1 ? "-COPY" : "-COPY" + n;
            String candidate = code.substring(0, Math.min(code.length(), 50 - suffix.length())) + suffix;
            if (!taken.test(candidate)) {
                return candidate;
            }
        }
    }

    @Transactional
    public LearningViews.CourseView state(Long courseId, LearningRequests.CourseState request) {
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        access.requireManage(actor, course);
        writeLock.acquire();
        repository.refresh(course);
        version(course, request.expectedVersion());
        course.setLifecycleStatus(request.status());
        repository.save(course, actor.person().id());
        record(actor.person().id(), AuditAction.COURSE_STATE_CHANGED, course);
        repository.flush();
        return mapper.view(course);
    }

    /**
     * Đọc cây theo lô, không truy vấn từng chương/bài/khối khi dựng DTO. Bên gọi phải kiểm tra quyền trước. Kịch bản
     * Nhập vai chứa đáp án nên không có trong cây này, chỉ có cờ {@code hasRoleplay}.
     */
    public LearningDetails.CourseDetail detail(Course course, CourseRevision revision) {
        return detail(course, revision, mapper::view, mapper::view);
    }

    /** Cây kèm Kịch bản Nhập vai và tên người sửa, chỉ cho người soạn khóa và việc nhân bản nội dung. */
    private LearningDetails.CourseDetail authoredDetail(Course course, CourseRevision revision) {
        Set<Long> typedIn = draftTexts.editedLessons(revision.getId());
        Predicate<CourseLesson> untouched = lesson -> lesson.untouchedCopy() && !typedIn.contains(lesson.getId());
        List<CourseLesson> edited = repository.lessons(revision.getId()).stream().filter(untouched.negate()).toList();
        Set<String> editorIds = edited.stream().map(CourseLesson::getUpdatedBy).collect(Collectors.toSet());
        editorIds.add(revision.getUpdatedBy());
        Map<String, String> editors = identity.fullNames(editorIds);
        var detail = detail(course, revision, lesson -> LearningViews.CourseLessonView.authored(mapper.view(lesson),
                untouched.test(lesson) ? null : editors.get(lesson.getUpdatedBy())),
            block -> LearningViews.LessonBlockView.authored(mapper.view(block),
                RoleplayModelJson.read(block.getRoleplayModel())));
        return new LearningDetails.CourseDetail(detail.course(), LearningViews.CourseRevisionView.authored(
            detail.revision(), editors.get(revision.getUpdatedBy())), detail.objectives(), detail.chapters(),
            detail.completionRule(), detail.finalQuizId(), authoring(course, revision));
    }

    /** Tên chương trình đi kèm vì danh mục của người cùng soạn không có chương trình của nhóm khác. */
    private LearningViews.CourseAuthoringView authoring(Course course, CourseRevision revision) {
        return new LearningViews.CourseAuthoringView(access.canManage(access.actor(), course),
            revision.getProgramId() == null ? null
                : repository.require(TrainingProgram.class, revision.getProgramId()).getName(),
            revision.getModuleId() == null ? null
                : repository.require(BusinessModule.class, revision.getModuleId()).getName());
    }

    private LearningDetails.CourseDetail detail(Course course, CourseRevision revision,
                                                Function<CourseLesson, LearningViews.CourseLessonView> lessonView,
                                                Function<LessonBlock, LearningViews.LessonBlockView> blockView) {
        if (!course.getId().equals(revision.getCourseId())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        var chapters = repository.chapters(revision.getId());
        var lessons = repository.lessons(revision.getId());
        var blocks = repository.blocks(revision.getId());
        var links = repository.assetLinks(revision.getId());
        var steps = repository.steps(revision.getId());
        var assets = repository.assets(links.stream().map(BlockAsset::getAssetId).distinct().toList()).stream()
            .collect(Collectors.toMap(LearningAsset::getId, Function.identity()));
        var linksByBlock = links.stream().collect(Collectors.groupingBy(BlockAsset::getBlockId));
        var stepsByBlock = steps.stream().collect(Collectors.groupingBy(ProcessStep::getBlockId));
        Map<Long, List<LearningDetails.BlockDetail>> blocksByLesson = new HashMap<>();
        for (LessonBlock block : blocks) {
            var details = linksByBlock.getOrDefault(block.getId(), List.of()).stream()
                .map(link -> new LearningDetails.AssetDetail(mapper.view(link),
                    mapper.view(assets.get(link.getAssetId())))).toList();
            var blockSteps = stepsByBlock.getOrDefault(block.getId(), List.of()).stream().map(mapper::view).toList();
            blocksByLesson.computeIfAbsent(block.getLessonId(), key -> new ArrayList<>())
                .add(new LearningDetails.BlockDetail(blockView.apply(block), details, blockSteps));
        }
        var lessonsByChapter = lessons.stream().collect(Collectors.groupingBy(CourseLesson::getChapterId));
        var tree = chapters.stream().map(chapter -> new LearningDetails.ChapterDetail(mapper.view(chapter),
            lessonsByChapter.getOrDefault(chapter.getId(), List.of()).stream()
                .map(lesson -> new LearningDetails.LessonDetail(lessonView.apply(lesson),
                    blocksByLesson.getOrDefault(lesson.getId(), List.of()))).toList())).toList();
        var rules = repository.rules(revision.getId());
        return new LearningDetails.CourseDetail(mapper.view(course), mapper.view(revision),
            repository.objectives(revision.getId()).stream().map(mapper::view).toList(), tree,
            rules.isEmpty() ? null : mapper.view(rules.get(0)), finalQuizId(revision.getId()));
    }

    private Long finalQuizId(Long revisionId) {
        return repository.finalAssessment(revisionId).map(CourseAssessment::getAssessmentRevisionId)
            .orElseGet(() -> repository.rules(revisionId).stream().findFirst()
                .map(CourseCompletionRule::getFinalQuizId).orElse(null));
    }

    public CourseRevision selectRevision(Course course, Long revisionId) {
        if (revisionId != null) {
            CourseRevision revision = repository.require(CourseRevision.class, revisionId);
            if (!course.getId().equals(revision.getCourseId())) {
                throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
            }
            return revision;
        }
        return repository.revisions(course.getId()).stream().findFirst()
            .orElseThrow(() -> new BusinessException(LearningResponseCode.NOT_FOUND));
    }

    public static void version(LearningRecord value, Long expected) {
        if (!Objects.equals(value.getRowVersion(), expected)) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
    }

    public void requireCatalogAvailable(CourseRevision revision) {
        validateCatalog(repository.require(Course.class, revision.getCourseId()),
            revision.getProgramId(), revision.getModuleId(), true);
    }

    void requireDraft(Course course, CourseRevision revision) {
        if (!course.getId().equals(revision.getCourseId()) || !RevisionState.DRAFT.equals(revision.getState())
            || CourseStatus.ARCHIVED.equals(course.getLifecycleStatus())) {
            throw new BusinessException(LearningResponseCode.CONFLICT);
        }
    }

    private CourseRevision newRevision(Course course, String title, String actor, int number) {
        CourseRevision revision = new CourseRevision();
        revision.setCourseId(course.getId());
        revision.setRevisionNo(number);
        revision.setTitle(title);
        revision.setState(RevisionState.DRAFT);
        revision.setDefaultRequirement(Requirement.MANDATORY);
        repository.save(revision, actor);
        CourseCompletionRule rule = new CourseCompletionRule();
        rule.setRevisionId(revision.getId());
        rule.setRequireAllRequiredLessons(true);
        rule.setRewardPoints(0);
        repository.save(rule, actor);
        return revision;
    }

    private void validateCatalog(Course course, Long programId, Long moduleId, boolean published) {
        if (programId == null) {
            if (published || moduleId != null) {
                throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
            }
            return;
        }
        TrainingProgram program = repository.require(TrainingProgram.class, programId);
        TrainingField field = repository.require(TrainingField.class, program.getFieldId());
        if (!program.getOwnerOrgId().equals(course.getOwnerOrgId())
            || !field.getOwnerOrgId().equals(course.getOwnerOrgId())) {
            throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
        }
        if (published && (!CatalogStatus.PUBLISHED.equals(program.getStatus())
            || !CatalogStatus.PUBLISHED.equals(field.getStatus()))) {
            throw new BusinessException(LearningResponseCode.CATALOG_UNAVAILABLE);
        }
        if (moduleId != null) {
            BusinessModule module = repository.require(BusinessModule.class, moduleId);
            if (!module.getFieldId().equals(program.getFieldId())) {
                throw new BusinessException(LearningResponseCode.INVALID_REFERENCE);
            }
            if (published && !CatalogStatus.PUBLISHED.equals(module.getStatus())) {
                throw new BusinessException(LearningResponseCode.CATALOG_UNAVAILABLE);
            }
        }
    }

    private void validateDraftSize(LearningRequests.DraftContent request) {
        long lessons = request.chapters().stream().mapToLong(c -> c.lessons().size()).sum();
        long blocks = request.chapters().stream().flatMap(c -> c.lessons().stream())
            .mapToLong(l -> l.blocks().size()).sum();
        if (lessons > LearningLimits.MAX_LESSONS_PER_COURSE
            || blocks > LearningLimits.MAX_BLOCKS_PER_COURSE) {
            throw tooLarge("chapters");
        }
    }

    private static BusinessException tooLarge(String field) {
        return BusinessException.validation(field, "OUT_OF_RANGE",
            "Tối đa %d bài và %d khối mỗi khóa.".formatted(
                LearningLimits.MAX_LESSONS_PER_COURSE, LearningLimits.MAX_BLOCKS_PER_COURSE));
    }

    /**
     * Bài nội dung không có quizId; bài kiểm tra không có khối và (nếu đã chọn) trỏ tới đề chưa xóa của chính khóa này.
     * Bản nháp được phép chưa chọn đề: việc đó chỉ bị chặn khi xuất bản.
     */
    private void validateLessonInput(Course course, LearningRequests.LessonInput lesson) {
        if (LessonType.SCORM.equals(lesson.lessonType())) {
            if (lesson.quizId() != null || !lesson.blocks().isEmpty()) {
                throw BusinessException.validation("chapters", "INVALID_VALUE",
                    "Bài SCORM không chứa đề thi hoặc khối nội dung khác.");
            }
            scorm.validate(lesson.scormPackageId(), course.getOwnerOrgId(), false);
            return;
        }
        if (lesson.scormPackageId() != null) {
            throw BusinessException.validation("scormPackageId", "INVALID_VALUE",
                "Chỉ bài SCORM được gắn bài giảng SCORM.");
        }
        if (lesson.scormCompletionRule() != null) {
            throw BusinessException.validation("scormCompletionRule", "INVALID_VALUE",
                "Chỉ bài SCORM được cấu hình điều kiện hoàn thành SCORM.");
        }
        if (LessonType.CONTENT.equals(lesson.lessonType())) {
            if (lesson.quizId() != null) {
                throw new BusinessException(LearningResponseCode.QUIZ_INVALID);
            }
            return;
        }
        if (!lesson.blocks().isEmpty()) {
            throw BusinessException.validation("chapters", "INVALID_VALUE",
                "Bài học loại kiểm tra không có khối nội dung.");
        }
        if (lesson.quizId() != null) {
            var quiz = quizzes.find(lesson.quizId());
            if (quiz.isEmpty() || quiz.get().deleted() || !course.getId().equals(quiz.get().courseId())) {
                throw new BusinessException(LearningResponseCode.QUIZ_INVALID);
            }
        }
    }

    /** Xuất bản gói nháp do tác giả được quyền quản lý cùng transaction xuất bản khóa học. */
    private void publishLinkedScorm(Long revisionId, String actor) {
        for (var lesson : repository.lessons(revisionId)) {
            if (LessonType.SCORM.equals(lesson.getLessonType())) {
                scorm.publish(lesson.getScormPackageId(), revisionId, actor);
            }
        }
    }

    /** A flow block carries only its document: no Quy trình steps, no files and no text body. */
    private static void validateFlowBlockShape(LearningRequests.BlockInput block) {
        if (!block.steps().isEmpty()) {
            throw BusinessException.validation("flow", "INVALID_VALUE",
                "Khối Mô phỏng luồng không dùng danh sách bước của Quy trình.");
        }
        if (!block.assets().isEmpty()) {
            throw BusinessException.validation("flow", "INVALID_VALUE", "Khối Mô phỏng luồng không kèm tệp.");
        }
        if (block.body() != null && !block.body().isBlank()) {
            throw BusinessException.validation("body", "INVALID_VALUE",
                "Khối Mô phỏng luồng không có nội dung văn bản.");
        }
    }

    private void validateBlockInput(Course course, LearningRequests.BlockInput block) {
        if (BlockType.FLOW.equals(block.blockType())) {
            validateFlowBlockShape(block);
        }
        if ((CompletionMode.VIDEO_COVERAGE.equals(block.completionMode()) && !BlockType.VIDEO.equals(block.blockType()))
            || (CompletionMode.PDF_END.equals(block.completionMode()) && !BlockType.PDF.equals(block.blockType()))
            || (CompletionMode.ROLEPLAY.equals(block.completionMode()) && !BlockType.FLOW.equals(block.blockType()))
            || (!BlockType.PROCESS.equals(block.blockType()) && !block.steps().isEmpty())
            || (BlockType.VIDEO.equals(block.blockType())
                && !CompletionMode.VIDEO_COVERAGE.equals(block.completionMode()))) {
            throw BusinessException.validation("chapters", "INVALID_VALUE",
                "Loại khối và cách hoàn thành chưa phù hợp.");
        }
        if (block.allowSeeking() && !BlockType.VIDEO.equals(block.blockType())) {
            throw BusinessException.validation("allowSeeking", "INVALID_VALUE",
                "Chỉ khối video mới được cho phép tua.");
        }
        if (CompletionMode.VIDEO_COVERAGE.equals(block.completionMode()) && block.completionThreshold() == null) {
            throw BusinessException.validation("completionThreshold", "REQUIRED", "Vui lòng đặt tỷ lệ xem video.");
        }
        validatePlayerLists(course, block);
        if (BlockType.FLOW.equals(block.blockType())) {
            FlowModelRules.validated(block.flow());
        } else if (block.flow() != null) {
            throw BusinessException.validation("flow", "INVALID_VALUE",
                "Dữ liệu Mô phỏng luồng chỉ dùng cho khối flow.");
        }
        if (block.roleplay() != null) {
            if (!BlockType.FLOW.equals(block.blockType())) {
                throw BusinessException.validation("roleplay", "INVALID_VALUE",
                    "Kịch bản Nhập vai chỉ dùng cho khối Mô phỏng luồng.");
            }
            RoleplayRules.validated(block.roleplay());
        }
        if (BlockType.TEXT.equals(block.blockType()) && BodyFormat.HTML.equals(block.bodyFormat()) && block.body() != null) {
            Document html = Jsoup.parseBodyFragment(block.body());
            Set<Long> attachedImages = block.assets().stream().filter(asset -> AssetUsage.IMAGE.equals(asset.usage()))
                .map(LearningRequests.AssetUse::assetId).collect(Collectors.toSet());
            for (var image : html.select("img")) {
                String id = image.attr("data-asset-id");
                if (id.matches("[1-9][0-9]{0,17}") && !attachedImages.contains(Long.valueOf(id))) {
                    throw new BusinessException(LearningResponseCode.ASSET_INVALID);
                }
            }
        }
        for (var link : block.assets()) {
            LearningAsset asset = usableAsset(course, link.assetId());
            boolean matches = switch (block.blockType()) {
                case BlockType.VIDEO -> AssetUsage.POSTER.equals(link.usage()) ?
                    asset.getMimeType().startsWith(MediaMime.IMAGE_PREFIX)
                    : AssetUsage.PRIMARY.equals(link.usage()) && asset.getMimeType().startsWith(MediaMime.VIDEO_PREFIX);
                case BlockType.PDF -> AssetUsage.PRIMARY.equals(link.usage()) &&
                    MediaType.APPLICATION_PDF_VALUE.equals(asset.getMimeType());
                case BlockType.IMAGE -> Set.of(AssetUsage.IMAGE, AssetUsage.PRIMARY).contains(link.usage())
                    && asset.getMimeType().startsWith(MediaMime.IMAGE_PREFIX);
                case BlockType.ATTACHMENT -> AssetUsage.ATTACHMENT.equals(link.usage()) &&
                    asset.getSizeBytes() <= LearningLimits.MAX_ATTACHMENT_BYTES
                    && (MediaType.APPLICATION_PDF_VALUE.equals(asset.getMimeType())
                        || asset.getMimeType().startsWith(MediaMime.OFFICE_PREFIX));
                case BlockType.PROCESS -> Set.of(AssetUsage.ATTACHMENT, AssetUsage.IMAGE).contains(link.usage());
                case BlockType.TEXT -> AssetUsage.IMAGE.equals(link.usage()) && isTextImage(asset);
                default -> false;
            };
            if (!matches) {
                throw new BusinessException(LearningResponseCode.ASSET_INVALID);
            }
        }
    }

    /**
     * Mốc và transcript chỉ dành cho khối video: tối đa 50 mốc (tên 1-120 ký tự) và 2000 đoạn (nội dung 1-1000 ký tự).
     * Mốc luôn có startSeconds không âm, tăng ngặt và không vượt thời lượng tài nguyên chính khi đã biết. Transcript
     * hoặc đều có startSeconds với cùng luật đó, hoặc đều để null (không thời điểm); trộn hai loại bị từ chối.
     */
    private void validatePlayerLists(Course course, LearningRequests.BlockInput block) {
        var chapters = block.videoChapters() == null ? List.<LearningRequests.VideoChapterInput>of()
            : block.videoChapters();
        var lines = block.transcript() == null ? List.<LearningRequests.TranscriptLineInput>of() : block.transcript();
        if (chapters.isEmpty() && lines.isEmpty()) {
            return;
        }
        if (!BlockType.VIDEO.equals(block.blockType())) {
            throw BusinessException.validation(chapters.isEmpty() ? "transcript" : "videoChapters", "INVALID_VALUE",
                "Mốc và transcript chỉ dùng cho khối video.");
        }
        BigDecimal duration = block.assets().stream().filter(a -> AssetUsage.PRIMARY.equals(a.usage())).findFirst()
            .map(a -> repository.require(LearningAsset.class, a.assetId()).getDurationSeconds()).orElse(null);
        checkPlayerList("videoChapters", "mốc", LearningLimits.MAX_VIDEO_CHAPTERS,
            LearningLimits.MAX_CHAPTER_TITLE_LENGTH, duration, false, chapters.stream()
                .map(c -> c == null ? null : new PlayerItem(c.startSeconds(), c.title())).toList());
        checkPlayerList("transcript", "đoạn transcript", LearningLimits.MAX_TRANSCRIPT_LINES,
            LearningLimits.MAX_TRANSCRIPT_TEXT_LENGTH, duration, true, lines.stream()
                .map(t -> t == null ? null : new PlayerItem(t.startSeconds(), t.text())).toList());
    }

    private record PlayerItem(BigDecimal startSeconds, String label) {
    }

    private void checkPlayerList(String field, String noun, int maxCount, int maxLength, BigDecimal duration,
                                 boolean untimedAllowed, List<PlayerItem> items) {
        if (items.size() > maxCount) {
            throw BusinessException.validation(field, "TOO_MANY", "Tối đa " + maxCount + " " + noun + ".");
        }
        long untimed = items.stream().filter(i -> i != null && i.startSeconds() == null).count();
        if (untimedAllowed && untimed > 0 && untimed < items.size()) {
            throw BusinessException.validation(field, "INVALID_VALUE",
                "Các " + noun + " phải đều có thời điểm hoặc đều không có.");
        }
        boolean allUntimed = untimedAllowed && untimed > 0;
        BigDecimal previous = null;
        for (PlayerItem item : items) {
            String label = item == null || item.label() == null ? "" : item.label().strip();
            if (label.isEmpty() || label.length() > maxLength) {
                throw BusinessException.validation(field, "INVALID_VALUE",
                    "Nội dung của " + noun + " phải từ 1 đến " + maxLength + " ký tự.");
            }
            if (label.indexOf('\0') >= 0) {
                throw BusinessException.validation(field, "INVALID_VALUE",
                    "Nội dung của " + noun + " không được chứa ký tự NUL (PostgreSQL jsonb không lưu được).");
            }
            if (allUntimed) {
                continue;
            }
            BigDecimal start = item.startSeconds();
            if (start == null || start.signum() < 0) {
                throw BusinessException.validation(field, "INVALID_VALUE",
                    "Thời điểm của " + noun + " phải là số giây không âm.");
            }
            if (previous != null && start.compareTo(previous) <= 0) {
                throw BusinessException.validation(field, "INVALID_VALUE",
                    "Thời điểm của " + noun + " phải tăng dần.");
            }
            if (duration != null && start.compareTo(duration) > 0) {
                throw BusinessException.validation(field, "INVALID_VALUE",
                    "Thời điểm của " + noun + " vượt quá thời lượng video.");
            }
            previous = start;
        }
    }

    private LearningAsset usableAsset(Course course, Long id) {
        LearningAsset asset = repository.require(LearningAsset.class, id);
        if (!course.getOwnerOrgId().equals(asset.getOwnerOrgId()) || !AssetStatus.READY.equals(asset.getStatus())
            || Boolean.TRUE.equals(asset.getIsDeleted())) {
            throw new BusinessException(LearningResponseCode.ASSET_INVALID);
        }
        return asset;
    }

    /** Ảnh dùng trong chữ của bài phải là ảnh đã sẵn sàng của đơn vị sở hữu khóa. */
    void requireTextImage(Course course, Long assetId) {
        if (!isTextImage(usableAsset(course, assetId))) {
            throw new BusinessException(LearningResponseCode.ASSET_INVALID);
        }
    }

    private static boolean isTextImage(LearningAsset asset) {
        return Set.of(MediaType.IMAGE_PNG_VALUE, MediaType.IMAGE_JPEG_VALUE, MediaMime.IMAGE_WEBP)
            .contains(asset.getMimeType());
    }

    private void publishLessonQuizzes(Course course, Long revisionId) {
        repository.lessons(revisionId).stream()
            .filter(lesson -> LessonType.QUIZ.equals(lesson.getLessonType()) && lesson.getQuizId() != null)
            .map(CourseLesson::getQuizId)
            .distinct()
            .forEach(quizId -> quizzes.publishDraftQuiz(course.getId(), quizId));
    }

    /** Bài thi cuối còn nháp được xuất bản cùng khóa: khóa bị từ chối thì đề cũng vẫn là nháp. */
    private void publishFinalExam(Course course, Long revisionId) {
        Long quizId = finalQuizId(revisionId);
        if (quizId == null) {
            return;
        }
        try {
            quizzes.publishDraftQuiz(course.getId(), quizId);
        } catch (BusinessException e) {
            // Nói rõ lý do nằm ở bài thi cuối để trang mở đúng bước; giao dịch vẫn bị hủy vì lỗi được ném tiếp.
            throw BusinessException.field(LearningResponseCode.FINAL_EXAM_UNPUBLISHED, "finalQuizId",
                "INVALID_VALUE", e.getMessage());
        }
    }

    private void requirePublishable(Course course, CourseRevision revision) {
        if (!CourseStatus.ACTIVE.equals(course.getLifecycleStatus()) || revision.getTitle() == null
            || revision.getTitle().isBlank() || revision.getLevel() == null) {
            throw new BusinessException(LearningResponseCode.NOT_PUBLISHABLE);
        }
        validateCatalog(course, revision.getProgramId(), revision.getModuleId(), true);
        var detail = authoredDetail(course, revision);
        long requiredLessons = 0;
        if (detail.chapters().isEmpty()) {
            throw new BusinessException(LearningResponseCode.NOT_PUBLISHABLE);
        }
        List<FieldViolation> problems = new ArrayList<>();
        for (int c = 0; c < detail.chapters().size(); c++) {
            var chapter = detail.chapters().get(c);
            if (chapter.lessons().isEmpty()) {
                throw new BusinessException(LearningResponseCode.NOT_PUBLISHABLE);
            }
            for (int l = 0; l < chapter.lessons().size(); l++) {
                var lesson = chapter.lessons().get(l);
                if (lesson.lesson().isRequired()) {
                    requiredLessons++;
                }
                if (LessonType.SCORM.equals(lesson.lesson().lessonType())) {
                    scorm.validate(lesson.lesson().scormPackageId(), course.getOwnerOrgId(), true);
                    continue;
                }
                if (LessonType.QUIZ.equals(lesson.lesson().lessonType())) {
                    Optional<LearningQuizDirectory.QuizRef> quiz = lesson.lesson().quizId() == null
                        ? Optional.empty() : quizzes.find(lesson.lesson().quizId());
                    if (quiz.isEmpty() || !quiz.get().published() || !course.getId().equals(quiz.get().courseId())) {
                        throw new BusinessException(LearningResponseCode.QUIZ_LESSON_UNLINKED);
                    }
                    continue;
                }
                if (lesson.blocks().isEmpty() || lesson.blocks().stream().noneMatch(b -> b.block().isRequired())) {
                    throw new BusinessException(LearningResponseCode.NOT_PUBLISHABLE);
                }
                for (int b = 0; b < lesson.blocks().size(); b++) {
                    var block = lesson.blocks().get(b);
                    validatePublishedBlock(block);
                    problems.addAll(roleplayProblems("chapters[" + c + "].lessons[" + l + "].blocks[" + b + "].",
                        lesson.lesson().title(), block.block()));
                }
            }
        }
        if (requiredLessons == 0) {
            throw new BusinessException(LearningResponseCode.NOT_PUBLISHABLE);
        }
        if (!problems.isEmpty()) {
            throw new BusinessException(LearningResponseCode.NOT_PUBLISHABLE, problems);
        }
        if (revision.getCoverAssetId() != null) {
            usableAsset(course, revision.getCoverAssetId());
        }
        // Bài thi cuối khóa (nếu có) phải là đề FINAL_EXAM đã xuất bản, chưa xóa, của chính khóa này.
        if (detail.finalQuizId() != null) {
            var quiz = quizzes.find(detail.finalQuizId());
            if (quiz.isEmpty() || !quiz.get().published() || !quiz.get().finalExam()
                || !course.getId().equals(quiz.get().courseId())) {
                throw new BusinessException(LearningResponseCode.FINAL_EXAM_UNPUBLISHED);
            }
        }
    }

    /** Lỗi Kịch bản của một khối, kèm đường dẫn và tên bài, khối để người soạn tới thẳng chỗ thiếu. */
    private static List<FieldViolation> roleplayProblems(String path, String lesson,
                                                         LearningViews.LessonBlockView block) {
        String title = block.title() == null || block.title().isBlank() ? "Mô phỏng luồng" : block.title();
        String named = "Bài “" + lesson + "”, khối “" + title + "”: ";

        return RoleplayPublishRules.problems(block.completionMode(), block.flow(), block.roleplay()).stream()
            .map(problem -> new FieldViolation(path + problem.field(), problem.code(), named + problem.message()))
            .toList();
    }

    private void validatePublishedBlock(LearningDetails.BlockDetail detail) {
        var block = detail.block();
        boolean valid = switch (block.blockType()) {
            case BlockType.TEXT -> block.body() != null && !block.body().isBlank() && block.bodyFormat() != null;
            case BlockType.PROCESS -> !detail.steps().isEmpty();
            case BlockType.FLOW -> FlowModelRules.stepCount(block.flow()) > 0;
            case BlockType.VIDEO, BlockType.PDF -> detail.assets().stream()
                .filter(a -> AssetUsage.PRIMARY.equals(a.usage().usage())).count() == 1;
            case BlockType.IMAGE, BlockType.ATTACHMENT -> !detail.assets().isEmpty();
            default -> false;
        };
        if (!valid || detail.assets().stream()
            .anyMatch(a -> a.asset() == null || !AssetStatus.READY.equals(a.asset().status()))) {
            throw new BusinessException(LearningResponseCode.NOT_PUBLISHABLE);
        }
    }

    private void cloneContent(Course course, CourseRevision source, CourseRevision target, String actor,
                              boolean keepQuizLinks) {
        var original = authoredDetail(repository.require(Course.class, source.getCourseId()), source);
        target.setBasedOnRevisionId(source.getId());
        // A draft cloned from AI-generated content is still AI-generated: publishing it asks for the review again.
        target.setAiGenerated(source.isAiGenerated());
        target.setProgramId(source.getProgramId());
        target.setModuleId(source.getModuleId());
        target.setSummary(source.getSummary());
        target.setLevel(source.getLevel());
        target.setDefaultRequirement(source.getDefaultRequirement());
        target.setCoverAssetId(source.getCoverAssetId());
        target.setCoverIcon(source.getCoverIcon());
        target.setCoverColor(source.getCoverColor());
        repository.save(target, actor);
        var chapters = original.chapters().stream().map(c -> new LearningRequests.ChapterInput(c.chapter().title(),
            c.lessons().stream().map(l -> new LearningRequests.LessonInput(l.lesson().title(), l.lesson().lessonType(),
                l.lesson().estimatedDurationSeconds(), l.lesson().isRequired(),
                keepQuizLinks ? l.lesson().quizId() : null, l.blocks().stream()
                    .map(b -> new LearningRequests.BlockInput(b.block().blockType(), b.block().title(),
                        b.block().body(), b.block().bodyFormat(), b.block().completionMode(),
                        b.block().completionThreshold(), b.block().isRequired(), b.assets().stream()
                            .map(a -> new LearningRequests.AssetUse(a.usage().assetId(), a.usage().usage(),
                                a.usage().caption(), a.usage().altText())).toList(), b.steps().stream()
                            .map(s -> new LearningRequests.StepInput(s.title(), s.description())).toList(),
                        b.block().videoChapters().stream().map(ch -> new LearningRequests.VideoChapterInput(
                            ch.startSeconds(), ch.title())).toList(), b.block().transcript().stream()
                            .map(t -> new LearningRequests.TranscriptLineInput(t.startSeconds(), t.text())).toList(),
                        b.block().allowSeeking(), b.block().flow(), b.block().roleplay()))
                    .toList(), l.lesson().scormPackageId(), l.lesson().scormCompletionRule()))
                .toList())).toList();
        var payload = new LearningRequests.DraftContent(source.getProgramId(), source.getModuleId(),
            source.getTitle(), source.getSummary(), source.getLevel(), source.getDefaultRequirement(),
            source.getCoverAssetId(), source.getCoverIcon(), source.getCoverColor(),
            original.objectives().stream().map(LearningViews.CourseObjectiveView::description).toList(), chapters,
            original.completionRule().rewardPoints(), keepQuizLinks ? original.finalQuizId() : null);
        tree.write(target.getId(), payload, actor);
        repository.flush();
        var sourceLessons = repository.lessons(source.getId());
        var targetLessons = repository.lessons(target.getId());
        Map<Long, Long> lessonIds = new HashMap<>();
        boolean sameCourse = source.getCourseId().equals(target.getCourseId());
        for (int index = 0; index < sourceLessons.size(); index++) {
            var sourceLesson = sourceLessons.get(index);
            var targetLesson = targetLessons.get(index);
            lessonIds.put(sourceLesson.getId(), targetLesson.getId());
            if (sameCourse) {
                // Trỏ tới bài gốc đầu tiên, không phải bản sao liền trước (xem CourseLesson.sourceLessonId).
                repository.linkSourceLesson(targetLesson, sourceLesson.getSourceLessonId() != null
                    ? sourceLesson.getSourceLessonId() : sourceLesson.getId());
            }
        }
        resourceExtensions.forEach(extension -> extension.cloneResources(source.getId(), target.getId(), lessonIds));
        var rule = repository.rules(target.getId()).get(0);
        rule.setRewardPoints(payload.rewardPoints());
        rule.setFinalQuizId(keepQuizLinks ? original.finalQuizId() : null);
        repository.save(rule, actor);
        writeFinalAssessment(target, payload.finalQuizId() == null ? null
            : quizzes.find(payload.finalQuizId()).orElse(null), actor);
    }

    /**
     * Lần học chưa có tương tác nào chuyển sang bản vừa xuất bản, như chế độ transfer_unstarted: lần cũ thành
     * withdrawn để giữ lịch sử, lần mới cùng nguồn ghi danh, mọi nghĩa vụ đang hiệu lực trỏ sang lần mới.
     */
    private void moveUntouchedLearning(Course course, CourseRevision revision, String actor) {
        for (CourseEnrollment previous : repository.untouchedEnrollments(course.getId(), revision.getId())) {
            previous.setStatus(ProgressStatus.WITHDRAWN);
            repository.save(previous, actor);
            CourseEnrollment next = new CourseEnrollment();
            next.setCourseId(course.getId());
            next.setRevisionId(revision.getId());
            next.setUserId(previous.getUserId());
            next.setCycleNo(previous.getCycleNo() + 1);
            next.setEnrollmentOrigin(previous.getEnrollmentOrigin());
            next.setSelfEnrolledAt(previous.getSelfEnrolledAt());
            next.setOrgIdSnapshot(previous.getOrgIdSnapshot());
            next.setTeamIdSnapshot(previous.getTeamIdSnapshot());
            next.setEnrolledAt(previous.getEnrolledAt());
            next.setStatus(ProgressStatus.NOT_STARTED);
            next.setProgressPercent(BigDecimal.ZERO);
            repository.save(next, actor);
            var obligations = repository.enrollmentRecipients(previous.getId());
            for (AssignmentRecipient obligation : obligations) {
                obligation.setEnrollmentId(next.getId());
                repository.save(obligation, actor);
            }
            audit.record(actor, AuditAction.ENROLLMENT_TRANSFERRED, "course_enrollment", previous.getId().toString(),
                course.getOwnerOrgId(), Map.of("previousRevisionId", previous.getRevisionId(),
                    "revisionId", revision.getId(), "enrollmentId", next.getId(),
                    "reason", "Tự động chuyển khi xuất bản phiên bản " + revision.getRevisionNo(),
                    "previousStatus", ProgressStatus.NOT_STARTED,
                    "affectedRecipientIds", obligations.stream().map(AssignmentRecipient::getId).toList()));
        }
    }

    private void record(String actor, String action, Course course) {
        audit.record(actor, action, "course", course.getId().toString(), course.getOwnerOrgId(), Map.of());
    }
}
