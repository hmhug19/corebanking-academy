package vn.com.coreacademy.coauthoring.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.coauthoring.dto.CursorSignal;
import vn.com.coreacademy.coauthoring.dto.EditingAccess;
import vn.com.coreacademy.learning.dto.DraftSignal;

/** Vé và người đang mở bản nháp. Mọi mốc thời gian lấy từ đồng hồ của DB vì các instance có thể lệch giờ. */
@Repository
@RequiredArgsConstructor
public class EditingRepository {
    private static final String MARKS = """
        select block_id, lesson_id, revision_id, user_id, expires_at
        from learning_hub.draft_block_marks
        where expires_at > now() and
        """;

    private final JdbcTemplate jdbc;

    /** Một trang đang mở bản nháp. */
    public record Presence(String connectionId, Long revisionId, String userId, Long lessonId) {
    }

    public int waitingTickets(String userId) {
        jdbc.update("delete from learning_hub.draft_editing_tickets where expires_at <= now()");
        Integer count = jdbc.queryForObject(
            "select count(*) from learning_hub.draft_editing_tickets where user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    public Instant addTicket(String hash, EditingAccess access, Duration ttl) {
        Timestamp expiresAt = jdbc.queryForObject("""
            insert into learning_hub.draft_editing_tickets(ticket_hash, course_id, revision_id, user_id,
                authorization_version, session_id, token_expires_at, expires_at)
            values (?, ?, ?, ?, ?, ?, ?, now() + ? * interval '1 millisecond')
            returning expires_at
            """, Timestamp.class, hash, access.courseId(), access.revisionId(), access.userId(),
            access.authorizationVersion(), access.sessionId(), Timestamp.from(access.tokenExpiresAt()),
            ttl.toMillis());
        return expiresAt.toInstant();
    }

    /** Lấy và xóa vé trong một lệnh, nên hai instance nhận cùng một vé thì chỉ một bên dùng được. */
    public Optional<EditingAccess> takeTicket(String hash) {
        return jdbc.query("""
            delete from learning_hub.draft_editing_tickets
            where ticket_hash = ? and expires_at > now()
            returning course_id, revision_id, user_id, authorization_version, session_id, token_expires_at
            """, (row, index) -> new EditingAccess(row.getLong("course_id"), row.getLong("revision_id"),
            row.getString("user_id"), row.getLong("authorization_version"), row.getString("session_id"),
            row.getTimestamp("token_expires_at").toInstant()), hash).stream().findFirst();
    }

    /** Ghi trang còn mở. Dòng đã bị dọn nhầm khi DB chậm được dựng lại. */
    public void seen(Collection<Presence> pages) {
        jdbc.batchUpdate("""
            insert into learning_hub.draft_editing_presence(connection_id, revision_id, user_id, lesson_id)
            values (?, ?, ?, ?)
            on conflict (connection_id) do update set lesson_id = excluded.lesson_id, seen_at = now()
            """, pages.stream().map(page -> new Object[] {page.connectionId(), page.revisionId(), page.userId(),
                page.lessonId()}).toList());
    }

    public void left(String connectionId) {
        jdbc.update("delete from learning_hub.draft_editing_presence where connection_id = ?", connectionId);
    }

    /** Dọn trang của instance đã chết; trả các bản nháp có danh sách người vừa đổi. */
    public List<Long> removeSilent(Duration timeout) {
        return jdbc.queryForList("""
            delete from learning_hub.draft_editing_presence
            where seen_at < now() - ? * interval '1 millisecond'
            returning revision_id
            """, Long.class, timeout.toMillis()).stream().distinct().toList();
    }

    public List<Presence> present(Long revisionId) {
        return jdbc.query("""
            select connection_id, revision_id, user_id, lesson_id
            from learning_hub.draft_editing_presence
            where revision_id = ?
            order by connected_at, connection_id
            """, (row, index) -> new Presence(row.getString("connection_id"), row.getLong("revision_id"),
            row.getString("user_id"), row.getObject("lesson_id", Long.class)), revisionId);
    }

    /** Dấu "Đang sửa" còn hiệu lực; expiresAt bỏ trống khi nhận dấu mới. */
    public record Mark(Long blockId, Long lessonId, Long revisionId, String userId, Instant expiresAt) {
    }

    /**
     * Nhận hoặc gia hạn dấu trong một lệnh: hai người cùng mở một luồng thì chỉ một người có. Không đổi gì khi người
     * khác đang giữ, trừ khi tiếp quản.
     */
    public void takeMark(Mark mark, Duration ttl, boolean takeOver) {
        jdbc.update("""
            insert into learning_hub.draft_block_marks as held
                (block_id, lesson_id, revision_id, user_id, expires_at)
            values (?, ?, ?, ?, now() + ? * interval '1 millisecond')
            on conflict (block_id) do update
            set lesson_id = excluded.lesson_id, revision_id = excluded.revision_id, user_id = excluded.user_id,
                expires_at = excluded.expires_at,
                taken_at = case when held.user_id = excluded.user_id then held.taken_at else now() end
            where held.user_id = excluded.user_id or held.expires_at <= now() or ?
            """, mark.blockId(), mark.lessonId(), mark.revisionId(), mark.userId(), ttl.toMillis(), takeOver);
    }

    public Optional<Mark> mark(Long blockId) {
        return jdbc.query(MARKS + "block_id = ?", EditingRepository::mark, blockId).stream().findFirst();
    }

    public List<Mark> marks(Long revisionId) {
        return jdbc.query(MARKS + "revision_id = ? order by taken_at, block_id", EditingRepository::mark, revisionId);
    }

    private static Mark mark(ResultSet row, int index) throws SQLException {
        return new Mark(row.getLong("block_id"), row.getLong("lesson_id"), row.getLong("revision_id"),
            row.getString("user_id"), row.getTimestamp("expires_at").toInstant());
    }

    public boolean removeMark(Long revisionId, Long blockId, String userId) {
        return jdbc.update("""
            delete from learning_hub.draft_block_marks where block_id = ? and revision_id = ? and user_id = ?
            """, blockId, revisionId, userId) > 0;
    }

    /** Dọn dấu không còn được gia hạn; trả các bản nháp có dấu vừa hết. */
    public List<Long> removeExpiredMarks() {
        return jdbc.queryForList("""
            delete from learning_hub.draft_block_marks where expires_at <= now() returning revision_id
            """, Long.class).stream().distinct().toList();
    }

    public void signal(DraftSignal signal) {
        jdbc.query("select pg_notify(?, ?)", row -> { }, DraftSignal.CHANNEL, signal.encode());
    }

    public void signal(CursorSignal signal) {
        jdbc.query("select pg_notify(?, ?)", row -> { }, DraftSignal.CHANNEL, signal.encode());
    }

    public Optional<String> publisher(Long revisionId) {
        return jdbc.queryForList("""
            select published_by from learning_hub.course_revisions
            where revision_id = ? and published_by is not null
            """, String.class, revisionId).stream().findFirst();
    }
}
