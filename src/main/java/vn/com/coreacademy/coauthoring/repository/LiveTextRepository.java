package vn.com.coreacademy.coauthoring.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.constants.LearningCodes.BlockType;
import vn.com.coreacademy.learning.constants.LearningCodes.RevisionState;

/** Văn bản gõ chung. Thứ tự khóa luôn là khối, văn bản, bài. */
@Repository
@RequiredArgsConstructor
public class LiveTextRepository {
    private static final String TEXT = """
        select block_id, lesson_id, revision_id, document_id, schema_version, state_number, last_number, html_number,
            html_problem, size_bytes, updated_by
        from learning_hub.draft_texts
        where
        """;

    private final JdbcTemplate jdbc;

    /** Khối chữ của bản nháp với nội dung đã lưu. */
    public record Block(Long blockId, Long lessonId, String body, String bodyFormat, long rowVersion) {
    }

    /** Một văn bản, chưa kèm trạng thái vì trạng thái có thể tới 2 MB. */
    public record Text(Long blockId, Long lessonId, Long revisionId, String documentId, int schemaVersion,
                       long stateNumber, long lastNumber, long htmlNumber, String htmlProblem, long sizeBytes,
                       String updatedBy) {
    }

    public record Change(long number, byte[] change) {
    }

    /** Văn bản còn thiếu trong HTML đã lưu. */
    public record Late(Long blockId, Long lessonId, String lessonTitle, long number, String problem) {
    }

    /** Giữ khối đến hết transaction: lần lưu theo version phải thấy, hoặc được thấy bởi, việc tạo và lưu văn bản. */
    public Optional<Block> lockBlock(Long revisionId, Long blockId) {
        return jdbc.query("""
            select b.block_id, b.lesson_id, b.body, b.body_format, b.row_version
            from learning_hub.lesson_blocks b
            join learning_hub.course_lessons l on l.lesson_id = b.lesson_id
            join learning_hub.course_chapters c on c.chapter_id = l.chapter_id
            where b.block_id = ? and c.revision_id = ? and b.block_type = ?
            for update of b
            """, (row, index) -> new Block(row.getLong("block_id"), row.getLong("lesson_id"), row.getString("body"),
            row.getString("body_format"), row.getLong("row_version")), blockId, revisionId, BlockType.TEXT)
            .stream().findFirst();
    }

    public void lockBlocks(Long lessonId) {
        jdbc.query("select block_id from learning_hub.lesson_blocks where lesson_id = ? order by block_id for update",
            row -> { }, lessonId);
    }

    /** Bản nháp không thể được xuất bản cho tới hết transaction này. */
    public boolean lockDraft(Long revisionId) {
        return !jdbc.queryForList("""
            select revision_id from learning_hub.course_revisions where revision_id = ? and state = ? for share
            """, Long.class, revisionId, RevisionState.DRAFT).isEmpty();
    }

    public Optional<Text> text(Long blockId) {
        return jdbc.query(TEXT + "block_id = ?", LiveTextRepository::text, blockId).stream().findFirst();
    }

    public Optional<Text> lockText(Long blockId) {
        return jdbc.query(TEXT + "block_id = ? for update", LiveTextRepository::text, blockId).stream().findFirst();
    }

    public List<Text> lockTexts(Long revisionId) {
        return jdbc.query(TEXT + "revision_id = ? order by block_id for update", LiveTextRepository::text, revisionId);
    }

    public List<Text> lockLessonTexts(Long lessonId) {
        return jdbc.query(TEXT + "lesson_id = ? order by block_id for update", LiveTextRepository::text, lessonId);
    }

    private static Text text(ResultSet row, int index) throws SQLException {
        return new Text(row.getLong("block_id"), row.getLong("lesson_id"), row.getLong("revision_id"),
            row.getString("document_id"), row.getInt("schema_version"), row.getLong("state_number"),
            row.getLong("last_number"),
            row.getLong("html_number"), row.getString("html_problem"), row.getLong("size_bytes"),
            row.getString("updated_by"));
    }

    public byte[] state(Long blockId) {
        return jdbc.queryForObject("select state from learning_hub.draft_texts where block_id = ?", byte[].class,
            blockId);
    }

    public List<Change> changesAfter(Long blockId, long number) {
        return jdbc.query("""
            select change_number, change from learning_hub.draft_text_changes
            where block_id = ? and change_number > ? order by change_number
            """, (row, index) -> new Change(row.getLong("change_number"), row.getBytes("change")), blockId, number);
    }

    /** Chỉ trang đầu tiên tạo được; các trang khác dùng bản đã có, nếu không chữ của bài xuất hiện hai lần. */
    public void create(Block block, Long revisionId, int schemaVersion, byte[] state, String userId) {
        jdbc.update("""
            insert into learning_hub.draft_texts(block_id, lesson_id, revision_id, schema_version, state, size_bytes,
                updated_by)
            values (?, ?, ?, ?, ?, ?, ?)
            on conflict (block_id) do nothing
            """, block.blockId(), block.lessonId(), revisionId, schemaVersion, state, state.length, userId);
    }

