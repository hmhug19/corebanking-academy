package vn.com.coreacademy.learning.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.dto.RoleplayModel;
import vn.com.coreacademy.learning.dto.RoleplayResults.DecisionResult;
import vn.com.coreacademy.learning.dto.RoleplayResults.WrongChoice;
import vn.com.coreacademy.learning.mapper.RoleplayModelJson;

/** Kịch bản của một khối trong phiên bản đang học và câu trả lời của học viên. */
@Repository
@RequiredArgsConstructor
public class RoleplayAnswerRepository {
    private final JdbcClient jdbc;

    /** Một câu trả lời, gắn với lần học và Kịch bản. */
    public record Answer(long enrollmentId, String key, String decisionId, String userId, long courseId,
                         String optionId, boolean right) {
    }

    /** Rỗng khi khối không thuộc bài, không thuộc phiên bản đó hoặc không có Kịch bản. */
    public Optional<RoleplayModel> roleplay(long revisionId, long lessonId, long blockId) {
        return jdbc.sql("""
            select b.roleplay_model::text
            from learning_hub.lesson_blocks b
            join learning_hub.course_lessons l on l.lesson_id = b.lesson_id
            join learning_hub.course_chapters c on c.chapter_id = l.chapter_id
            where b.block_id = :block and b.lesson_id = :lesson and c.revision_id = :revision
              and b.roleplay_model is not null
            """).param("block", blockId).param("lesson", lessonId).param("revision", revisionId)
            .query(String.class).optional().map(RoleplayModelJson::parse);
    }

    /** Lựa chọn đầu tiên giữ nguyên; trả lời lại chỉ ghi thêm lúc giải được nếu chưa có. */
    public void record(Answer answer) {
        jdbc.sql("""
            insert into learning_hub.roleplay_answers as a
                (enrollment_id, roleplay_key, decision_id, user_id, course_id, first_option_id, first_right, solved_at)
            values (:enrollment, :key, :decision, :user, :course, :option, :right, case when :right then now() end)
            on conflict (enrollment_id, roleplay_key, decision_id) do update set solved_at = excluded.solved_at
            where a.solved_at is null and excluded.solved_at is not null
            """).param("enrollment", answer.enrollmentId()).param("key", answer.key())
            .param("decision", answer.decisionId()).param("user", answer.userId()).param("course", answer.courseId())
            .param("option", answer.optionId()).param("right", answer.right()).update();
    }

    public int solved(long enrollmentId, String key, Collection<String> decisionIds) {
        return jdbc.sql("""
            select count(*) from learning_hub.roleplay_answers
            where enrollment_id = :enrollment and roleplay_key = :key and solved_at is not null
              and decision_id in (:decisions)
            """).param("enrollment", enrollmentId).param("key", key).param("decisions", decisionIds)
            .query(Integer.class).single();
    }

    /**
     * Mỗi người chỉ tính câu trả lời sớm nhất cho mỗi quyết định, dù học lại nhiều lần hay qua nhiều phiên bản. Quyết
     * định chưa ai trả lời không có dòng.
     */
    public List<DecisionResult> results(long courseId, String key) {
        return jdbc.sql("""
            with first_answers as (
                select distinct on (user_id, decision_id) user_id, decision_id, first_option_id, first_right
                from learning_hub.roleplay_answers
                where course_id = :course and roleplay_key = :key
                order by user_id, decision_id, first_answered_at, answer_id
            ), common_wrong as (
                select distinct on (decision_id) decision_id, first_option_id as option_id, count(*) as people
                from first_answers
                where not first_right
                group by decision_id, first_option_id
                order by decision_id, count(*) desc, first_option_id
            )
            select f.decision_id, count(*) as answered,
                   round(100.0 * count(*) filter (where f.first_right) / count(*)) as right_first_percent,
                   w.option_id, w.people
            from first_answers f
            left join common_wrong w on w.decision_id = f.decision_id
            group by f.decision_id, w.option_id, w.people
            order by f.decision_id
            """).param("course", courseId).param("key", key)
            .query((row, index) -> new DecisionResult(row.getString("decision_id"), row.getInt("answered"),
                row.getInt("right_first_percent"), row.getString("option_id") == null ? null
                    : new WrongChoice(row.getString("option_id"), row.getInt("people")))).list();
    }
}
