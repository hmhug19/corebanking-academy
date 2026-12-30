package vn.com.coreacademy.learning.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.constants.LearningCodes.AssignmentStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.BlockType;
import vn.com.coreacademy.learning.constants.LearningCodes.CatalogStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.dto.DraftSignal;
import vn.com.coreacademy.learning.dto.LearningViews;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RecipientStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderKind;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionState;
import vn.com.coreacademy.learning.constants.LearningCodes.ShareStatus;
import vn.com.coreacademy.learning.entity.AssignmentRecipient;
import vn.com.coreacademy.learning.entity.AssignmentTarget;
import vn.com.coreacademy.learning.entity.BlockAsset;
import vn.com.coreacademy.learning.entity.BlockProgress;
import vn.com.coreacademy.learning.entity.BusinessModule;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseAssessment;
import vn.com.coreacademy.learning.entity.CourseAssignment;
import vn.com.coreacademy.learning.entity.CourseChapter;
import vn.com.coreacademy.learning.entity.CourseCollaborator;
import vn.com.coreacademy.learning.entity.CourseCompletionRule;
import vn.com.coreacademy.learning.entity.CourseEnrollment;
import vn.com.coreacademy.learning.entity.CourseLesson;
import vn.com.coreacademy.learning.entity.CourseObjective;
import vn.com.coreacademy.learning.entity.CourseRevision;
import vn.com.coreacademy.learning.entity.CourseShare;
import vn.com.coreacademy.learning.entity.LearningAsset;
import vn.com.coreacademy.learning.entity.LearningGroup;
import vn.com.coreacademy.learning.entity.LearningGroupMember;
import vn.com.coreacademy.learning.entity.LearningRecord;
import vn.com.coreacademy.learning.entity.LearningReminder;
import vn.com.coreacademy.learning.entity.LessonBlock;
import vn.com.coreacademy.learning.entity.LessonProgress;
import vn.com.coreacademy.learning.entity.ProcessStep;
import vn.com.coreacademy.learning.entity.RecipientTargetSource;
import vn.com.coreacademy.learning.entity.TrainingField;
import vn.com.coreacademy.learning.entity.TrainingProgram;
import vn.com.coreacademy.learning.entity.VideoWatchRange;
import vn.com.coreacademy.learning.exception.LearningResponseCode;

/** Truy cập scalar entity, không có quan hệ JPA hay FK; query nghiệp vụ chỉ đặt tại repository. */
@Repository
@RequiredArgsConstructor
public class LearningRepository {
    private final EntityManager entityManager;

    public boolean quizLinked(Long quizId) {
        return entityManager.createQuery("""
            select count(l)
            from CourseLesson l
            where l.quizId = :id
            """, Long.class)
            .setParameter("id", quizId).getSingleResult() > 0
            || entityManager.createQuery("""
                select count(r)
                from CourseCompletionRule r
                where r.finalQuizId = :id
                """, Long.class).setParameter("id", quizId).getSingleResult() > 0
            || entityManager.createQuery("""
                select count(a)
                from CourseAssessment a
                where a.placement = :placement and a.assessmentRevisionId = :id
                """, Long.class).setParameter("id", quizId)
                .setParameter("placement", CourseAssessment.PLACEMENT_FINAL).getSingleResult() > 0;
    }

    /** Published revisions freeze exam configuration; closing must also preserve current and unfinished learning. */
    public boolean quizProtected(Long quizId, boolean closing) {
        return Boolean.TRUE.equals(entityManager.createNativeQuery("""
            select exists (
                select 1 from learning_hub.course_revisions r
                join learning_hub.courses c on c.course_id = r.course_id
                where r.state = :published and (
                    exists (select 1 from learning_hub.course_lessons l
                        join learning_hub.course_chapters ch on ch.chapter_id = l.chapter_id
                        where ch.revision_id = r.revision_id and l.quiz_id = :id)
                    or exists (select 1 from learning_hub.course_completion_rules cr
                        where cr.revision_id = r.revision_id and cr.final_quiz_id = :id)
                    or exists (select 1 from learning_hub.course_assessments ca
                        where ca.revision_id = r.revision_id and ca.assessment_revision_id = :id)
                ) and (not :closing or c.published_revision_id = r.revision_id
                    or exists (select 1 from learning_hub.course_enrollments e
                        where e.revision_id = r.revision_id and e.status in (:notStarted, :inProgress)))
            )
            """).setParameter("id", quizId).setParameter("closing", closing)
            .setParameter("published", RevisionState.PUBLISHED)
            .setParameter("notStarted", ProgressStatus.NOT_STARTED)
            .setParameter("inProgress", ProgressStatus.IN_PROGRESS).getSingleResult());
    }

