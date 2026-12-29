package vn.com.coreacademy.assistant.drafting;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.constants.LearningCodes.BlockType;
import vn.com.coreacademy.learning.mapper.FlowModelJson;
import vn.com.coreacademy.learning.mapper.RoleplayModelJson;
import vn.com.coreacademy.learning.service.RoleplayPublishRules;

/**
 * The drafting sessions a Trợ lý ngoài drives, and their steps; every read of a session leaves out those of the
 * in-house assistant, which no longer drafts. A step in {@code proposing} waits for its proposal. Every transition is
 * one statement guarded by the state it expects, so a stray call cannot overwrite a later state.
 * States are bound from {@link DraftingStates}, never written into the SQL.
 */
@Repository
@RequiredArgsConstructor
public class CourseDraftingRepository {
    public record SessionRow(long id, String ownerUserId, long ownerOrgId, Long courseId, Long revisionId, int currentStep,
                             String status, OffsetDateTime createTime, OffsetDateTime updateTime, String sourceName) {
    }

    public record DraftingStepRow(long sessionId, int stepNo, String state, String proposal, String notes, int attempts,
                                  OffsetDateTime updateTime) {
    }

    /** A programme or module the author may pick, with the field it belongs to. */
    public record Candidate(long id, String name, long fieldId) {
    }

    /** A competency the author may pick for the course's questions. */
    public record Choice(long id, String name) {
    }

    /** A unit or team of the course's owner unit: {@code org} or {@code team}, with the unit a team belongs to. */
    public record Unit(String targetType, long id, String name, long orgId) {
    }

    /** The saved draft as the pre-publish check reads it; {@code finalQuizId} is the selected final exam, if any. */
    public record DraftSnapshot(String title, Long programId, String level, boolean hasObjective,
                                List<LessonSnapshot> lessons, Long finalQuizId) {
    }

    /** A lesson and its blocks, in outline order. */
    public record LessonSnapshot(String lessonType, Long quizId, Long scormPackageId, List<BlockSnapshot> blocks) {
    }

    /**
     * A block with what makes it complete: its text, its process or flow steps, its files, and whether its Kịch bản
     * still misses something ({@link RoleplayPublishRules}); a block without one misses nothing.
     */
    public record BlockSnapshot(String blockType, String body, int steps, int assets, boolean scenarioIncomplete) {
    }

    private static final RowMapper<SessionRow> SESSION = (rs, row) -> new SessionRow(rs.getLong("session_id"),
        rs.getString("owner_user_id"), rs.getLong("owner_org_id"), (Long) rs.getObject("course_id"),
        (Long) rs.getObject("revision_id"), rs.getInt("current_step"), rs.getString("status"),
        rs.getObject("create_time", OffsetDateTime.class), rs.getObject("update_time", OffsetDateTime.class),
        rs.getString("source_name"));
    private static final RowMapper<DraftingStepRow> STEP = (rs, row) -> new DraftingStepRow(rs.getLong("session_id"),
        rs.getInt("step_no"), rs.getString("state"), rs.getString("proposal"), rs.getString("notes"),
        rs.getInt("attempts"), rs.getObject("update_time", OffsetDateTime.class));

    private final NamedParameterJdbcTemplate jdbc;

    /** The parameters every guarded statement may name: the drafting states, bound instead of written as literals. */
    private static MapSqlParameterSource states() {
        return new MapSqlParameterSource()
            .addValue("proposing", DraftingStates.PROPOSING)
            .addValue("proposed", DraftingStates.PROPOSED)
            .addValue("confirmed", DraftingStates.CONFIRMED)
            .addValue("manualStep", DraftingStates.MANUAL)
            .addValue("active", DraftingStates.ACTIVE)
            .addValue("finished", DraftingStates.FINISHED)
            .addValue("manualSession", DraftingStates.MANUAL_SESSION)
            .addValue("external", DraftingStates.EXTERNAL);
    }

    // ---- sessions --------------------------------------------------------------------------------------------------

    /** The user's sessions a Trợ lý ngoài drives that are still going. */
    public int activeExternalSessions(String ownerUserId) {
        Integer count = jdbc.queryForObject("""
            SELECT count(*) FROM learning_hub.course_drafting_sessions
             WHERE owner_user_id = :user AND proposer = :external AND status = :active
            """, states().addValue("user", ownerUserId), Integer.class);
        return count == null ? 0 : count;
    }