    /** Người gọi đang giữ khóa dòng văn bản nên số không bị trùng và không số nào được ghi muộn hơn số sau nó. */
    public long addChange(Text text, int schemaVersion, byte[] change, String userId) {
        long number = text.lastNumber() + 1;
        jdbc.update("""
            insert into learning_hub.draft_text_changes(block_id, change_number, change, user_id) values (?, ?, ?, ?)
            """, text.blockId(), number, change, userId);
        jdbc.update("""
            update learning_hub.draft_texts
            set last_number = ?, schema_version = ?, size_bytes = size_bytes + ?, updated_by = ?, update_time = now()
            where block_id = ?
            """, number, schemaVersion, change.length, userId, text.blockId());
        return number;
    }

    public void htmlSaved(Long blockId, long number) {
        jdbc.update("""
            update learning_hub.draft_texts set html_number = ?, html_problem = null where block_id = ?
            """, number, blockId);
    }

    public void htmlRefused(Long blockId, String problem) {
        jdbc.update("update learning_hub.draft_texts set html_problem = ? where block_id = ?", problem, blockId);
    }

    /** Thay các thay đổi tới number bằng một trạng thái đã gộp chúng. */
    public void compact(Long blockId, long number, byte[] state) {
        jdbc.update("delete from learning_hub.draft_text_changes where block_id = ? and change_number <= ?", blockId,
            number);
        jdbc.update("""
            update learning_hub.draft_texts t
            set state = ?, state_number = ?, size_bytes = ? + (
                select coalesce(sum(octet_length(c.change)), 0) from learning_hub.draft_text_changes c
                where c.block_id = t.block_id)
            where t.block_id = ?
            """, state, number, state.length, blockId);
    }

    public boolean hasTexts(Long revisionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (select 1 from learning_hub.draft_texts where revision_id = ?)
            """, Boolean.class, revisionId));
    }

    public List<Long> editedLessons(Long revisionId) {
        return jdbc.queryForList("""
            select distinct lesson_id from learning_hub.draft_texts where revision_id = ? and last_number > 0
            """, Long.class, revisionId);
    }

    /** Tuổi của văn bản chờ lưu HTML lâu nhất; văn bản quá dài không tính vì đang chờ người soạn rút gọn. */
    public Duration oldestUnsaved() {
        return Duration.ofSeconds(jdbc.queryForObject("""
            select coalesce(extract(epoch from current_timestamp - min(update_time)), 0)::bigint
            from learning_hub.draft_texts where html_number < last_number and html_problem is null
            """, Long.class));
    }

    public List<Late> late(Long revisionId) {
        return jdbc.query("""
            select t.block_id, t.lesson_id, l.title, t.last_number, t.html_problem
            from learning_hub.draft_texts t
            join learning_hub.course_lessons l on l.lesson_id = t.lesson_id
            where t.revision_id = ? and (t.html_number < t.last_number or t.html_problem is not null)
            order by l.chapter_id, l.sort_no, t.block_id
            """, (row, index) -> new Late(row.getLong("block_id"), row.getLong("lesson_id"), row.getString("title"),
            row.getLong("last_number"), row.getString("html_problem")), revisionId);
    }

    public void removeLessonTexts(Long lessonId) {
        remove("lesson_id = ?", lessonId);
    }

    public void removeTexts(Long revisionId) {
        remove("revision_id = ?", revisionId);
    }

    /** Bỏ và trả về các khối không còn là khối chữ của bản nháp này. */
    public List<Long> removeDeleted(Long revisionId) {
        return remove("""
            revision_id = ? and not exists (
                select 1 from learning_hub.lesson_blocks b
                where b.block_id = draft_texts.block_id and b.block_type = 'text')
            """, revisionId);
    }

    private List<Long> remove(String where, Long id) {
        return jdbc.queryForList("""
            with gone as (delete from learning_hub.draft_texts where %s returning block_id),
                changes as (delete from learning_hub.draft_text_changes where block_id in (select block_id from gone))
            select block_id from gone
            """.formatted(where), Long.class, id);
    }

    // ---- tạm ngừng khi xuất bản ------------------------------------------------------------------

    /** Rỗng khi người khác đang xuất bản bản nháp này. */
    public Optional<Instant> stop(Long revisionId, String userId, Duration length) {
        return jdbc.query("""
            insert into learning_hub.draft_publish_stops as held (revision_id, user_id, stops_until)
            values (?, ?, now() + ? * interval '1 millisecond')
            on conflict (revision_id) do update set user_id = excluded.user_id, stops_until = excluded.stops_until
            where held.user_id = excluded.user_id or held.stops_until <= now()
            returning stops_until
            """, (row, index) -> row.getTimestamp("stops_until").toInstant(), revisionId, userId, length.toMillis())
            .stream().findFirst();
    }

    /** Đọc sau khi đã khóa văn bản: lệnh ngừng khóa mọi văn bản nên thay đổi hoặc xong trước, hoặc thấy lệnh ngừng. */
    public boolean stopped(Long revisionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (select 1 from learning_hub.draft_publish_stops
                where revision_id = ? and stops_until > now())
            """, Boolean.class, revisionId));
    }

    public void resume(Long revisionId, String userId) {
        jdbc.update("delete from learning_hub.draft_publish_stops where revision_id = ? and user_id = ?", revisionId,
            userId);
    }

    public void removeStop(Long revisionId) {
        jdbc.update("delete from learning_hub.draft_publish_stops where revision_id = ?", revisionId);
    }
}