    public <T> T require(Class<T> type, Long id) {
        T value = id == null ? null : entityManager.find(type, id);
        if (value == null) {
            throw new BusinessException(LearningResponseCode.NOT_FOUND);
        }
        return value;
    }

    public <T extends LearningRecord> T save(T value, String actor) {
        if (value.getCreatedBy() == null) {
            value.setCreatedBy(actor);
        }
        value.setUpdatedBy(actor);
        if (!entityManager.contains(value)) {
            entityManager.persist(value);
        }
        return value;
    }

    public void remove(LearningRecord value) {
        entityManager.remove(value);
    }

    public void flush() {
        entityManager.flush();
    }

    public void refresh(LearningRecord value) {
        entityManager.refresh(value);
    }

    public void incrementVersion(LearningRecord value) {
        entityManager.lock(value, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
    }

    /**
     * Báo cho mọi instance backend. PostgreSQL chỉ gửi khi transaction commit, nên lần lưu bị hủy không báo gì và ai
     * nhận tin cũng đọc được dữ liệu mới.
     */
    public void signal(DraftSignal signal) {
        entityManager.createNativeQuery("select count(*) from pg_notify(:channel, :payload)")
            .setParameter("channel", DraftSignal.CHANNEL).setParameter("payload", signal.encode()).getSingleResult();
    }

    /**
     * Đổi chỗ bài trong cây mà không đụng version, updated_by và update_time: vị trí thuộc cấu trúc khóa, nên chèn
     * hoặc sắp lại bài không biến các bài khác thành "vừa sửa".
     */
    public void placeLesson(CourseLesson lesson, Long chapterId, int sortNo) {
        entityManager.createQuery("""
            update CourseLesson l set l.chapterId = :chapter, l.sortNo = :sort where l.id = :id
            """).setParameter("chapter", chapterId).setParameter("sort", sortNo)
            .setParameter("id", lesson.getId()).executeUpdate();
        entityManager.refresh(lesson);
    }

    /** Ghi bài gốc của bản sao vừa tạo; giữ version 0 để nhận ra bài chưa ai sửa (CourseLesson.untouchedCopy). */
    public void linkSourceLesson(CourseLesson lesson, Long sourceLessonId) {
        entityManager.createQuery("""
            update CourseLesson l set l.sourceLessonId = :source where l.id = :id
            """).setParameter("source", sourceLessonId).setParameter("id", lesson.getId()).executeUpdate();
        entityManager.refresh(lesson);
    }

    public boolean teamInUse(Long teamId) {
        return Boolean.TRUE.equals(entityManager.createNativeQuery("""
            select exists (select 1 from learning_hub.courses where owner_team_id = :id)
                or exists (select 1 from learning_hub.assignment_targets where team_id = :id)
                or exists (select 1 from learning_hub.assignment_recipients where team_id_snapshot = :id)
                or exists (select 1 from learning_hub.course_enrollments where team_id_snapshot = :id)
                or exists (select 1 from learning_hub.learning_paths where owner_team_id = :id)
            """).setParameter("id", teamId).getSingleResult());
    }

    private <T> List<T> query(String jpql, Class<T> type, Map<String, Object> parameters) {
        var query = entityManager.createQuery(jpql, type);
        parameters.forEach(query::setParameter);
        return query.getResultList();
    }

    public List<TrainingField> fields(Long orgId) {
        return query("""
            select f
            from TrainingField f
            where f.ownerOrgId = :org
            order by f.createTime, f.id
            """, TrainingField.class, Map.of("org", orgId));
    }

    public List<TrainingProgram> programs(Long orgId) {
        return query("""
            select p
            from TrainingProgram p
            where p.ownerOrgId = :org
            order by p.createTime, p.id
            """, TrainingProgram.class, Map.of("org", orgId));
    }

    public List<Long> scopedProgramIds(Long orgId, Collection<Long> teams, String ownerId) {
        return query("""
            select distinct r.programId
            from CourseRevision r, Course c
            where r.courseId = c.id and c.ownerOrgId = :org and r.programId is not null
              and (c.ownerTeamId in :teams or c.ownerUserId = :owner)
            """, Long.class, Map.of("org", orgId, "teams", teams.isEmpty() ? List.of(-1L) : teams,
                "owner", ownerId == null ? "" : ownerId));
    }

    /** Khóa của đơn vị kèm bản đang hiển thị (bản xuất bản, nếu chưa có thì bản mới nhất) đã xếp vào chương trình. */
    public List<Object[]> treeCourses(Long orgId) {
        return query("""
            select c, r
            from Course c, CourseRevision r
            where r.courseId = c.id
              and c.ownerOrgId = :org
              and r.programId is not null
              and r.id = coalesce(c.publishedRevisionId,
                  (select max(x.id) from CourseRevision x where x.courseId = c.id))
            order by c.createTime, c.id
            """, Object[].class, Map.of("org", orgId));
    }

    /** Lĩnh vực còn chương trình hoặc phân hệ thì không xóa được. */
    public boolean fieldInUse(Long fieldId) {
        return Boolean.TRUE.equals(entityManager.createNativeQuery("""
            select exists (select 1 from learning_hub.training_programs where field_id = :id)
                or exists (select 1 from learning_hub.business_modules where field_id = :id)
            """).setParameter("id", fieldId).getSingleResult());
    }

    /** Chương trình còn khóa học (mọi bản) hoặc câu hỏi trong ngân hàng thì không xóa được. */
    public boolean programInUse(Long programId) {
        return Boolean.TRUE.equals(entityManager.createNativeQuery("""
            select exists (select 1 from learning_hub.course_revisions where program_id = :id)
                or exists (select 1 from learning_hub.questions where program_id = :id and not is_deleted)
            """).setParameter("id", programId).getSingleResult());
    }

    public boolean moduleInUse(Long moduleId) {
        return Boolean.TRUE.equals(entityManager.createNativeQuery("""
            select exists (select 1 from learning_hub.course_revisions where module_id = :id)
            """).setParameter("id", moduleId).getSingleResult());
    }

    public List<BusinessModule> modules(Long fieldId) {
        return query("""
            select m
            from BusinessModule m
            where m.fieldId = :id
            order by m.sortNo, m.id
            """, BusinessModule.class, Map.of("id", fieldId));
    }

    public Map<Long, String> courseTitles(Collection<Long> courseIds) {
        return query("""
            select c.id, r.title
            from Course c, CourseRevision r
            where c.id in :ids
              and r.id = coalesce(c.publishedRevisionId,
                  (select max(x.id) from CourseRevision x where x.courseId = c.id))
            """, Object[].class, Map.of("ids", courseIds)).stream()
            .collect(Collectors.toMap(row -> (Long) row[0], row -> (String) row[1]));
    }

    public List<CourseRevision> revisions(Long courseId) {
        return query("""
            select r
            from CourseRevision r
            where r.courseId = :id
            order by r.revisionNo desc
            """, CourseRevision.class, Map.of("id", courseId));
    }

    public List<CourseObjective> objectives(Long revisionId) {
        return query("""
            select o
            from CourseObjective o
            where o.revisionId = :id
            order by o.sortNo, o.id
            """, CourseObjective.class, Map.of("id", revisionId));
    }

    public List<CourseChapter> chapters(Long revisionId) {
        return query("""
            select c
            from CourseChapter c
            where c.revisionId = :id
            order by c.sortNo, c.id
            """, CourseChapter.class, Map.of("id", revisionId));
    }

    public List<CourseLesson> lessons(Long revisionId) {
        return query("""
            select l
            from CourseLesson l, CourseChapter c
            where l.chapterId = c.id
            and c.revisionId = :id
            order by c.sortNo, l.sortNo, l.id
            """, CourseLesson.class, Map.of("id", revisionId));
    }

    public List<LessonBlock> blocks(Long revisionId) {
        return query("""
            select b
            from LessonBlock b, CourseLesson l, CourseChapter c
            where b.lessonId = l.id
            and l.chapterId = c.id
            and c.revisionId = :id
            order by b.sortNo, b.id
            """, LessonBlock.class, Map.of("id", revisionId));
    }

    public List<LessonBlock> lessonBlocks(Long lessonId) {
        return query("""
            select b
            from LessonBlock b
            where b.lessonId = :id
            order by b.sortNo, b.id
            """, LessonBlock.class, Map.of("id", lessonId));
    }

    public List<ProcessStep> lessonSteps(Long lessonId) {
        return query("""
            select s
            from ProcessStep s, LessonBlock b
            where s.blockId = b.id and b.lessonId = :id
            order by s.sortNo, s.id
            """, ProcessStep.class, Map.of("id", lessonId));
    }

    public List<BlockAsset> blockAssetLinks(Long blockId) {
        return query("""
            select a from BlockAsset a where a.blockId = :id order by a.sortNo, a.id
            """, BlockAsset.class, Map.of("id", blockId));
    }

    /** Ghi người vừa gõ vào bài mà không tăng version; aiState chỉ áp cho bài của khóa do AI viết. */
    public void textEdited(Long lessonId, String actor, String aiState) {
        entityManager.createQuery("""
            update CourseLesson l
            set l.updatedBy = :actor, l.updateTime = :now,
                l.aiState = case when l.aiState is null then null else :edited end
            where l.id = :id
            """).setParameter("actor", actor).setParameter("now", Instant.now())
            .setParameter("edited", aiState).setParameter("id", lessonId).executeUpdate();
    }

    public List<BlockAsset> lessonAssetLinks(Long lessonId) {
        return query("""
            select a
            from BlockAsset a, LessonBlock b
            where a.blockId = b.id and b.lessonId = :id
            order by a.sortNo, a.id
            """, BlockAsset.class, Map.of("id", lessonId));
    }

    /** Số khối của các bài khác trong bản nháp: giới hạn khối tính trên cả khóa. */
    public long blocksOutside(Long revisionId, Long lessonId) {
        return entityManager.createQuery("""
            select count(b)
            from LessonBlock b, CourseLesson l, CourseChapter c
            where b.lessonId = l.id and l.chapterId = c.id and c.revisionId = :revision and l.id <> :lesson
            """, Long.class).setParameter("revision", revisionId).setParameter("lesson", lessonId).getSingleResult();
    }

    /** Mã Kịch bản của các bài khác: mỗi mã chỉ dùng một lần trong khóa. */
    @SuppressWarnings("unchecked")
    public List<String> roleplayKeysOutside(Long revisionId, Long lessonId) {
        return entityManager.createNativeQuery("""
            select b.roleplay_model ->> 'key'
            from learning_hub.lesson_blocks b
            join learning_hub.course_lessons l on l.lesson_id = b.lesson_id
            join learning_hub.course_chapters c on c.chapter_id = l.chapter_id
            where c.revision_id = :revision and l.lesson_id <> :lesson and b.roleplay_model is not null
            """).setParameter("revision", revisionId).setParameter("lesson", lessonId).getResultList();
    }

    public List<ProcessStep> steps(Long revisionId) {
        return query("""
            select s
            from ProcessStep s, LessonBlock b, CourseLesson l, CourseChapter c
            where s.blockId = b.id
            and b.lessonId = l.id
            and l.chapterId = c.id
            and c.revisionId = :id
            order by s.sortNo, s.id
            """, ProcessStep.class, Map.of("id", revisionId));
    }

    public List<BlockAsset> assetLinks(Long revisionId) {
        return query("""
            select a
            from BlockAsset a, LessonBlock b, CourseLesson l, CourseChapter c
            where a.blockId = b.id
            and b.lessonId = l.id
            and l.chapterId = c.id
            and c.revisionId = :id
            order by a.sortNo, a.id
            """, BlockAsset.class, Map.of("id", revisionId));
    }

    public List<LearningAsset> assets(List<Long> ids) {
        return query("""
            select a
            from LearningAsset a
            where a.id in :ids
            """, LearningAsset.class, Map.of("ids", ids.isEmpty() ? List.of(-1L) : ids));
    }

    public List<CourseCompletionRule> rules(Long revisionId) {
        return query("""
            select r
            from CourseCompletionRule r
            where r.revisionId = :id
            """, CourseCompletionRule.class, Map.of("id", revisionId));
    }

    public List<CourseAssessment> assessments(Long revisionId) {
        return query("""
            select a
            from CourseAssessment a
            where a.revisionId = :id
            """, CourseAssessment.class, Map.of("id", revisionId));
    }

    /** Dòng bài kiểm tra cuối khóa của revision (tối đa một); không có thì khóa không yêu cầu bài thi cuối. */
    public Optional<CourseAssessment> finalAssessment(Long revisionId) {
        return assessments(revisionId).stream()
            .filter(a -> CourseAssessment.PLACEMENT_FINAL.equals(a.getPlacement())).findFirst();
    }

    public List<LearningGroup> groups(Long orgId) {
        return query("""
            select g
            from LearningGroup g
            where g.ownerOrgId = :id
            order by g.id
            """, LearningGroup.class, Map.of("id", orgId));
    }

    public List<LearningGroupMember> members(Long groupId) {
        return query("""
            select m
            from LearningGroupMember m
            where m.groupId = :id
            and m.leftAt is null
            order by m.userId
            """, LearningGroupMember.class, Map.of("id", groupId));
    }

    /** Theo thứ tự mời. */
    public List<CourseCollaborator> collaborators(Long courseId) {
        return query("""
            select c
            from CourseCollaborator c
            where c.courseId = :id
            order by c.id
            """, CourseCollaborator.class, Map.of("id", courseId));
    }

    public Optional<CourseCollaborator> collaborator(Long courseId, String userId) {
        return query("""
            select c
            from CourseCollaborator c
            where c.courseId = :id and c.userId = :user
            """, CourseCollaborator.class, Map.of("id", courseId, "user", userId)).stream().findFirst();
    }

    /** Bài chứa khối Mô phỏng luồng này của bản nháp; rỗng khi khối không có hoặc là loại khác. */
    public Optional<Long> flowLesson(Long revisionId, Long blockId) {
        return query("""
            select l.id
            from LessonBlock b, CourseLesson l, CourseChapter c
            where b.id = :block and b.blockType = :flow and l.id = b.lessonId and c.id = l.chapterId
              and c.revisionId = :revision
            """, Long.class, Map.of("block", blockId, "revision", revisionId, "flow", BlockType.FLOW)).stream()
            .findFirst();
    }

    public List<Course> coursesUsingScorm(Long packageId) {
        return query("""
            select distinct k
            from Course k, CourseRevision r, CourseChapter c, CourseLesson l
            where l.scormPackageId = :id and c.id = l.chapterId and r.id = c.revisionId and k.id = r.courseId
            """, Course.class, Map.of("id", packageId));
    }

    public List<CourseShare> shares(Long courseId) {
        return query("""
            select s
            from CourseShare s
            where s.courseId = :id
            order by s.id
            """, CourseShare.class, Map.of("id", courseId));
    }

    public List<CourseShare> activeShares() {
        return query("""
            select s
            from CourseShare s
            where s.status = :status
            """, CourseShare.class, Map.of("status", ShareStatus.ACTIVE));
    }

    public List<CourseAssignment> assignments(Long courseId) {
        return query("""
            select a
            from CourseAssignment a
            where a.courseId = :id
            order by a.id desc
            """, CourseAssignment.class, Map.of("id", courseId));
    }

    public List<CourseAssignment> idempotentAssignment(String actor, String key) {
        return query("""
            select a
            from CourseAssignment a
            where a.assignedBy = :actor
            and a.idempotencyKey = :key
            """, CourseAssignment.class, Map.of("actor", actor, "key", key));
    }

    /** Đợt giao của một lộ trình cho đúng khóa và phiên bản; unique index bảo đảm tối đa một dòng. */
    public Optional<CourseAssignment> pathAssignment(Long pathId, Long courseId, Long revisionId) {
        return query("""
            select a
            from CourseAssignment a
            where a.pathId = :path
            and a.courseId = :course
            and a.revisionId = :revision
            """, CourseAssignment.class, Map.of("path", pathId, "course", courseId, "revision", revisionId))
            .stream().findFirst();
    }

    /** Nghĩa vụ còn hiệu lực mà một lộ trình đã tạo cho một người, qua mọi khóa và phiên bản. */
    public List<AssignmentRecipient> activePathRecipients(Long pathId, String userId) {
        return query("""
            select r
            from AssignmentRecipient r, CourseAssignment a
            where r.assignmentId = a.id
            and a.pathId = :path
            and r.userId = :user
            and r.status = :status
            order by r.id
            """, AssignmentRecipient.class, Map.of("path", pathId, "user", userId, "status", RecipientStatus.ACTIVE));
    }

    public Optional<AssignmentRecipient> recipient(Long assignmentId, String userId) {
        return query("""
            select r
            from AssignmentRecipient r
            where r.assignmentId = :id
            and r.userId = :user
            """, AssignmentRecipient.class, Map.of("id", assignmentId, "user", userId)).stream().findFirst();
    }

    public List<AssignmentTarget> targets(Long assignmentId) {
        return query("""
            select t
            from AssignmentTarget t
            where t.assignmentId = :id
            order by t.id
            """, AssignmentTarget.class, Map.of("id", assignmentId));
    }

    public List<AssignmentRecipient> recipients(Long assignmentId) {
        return query("""
            select r
            from AssignmentRecipient r
            where r.assignmentId = :id
            order by r.userId
            """, AssignmentRecipient.class, Map.of("id", assignmentId));
    }

    public List<AssignmentTarget> targets(Collection<Long> assignmentIds) {
        return query("""
            select t
            from AssignmentTarget t
            where t.assignmentId in :ids
            order by t.assignmentId, t.id
            """, AssignmentTarget.class, Map.of("ids", assignmentIds));
    }

    /** Mã khóa và tên của đúng bản đã giao cho mỗi đợt: [assignmentId, course code, revision title]. */
    public List<Object[]> assignmentCourses(Collection<Long> assignmentIds) {
        return query("""
            select a.id, c.code, v.title
            from CourseAssignment a, Course c, CourseRevision v
            where a.id in :ids
            and c.id = a.courseId
            and v.id = a.revisionId
            """, Object[].class, Map.of("ids", assignmentIds));
    }

    /**
     * Số người nhận còn hiệu lực theo đợt giao: [assignmentId, people, completed, overdue]. Hoàn thành theo trạng thái
     * lần học gắn với người nhận; quá hạn là chưa hoàn thành mà effectiveDueAt đã qua thời điểm now.
     */
    public List<Object[]> assignmentCounts(Collection<Long> assignmentIds, Instant now) {
        return query("""
            select r.assignmentId,
                count(r.id),
                sum(case when e.status = :completed then 1 else 0 end),
                sum(case when e.status <> :completed and r.effectiveDueAt < :now then 1 else 0 end)
            from AssignmentRecipient r, CourseEnrollment e
            where r.enrollmentId = e.id
            and r.assignmentId in :ids
            and r.status = :active
            group by r.assignmentId
            """, Object[].class, Map.of("ids", assignmentIds, "completed", ProgressStatus.COMPLETED, "now", now,
            "active", RecipientStatus.ACTIVE));
    }

    /** Người nhận còn hiệu lực và chưa hoàn thành lần học: đối tượng của nhắc học thủ công. */
    public List<AssignmentRecipient> unfinishedRecipients(Long assignmentId) {
        return query("""
            select r
            from AssignmentRecipient r, CourseEnrollment e
            where r.enrollmentId = e.id
            and r.assignmentId = :id
            and r.status = :active
            and e.status <> :completed
            order by r.userId
            """, AssignmentRecipient.class, Map.of("id", assignmentId, "active", RecipientStatus.ACTIVE,
            "completed", ProgressStatus.COMPLETED));
    }

    public List<String> existingReminderKeys(Collection<String> keys) {
        return query("""
            select m.idempotencyKey
            from LearningReminder m
            where m.idempotencyKey in :keys
            """, String.class, Map.of("keys", keys));
    }

    public List<RecipientTargetSource> sources(Long assignmentId) {
        return query("""
            select s
            from RecipientTargetSource s, AssignmentRecipient r
            where s.recipientId = r.id
            and r.assignmentId = :id
            order by s.id
            """, RecipientTargetSource.class, Map.of("id", assignmentId));
    }

    /** Any recorded interaction prevents treating an enrollment as untouched, even at zero percent. */
    public boolean enrollmentHasInteractions(Long enrollmentId) {
        return Boolean.TRUE.equals(entityManager.createNativeQuery("""
            select exists (select 1 from learning_hub.lesson_progress where enrollment_id = :id)
                or exists (select 1 from learning_hub.block_progress where enrollment_id = :id)
                or exists (select 1 from learning_hub.quiz_attempts where enrollment_id = :id)
                or exists (select 1 from learning_hub.scorm_registrations where enrollment_id = :id)
            """).setParameter("id", enrollmentId).getSingleResult());
    }

    /**
     * Lần học mới nhất của mỗi người trên khóa mà còn ở bản khác {@code revisionId} và chưa có tương tác nào: cùng
     * điều kiện "chưa đụng tới" với {@link #enrollmentHasInteractions} và xem trước chuyển phiên bản.
     */
    @SuppressWarnings("unchecked")
    public List<CourseEnrollment> untouchedEnrollments(Long courseId, Long revisionId) {
        return entityManager.createNativeQuery("""
            select e.*
            from learning_hub.course_enrollments e
            where e.course_id = :course and e.revision_id <> :revision and e.status = :notStarted
              and e.started_at is null and e.last_access_at is null and e.progress_percent = 0
              and not exists (select 1 from learning_hub.course_enrollments later
                              where later.course_id = e.course_id and later.user_id = e.user_id
                                and later.cycle_no > e.cycle_no)
              and not exists (select 1 from learning_hub.lesson_progress where enrollment_id = e.enrollment_id)
              and not exists (select 1 from learning_hub.block_progress where enrollment_id = e.enrollment_id)
              and not exists (select 1 from learning_hub.quiz_attempts where enrollment_id = e.enrollment_id)
              and not exists (select 1 from learning_hub.scorm_registrations where enrollment_id = e.enrollment_id)
            order by e.enrollment_id
            """, CourseEnrollment.class)
            .setParameter("course", courseId).setParameter("revision", revisionId)
            .setParameter("notStarted", ProgressStatus.NOT_STARTED).getResultList();
    }

    public List<CourseEnrollment> enrollmentHistory(Long courseId, String userId) {
        return query("""
            select e
            from CourseEnrollment e
            where e.courseId = :id
            and e.userId = :user
            order by e.cycleNo desc
            """, CourseEnrollment.class, Map.of("id", courseId, "user", userId));
    }

    public List<AssignmentRecipient> enrollmentRecipients(Long enrollmentId) {
        return query("""
            select r
            from AssignmentRecipient r, CourseAssignment a
            where r.enrollmentId = :id
            and r.assignmentId = a.id
            and r.status = :recipientStatus
            and a.status = :assignmentStatus
            """, AssignmentRecipient.class, Map.of("id", enrollmentId,
                "recipientStatus", RecipientStatus.ACTIVE, "assignmentStatus", AssignmentStatus.ACTIVE));
    }

    public List<LessonProgress> lessonProgress(Long enrollmentId) {
        return query("""
            select p
            from LessonProgress p
            where p.enrollmentId = :id
            order by p.id
            """, LessonProgress.class, Map.of("id", enrollmentId));
    }

    public List<BlockProgress> blockProgress(Long enrollmentId) {
        return query("""
            select p
            from BlockProgress p
            where p.enrollmentId = :id
            order by p.id
            """, BlockProgress.class, Map.of("id", enrollmentId));
    }

    public List<VideoWatchRange> watchRanges(Long progressId) {
        return query("""
            select r
            from VideoWatchRange r
            where r.blockProgressId = :id
            order by r.startSecond
            """, VideoWatchRange.class, Map.of("id", progressId));
    }

    public List<LearningReminder> reminders(Long recipientId) {
        return query("""
            select r
            from LearningReminder r
            where r.recipientId = :id
            order by r.id
            """, LearningReminder.class, Map.of("id", recipientId));
    }

    /** Thông báo gamification chưa bỏ đi của một người, mới nhất trước. */
    public List<LearningReminder> notices(String userId) {
        return entityManager.createQuery("""
            select m
            from LearningReminder m
            where m.userId = :user
            and m.kind <> :deadline
            and m.status = :pending
            order by m.id desc
            """, LearningReminder.class).setParameter("user", userId)
            .setParameter("deadline", ReminderKind.DEADLINE)
            .setParameter("pending", ReminderStatus.PENDING).setMaxResults(50).getResultList();
    }

    public List<LearningReminder> dueReminders(String userId) {
        return entityManager.createQuery("""
            select m
            from LearningReminder m, AssignmentRecipient r, CourseAssignment a, CourseEnrollment e
            where m.recipientId = r.id
            and r.assignmentId = a.id
            and r.enrollmentId = e.id
            and r.userId = :user
            and r.status = :recipientStatus
            and a.status = :assignmentStatus
            and e.status <> :completed
            and m.status = :pending
            and m.scheduledAt <= current_timestamp
            order by m.scheduledAt, m.id
            """, LearningReminder.class).setParameter("user", userId)
            .setParameter("recipientStatus", RecipientStatus.ACTIVE)
            .setParameter("assignmentStatus", AssignmentStatus.ACTIVE)
            .setParameter("completed", ProgressStatus.COMPLETED)
            .setParameter("pending", ReminderStatus.PENDING).setMaxResults(100).getResultList();
    }

    public List<LearningReminder> readReminders(String userId) {
        return query("""
            select m
            from LearningReminder m
            where m.status = :sent
            and ((m.recipientId is null and m.userId = :user)
                or m.recipientId in (select r.id from AssignmentRecipient r where r.userId = :user))
            order by m.sentAt desc, m.id desc
            """, LearningReminder.class, Map.of("user", userId, "sent", ReminderStatus.SENT));
    }

    /** Nhãn và liên kết thông báo chỉ từ recipient thuộc caller; tải gộp, không query theo từng thông báo. */
    public List<LearningViews.ReminderCourse> reminderCourses(String userId, Collection<Long> recipientIds) {
        if (recipientIds.isEmpty()) {
            return List.of();
        }
        return entityManager.createNativeQuery("""
            select r.recipient_id, a.course_id, coalesce(v.title, c.code), e.enrollment_id,
                   (r.status = :recipientActive and a.status = :assignmentActive
                    and c.lifecycle_status = :courseActive
                    and (p.program_id is null or p.status = :published)
                    and (f.field_id is null or f.status = :published)
                    and (m.module_id is null or m.status = :published))
            from learning_hub.assignment_recipients r
            join learning_hub.course_assignments a on a.assignment_id = r.assignment_id
            join learning_hub.course_enrollments e on e.enrollment_id = r.enrollment_id and e.user_id = r.user_id
            join learning_hub.courses c on c.course_id = a.course_id and c.course_id = e.course_id
            join learning_hub.course_revisions v on v.revision_id = e.revision_id
            left join learning_hub.training_programs p on p.program_id = v.program_id
            left join learning_hub.training_fields f on f.field_id = p.field_id
            left join learning_hub.business_modules m on m.module_id = v.module_id
            where r.user_id = :user and r.recipient_id in (:recipients)
            """, LearningViews.ReminderCourse.class)
            .setParameter("user", userId).setParameter("recipients", recipientIds)
            .setParameter("recipientActive", RecipientStatus.ACTIVE)
            .setParameter("assignmentActive", AssignmentStatus.ACTIVE)
            .setParameter("courseActive", CourseStatus.ACTIVE)
            .setParameter("published", CatalogStatus.PUBLISHED).getResultList();
    }

    public List<BlockAsset> assetUses(Long assetId) {
        return query("""
            select b
            from BlockAsset b
            where b.assetId = :id
            """, BlockAsset.class, Map.of("id", assetId));
    }

    public List<CourseRevision> assetCovers(Long assetId) {
        return query("""
            select r
            from CourseRevision r
            where r.coverAssetId = :id
            """, CourseRevision.class, Map.of("id", assetId));
    }

    /** Selected final exams for a page of revisions; explicit links override legacy completion rules. */
    public Map<Long, Long> finalQuizIds(Collection<Long> revisionIds) {
        Map<Long, Long> result = new HashMap<>();
        if (revisionIds.isEmpty()) {
            return result;
        }
        for (CourseCompletionRule rule : query("""
            select r from CourseCompletionRule r where r.revisionId in :ids
            """, CourseCompletionRule.class, Map.of("ids", revisionIds))) {
            if (rule.getFinalQuizId() != null) {
                result.put(rule.getRevisionId(), rule.getFinalQuizId());
            }
        }
        for (CourseAssessment exam : query("""
            select a from CourseAssessment a where a.revisionId in :ids and a.placement = :placement
            """, CourseAssessment.class, Map.of("ids", revisionIds, "placement", CourseAssessment.PLACEMENT_FINAL))) {
            result.put(exam.getRevisionId(), exam.getAssessmentRevisionId());
        }
        return result;
    }

    public List<CourseEnrollment> userEnrollments(String userId) {
        return query("""
            select e
            from CourseEnrollment e
            where e.userId = :user
            and e.status <> :withdrawn
            order by e.id desc
            """, CourseEnrollment.class, Map.of("user", userId, "withdrawn", ProgressStatus.WITHDRAWN));
    }

    public boolean courseCodeExists(String code) {
        return !query("""
            select c from Course c
            where lower(c.code) = lower(:code)
            """, Course.class, Map.of("code", code)).isEmpty();
    }
}