    /** The server never receives the document, only its name for display. */
    public long insertExternalSession(String ownerUserId, long ownerOrgId, String sourceName) {
        return jdbc.queryForObject("""
            INSERT INTO learning_hub.course_drafting_sessions (owner_user_id, owner_org_id, current_step, status, hints,
                                                               proposer, source_name)
            VALUES (:owner, :org, :firstStep, :active, '{}'::jsonb, :external, :sourceName)
            RETURNING session_id
            """, states().addValue("owner", ownerUserId).addValue("org", ownerOrgId)
            .addValue("firstStep", DraftingStates.FIRST_STEP).addValue("sourceName", sourceName), Long.class);
    }

    public Optional<SessionRow> session(long sessionId) {
        return jdbc.query("""
            SELECT session_id, owner_user_id, owner_org_id, course_id, revision_id, current_step, status, create_time,
                   update_time, source_name
              FROM learning_hub.course_drafting_sessions
             WHERE session_id = :session AND proposer = :external
            """, states().addValue("session", sessionId), SESSION).stream().findFirst();
    }

    /** The session, locked until the transaction ends, so two confirms of one step run one after the other. */
    public Optional<SessionRow> lockSession(long sessionId) {
        return jdbc.query("""
            SELECT session_id, owner_user_id, owner_org_id, course_id, revision_id, current_step, status, create_time,
                   update_time, source_name
              FROM learning_hub.course_drafting_sessions
             WHERE session_id = :session AND proposer = :external
               FOR UPDATE
            """, states().addValue("session", sessionId), SESSION).stream().findFirst();
    }

    /** The author's latest session of the course, the one its edit page follows. */
    public Optional<SessionRow> latestForCourse(long courseId, String ownerUserId) {
        return jdbc.query("""
            SELECT session_id, owner_user_id, owner_org_id, course_id, revision_id, current_step, status, create_time,
                   update_time, source_name
              FROM learning_hub.course_drafting_sessions
             WHERE course_id = :course AND owner_user_id = :owner AND proposer = :external
             ORDER BY create_time DESC, session_id DESC
             LIMIT 1
            """, states().addValue("course", courseId).addValue("owner", ownerUserId), SESSION).stream().findFirst();
    }

    /** Step 1 is confirmed: the session holds the draft course it created and moves on to the step. */
    public void linkCourse(long sessionId, long courseId, long revisionId, int nextStep) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_sessions
               SET course_id = :course, revision_id = :revision, current_step = :next, update_time = now()
             WHERE session_id = :session
            """, Map.of("course", courseId, "revision", revisionId, "next", nextStep, "session", sessionId));
    }

    public void confirmStep(long sessionId, int stepNo) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_steps
               SET state = :confirmed, update_time = now()
             WHERE session_id = :session AND step_no = :step
            """, states().addValue("session", sessionId).addValue("step", stepNo));
    }

    /**
     * Step 2 is confirmed; a proposed outline keeps the saved lessons' notes ({@code lessonNotes}) beside its chapters.
     * A step with no proposal (filled by hand) keeps none.
     */
    public void confirmOutline(long sessionId, int stepNo, String lessonNotesJson) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_steps
               SET state = :confirmed, update_time = now(),
                   proposal = CASE WHEN proposal IS NULL THEN NULL
                                   ELSE jsonb_set(proposal, '{lessonNotes}', :notes::jsonb) END
             WHERE session_id = :session AND step_no = :step
            """, states().addValue("notes", lessonNotesJson).addValue("session", sessionId).addValue("step", stepNo));
    }

    /** The Trợ lý ngoài's part of the session is over; the author fills the rest of the course by hand. */
    public void endAsManual(long sessionId) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_sessions
               SET status = :manualSession, update_time = now()
             WHERE session_id = :session AND status = :active
            """, states().addValue("session", sessionId));
    }

    /** The session moves on to the step. */
    public void advance(long sessionId, int nextStep) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_sessions
               SET current_step = :next, update_time = now()
             WHERE session_id = :session
            """, Map.of("next", nextStep, "session", sessionId));
    }

    /** The draft holds content the assistant proposed, so publishing asks the author to confirm the review. */
    public void markAiGenerated(long revisionId) {
        jdbc.update("""
            UPDATE learning_hub.course_revisions
               SET ai_generated = true
             WHERE revision_id = :revision
            """, Map.of("revision", revisionId));
    }

    /**
     * The step proposes another course code after the one confirmed was taken, with a note for the author. A step
     * with no proposal (filled by hand) gets one holding only the code, so the page still offers it.
     */
    public void proposeCode(long sessionId, int stepNo, String code, String note) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_steps
               SET proposal = jsonb_set(COALESCE(proposal, '{}'::jsonb), '{code}', to_jsonb(:code::text)),
                   notes = notes || jsonb_build_array(:note::text), update_time = now()
             WHERE session_id = :session AND step_no = :step
            """, Map.of("code", code, "note", note, "session", sessionId, "step", stepNo));
    }

    public void touchSession(long sessionId) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_sessions
               SET update_time = now()
             WHERE session_id = :session
            """, Map.of("session", sessionId));
    }

    /** The last step is confirmed: the assistant's part of the session is over. */
    public void finish(long sessionId) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_sessions
               SET status = :finished, update_time = now()
             WHERE session_id = :session AND status = :active
            """, states().addValue("session", sessionId));
    }

    // ---- steps -----------------------------------------------------------------------------------------------------

    /** The step starts to wait for its proposal. */
    public void insertStep(long sessionId, int stepNo) {
        jdbc.update("""
            INSERT INTO learning_hub.course_drafting_steps (session_id, step_no, state)
            VALUES (:session, :step, :proposing)
            """, states().addValue("session", sessionId).addValue("step", stepNo));
    }

    /**
     * "Đề xuất lại": the step waits for a proposal again, its last one gone. Only a step that holds a proposal; false
     * for one being proposed, filled by hand or confirmed. Its attempts keep counting, so a step is not proposed again
     * without end.
     */
    public boolean reopenStep(long sessionId, int stepNo) {
        return jdbc.update("""
            UPDATE learning_hub.course_drafting_steps
               SET state = :proposing, proposal = NULL, stopped = false, update_time = now()
             WHERE session_id = :session AND step_no = :step AND state = :proposed
            """, states().addValue("session", sessionId).addValue("step", stepNo)) == 1;
    }

    /**
     * "Dừng": the steps that wait stop waiting. One that still holds a proposal keeps it; one with nothing yet is the
     * author's to fill.
     */
    public void stopProposing(long sessionId) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_steps
               SET state = CASE WHEN proposal IS NULL THEN :manualStep ELSE :proposed END, stopped = true,
                   update_time = now()
             WHERE session_id = :session AND state = :proposing
            """, states().addValue("session", sessionId));
    }

    /** The steps reached, ascending. */
    public List<DraftingStepRow> steps(long sessionId) {
        return jdbc.query("""
            SELECT session_id, step_no, state, proposal::text AS proposal, notes::text AS notes, attempts, update_time
              FROM learning_hub.course_drafting_steps
             WHERE session_id = :session
             ORDER BY step_no
            """, Map.of("session", sessionId), STEP);
    }

    /**
     * {@code propose_step} of a Trợ lý ngoài: the waiting step holds its proposal, and the attempt counts, so
     * "Đề xuất lại" keeps its limit. False when the step no longer waits.
     */
    public boolean storeExternalProposal(long sessionId, int stepNo, String proposalJson, String notesJson) {
        return jdbc.update("""
            UPDATE learning_hub.course_drafting_steps
               SET state = :proposed, proposal = :proposal::jsonb, notes = :notes::jsonb, attempts = attempts + 1,
                   update_time = now()
             WHERE session_id = :session AND step_no = :step AND state = :proposing
            """, states().addValue("proposal", proposalJson).addValue("notes", notesJson)
            .addValue("session", sessionId).addValue("step", stepNo)) == 1;
    }

    /** What the author confirmed at a step of a Trợ lý ngoài's session, for {@code get_drafting_session}. */
    public void setConfirmed(long sessionId, int stepNo, String confirmedJson) {
        jdbc.update("""
            UPDATE learning_hub.course_drafting_steps SET confirmed = :confirmed::jsonb
             WHERE session_id = :session AND step_no = :step
            """, Map.of("confirmed", confirmedJson, "session", sessionId, "step", stepNo));
    }

    /** Step number to what the author confirmed there, for the steps that keep it. */
    public Map<Integer, String> confirmedValues(long sessionId) {
        Map<Integer, String> values = new LinkedHashMap<>();
        jdbc.query("""
            SELECT step_no, confirmed::text AS confirmed FROM learning_hub.course_drafting_steps
             WHERE session_id = :session AND confirmed IS NOT NULL ORDER BY step_no
            """, Map.of("session", sessionId),
            (RowCallbackHandler) rs -> values.put(rs.getInt(1), rs.getString(2)));
        return values;
    }

    // ---- what a proposal is checked against ------------------------------------------------------------------------

    /** Whether a course already has the code, ignoring case, as the course service checks it. */
    public boolean codeTaken(String code) {
        Boolean taken = jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM learning_hub.courses WHERE lower(code) = lower(:code))
            """, Map.of("code", code), Boolean.class);

        return Boolean.TRUE.equals(taken);
    }

    /**
     * Programmes a course of the unit may belong to: the unit owns the programme and its field (what the course service
     * accepts in a draft), archived ones left out. At most {@code limit}, by sort order.
     */
    public List<Candidate> programmes(long ownerOrgId, int limit) {
        return jdbc.query("""
            SELECT p.program_id, p.name, p.field_id
              FROM learning_hub.training_programs p
              JOIN learning_hub.training_fields f ON f.field_id = p.field_id
             WHERE p.owner_org_id = :org AND f.owner_org_id = :org
               AND p.status <> 'archived' AND f.status <> 'archived'
             ORDER BY p.sort_no, p.program_id
             LIMIT :limit
            """, Map.of("org", ownerOrgId, "limit", limit),
            (rs, row) -> new Candidate(rs.getLong(1), rs.getString(2), rs.getLong(3)));
    }

    /** Business modules of the unit's fields, archived ones left out. At most {@code limit}, by sort order. */
    public List<Candidate> modules(long ownerOrgId, int limit) {
        return jdbc.query("""
            SELECT m.module_id, m.name, m.field_id
              FROM learning_hub.business_modules m
              JOIN learning_hub.training_fields f ON f.field_id = m.field_id
             WHERE f.owner_org_id = :org
               AND m.status <> 'archived' AND f.status <> 'archived'
             ORDER BY m.sort_no, m.module_id
             LIMIT :limit
            """, Map.of("org", ownerOrgId, "limit", limit),
            (rs, row) -> new Candidate(rs.getLong(1), rs.getString(2), rs.getLong(3)));
    }

    /**
     * Competencies a new question may be tagged with: active and not deleted (what the question bank accepts). They are
     * shared master data, so every author picks from the same list. At most {@code limit}, by sort order.
     */
    public List<Choice> competencies(int limit) {
        return jdbc.query("""
            SELECT competency_id, name
              FROM learning_hub.competencies
             WHERE NOT is_deleted AND status = 'ACTIVE'
             ORDER BY sort_no, competency_id
             LIMIT :limit
            """, Map.of("limit", limit), (rs, row) -> new Choice(rs.getLong(1), rs.getString(2)));
    }

    /**
     * The active units of the subtree under {@code ownerOrgId} (the unit itself first) and their active teams, what a
     * course of that unit may be assigned to before the author's own scope is checked. At most {@code limit} of each.
     */
    public List<Unit> units(long ownerOrgId, int limit) {
        List<Unit> units = new ArrayList<>(jdbc.query("""
            WITH RECURSIVE subtree(org_id, depth) AS (
                SELECT org_id, 0 FROM learning_hub.orgs WHERE org_id = :org AND status = 'active'
                UNION
                SELECT o.org_id, s.depth + 1 FROM learning_hub.orgs o JOIN subtree s ON o.parent_id = s.org_id
                 WHERE o.status = 'active'
            )
            SELECT o.org_id, o.name FROM subtree s JOIN learning_hub.orgs o ON o.org_id = s.org_id
             ORDER BY s.depth, o.sort_no, o.name, o.org_id
             LIMIT :limit
            """, Map.of("org", ownerOrgId, "limit", limit),
            (rs, row) -> new Unit("org", rs.getLong(1), rs.getString(2), rs.getLong(1))));
        List<Long> orgIds = units.stream().map(Unit::id).toList();
        if (orgIds.isEmpty()) {
            return units;
        }

        units.addAll(jdbc.query("""
            SELECT team_id, name, org_id
              FROM learning_hub.teams
             WHERE status = 'active' AND org_id IN (:orgs)
             ORDER BY name, team_id
             LIMIT :limit
            """, Map.of("orgs", orgIds, "limit", limit),
            (rs, row) -> new Unit("team", rs.getLong(1), rs.getString(2), rs.getLong(3))));

        return units;
    }

    /** The draft revision as the pre-publish check reads it; empty when the revision is gone. */
    public Optional<DraftSnapshot> draftSnapshot(long revisionId) {
        Map<String, Long> revision = Map.of("revision", revisionId);
        boolean objective = Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM learning_hub.course_objectives
                            WHERE revision_id = :revision AND btrim(description) <> '')
            """, revision, Boolean.class));
        Map<Long, List<BlockSnapshot>> blocks = new HashMap<>();
        jdbc.query("""
            SELECT b.lesson_id, b.block_type, b.body,
                   CASE WHEN b.block_type = :flowType
                        THEN CASE WHEN jsonb_typeof(b.flow_model -> 'steps') = 'array'
                                  THEN jsonb_array_length(b.flow_model -> 'steps') ELSE 0 END
                        ELSE (SELECT count(*) FROM learning_hub.process_steps s WHERE s.block_id = b.block_id) END,
                   (SELECT count(*) FROM learning_hub.block_assets a WHERE a.block_id = b.block_id),
                   CASE WHEN b.roleplay_model IS NOT NULL THEN b.flow_model::text END, b.roleplay_model::text,
                   b.completion_mode
              FROM learning_hub.lesson_blocks b
              JOIN learning_hub.course_lessons l ON l.lesson_id = b.lesson_id
              JOIN learning_hub.course_chapters c ON c.chapter_id = l.chapter_id
             WHERE c.revision_id = :revision
             ORDER BY b.sort_no, b.block_id
            """, Map.of("revision", revisionId, "flowType", BlockType.FLOW), (RowCallbackHandler) rs -> blocks
            .computeIfAbsent(rs.getLong(1), id -> new ArrayList<>())
            .add(new BlockSnapshot(rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                !RoleplayPublishRules.problems(rs.getString(8), FlowModelJson.parse(rs.getString(6)),
                    RoleplayModelJson.parse(rs.getString(7))).isEmpty())));
        List<LessonSnapshot> lessons = jdbc.query("""
            SELECT l.lesson_id, l.lesson_type, l.quiz_id, l.scorm_package_id
              FROM learning_hub.course_lessons l
              JOIN learning_hub.course_chapters c ON c.chapter_id = l.chapter_id
             WHERE c.revision_id = :revision
             ORDER BY c.sort_no, l.sort_no, l.lesson_id
            """, revision, (rs, row) -> new LessonSnapshot(rs.getString(2), rs.getObject(3, Long.class),
            rs.getObject(4, Long.class), blocks.getOrDefault(rs.getLong(1), List.of())));
        // The final exam as the course detail reads it: the exam link overrides the completion rule's legacy column.
        // One row always, its value null when the course has no final exam yet.
        Long finalQuizId = jdbc.queryForObject("""
            SELECT COALESCE(
                (SELECT assessment_revision_id FROM learning_hub.course_assessments
                  WHERE revision_id = :revision AND placement = 'final' ORDER BY link_id DESC LIMIT 1),
                (SELECT final_quiz_id FROM learning_hub.course_completion_rules WHERE revision_id = :revision LIMIT 1))
            """, revision, Long.class);

        return jdbc.query("""
            SELECT title, program_id, level
              FROM learning_hub.course_revisions
             WHERE revision_id = :revision
            """, revision, (rs, row) -> new DraftSnapshot(rs.getString(1), rs.getObject(2, Long.class),
            rs.getString(3), objective, lessons, finalQuizId)).stream().findFirst();
    }
}
