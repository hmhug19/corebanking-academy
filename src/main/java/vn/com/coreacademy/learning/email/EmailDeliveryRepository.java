package vn.com.coreacademy.learning.email;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.com.coreacademy.learning.constants.LearningCodes.AssignmentStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CatalogStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.CourseStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.ProgressStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.RecipientStatus;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderKey;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderKind;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderStatus;
import vn.com.coreacademy.learning.email.EmailReminderCodes.ItemKind;
import vn.com.coreacademy.learning.email.EmailReminderCodes.Kind;
import vn.com.coreacademy.learning.email.EmailReminderCodes.Status;

/**
 * Thư nhắc học và các khóa trong thư. Bảng learning_reminders chỉ được đọc: status và sent_at của nó mang nghĩa trong
 * app. Dùng SQL thuần, không có entity, để backend vẫn khởi động khi tính năng tắt mà script nâng cấp chưa chạy.
 */
@Repository
@RequiredArgsConstructor
public class EmailDeliveryRepository {
    /** Khóa advisory riêng của email; không dùng LearningWriteLock để gửi thư không chặn việc giao và học. */
    private static final long LOCK = 7142051981L;

    /** Lần học, khóa và danh mục của nghĩa vụ học r. */
    private static final String OBLIGATION = """
        join learning_hub.course_assignments a on a.assignment_id = r.assignment_id
        join learning_hub.course_enrollments e on e.enrollment_id = r.enrollment_id
        join learning_hub.courses c on c.course_id = e.course_id
        join learning_hub.course_revisions v on v.revision_id = e.revision_id
        left join learning_hub.training_programs p on p.program_id = v.program_id
        left join learning_hub.training_fields f on f.field_id = p.field_id
        left join learning_hub.business_modules b on b.module_id = v.module_id
        """;

    /** Khóa mở được cho người học, cùng điều kiện với liên kết thông báo trong app (LearningRepository.reminderCourses). */
    private static final String COURSE_OPEN = """
        (r.effective_start_at <= :now and c.lifecycle_status = :courseActive
            and (p.program_id is null or p.status = :published)
            and (f.field_id is null or f.status = :published)
            and (b.module_id is null or b.status = :published))
        """;

    private static final RowMapper<Delivery> DELIVERY = (row, index) -> new Delivery(row.getLong("delivery_id"),
        row.getString("user_id"), row.getString("kind"), row.getInt("attempt_count"));

    private static final RowMapper<Candidate> CANDIDATE = (row, index) -> new Candidate(row.getString("kind"),
        row.getString("user_id"), row.getLong("recipient_id"), row.getLong("enrollment_id"),
        row.getObject("reminder_id", Long.class), instant(row, "due_at"), instant(row, "scheduled_at"));

    /** Nghĩa vụ học còn hiệu lực và chưa hoàn thành. */
    private static final String UNFINISHED = """
        (r.status = :recipientActive and a.status = :assignmentActive
            and e.status <> :completed and e.status <> :withdrawn)
        """;

    private final NamedParameterJdbcTemplate jdbc;

    /** Mốc bật và cờ tạm dừng; enabledAt null khi chưa bật. */
    record State(Instant enabledAt, boolean paused) {
    }

    /** Một nghĩa vụ học cần nhắc, chưa có thư. reminderId và remindedAt null với khóa quá hạn. */
    record Candidate(String kind, String userId, long recipientId, long enrollmentId, Long reminderId, Instant dueAt,
                     Instant remindedAt) {
        /** Mỗi nhắc hạn nguồn vào một thư; mỗi nghĩa vụ học báo quá hạn một lần. */
        private String dedupeKey() {
            return ItemKind.OVERDUE.equals(kind) ? "overdue:" + recipientId : "reminder:" + reminderId;
        }
    }

    record Delivery(long id, String userId, String kind, int attempts) {
    }

    record Addressee(String fullName, String email, boolean active, boolean optedOut) {
    }

    /** Một người nhận của lượt giao: địa chỉ hiện tại, đã có thư nào tới chưa, và có thư nào gửi lỗi không. */
    record Reach(String email, boolean emailed, boolean failed) {
    }

    /** Một khóa trong thư cùng tình trạng hiện tại của nghĩa vụ học. */
    record Item(long id, String kind, Instant plannedDueAt, Instant dueAt, boolean obligationActive, boolean completed,
                boolean courseOpen, String reminderStatus, long enrollmentId, long courseId, String title,
                boolean started, int requiredLessons, int completedLessons, Long lessonId, Integer lessonNo) {
    }

    State state() {
        return jdbc.query("select enabled_at, paused from learning_hub.email_reminder_state where state_id = 1",
            (row, index) -> new State(instant(row, "enabled_at"), row.getBoolean("paused")))
            .stream().findFirst().orElse(new State(null, false));
    }

    /** Ghi mốc bật nếu chưa có; khởi động lại hay instance thứ hai giữ mốc cũ. */
    void markEnabled(Instant now) {
        jdbc.update("""
            insert into learning_hub.email_reminder_state as s (state_id, enabled_at) values (1, :now)
            on conflict (state_id) do update set enabled_at = coalesce(s.enabled_at, excluded.enabled_at)
            """, params().addValue("now", Timestamp.from(now)));
    }

    void markDisabled() {
        jdbc.update("update learning_hub.email_reminder_state set enabled_at = null where enabled_at is not null",
            params());
    }

    /** Mỗi lúc chỉ một instance lập thư hoặc nhận việc; tự nhả khi transaction kết thúc. */
    void lock() {
        jdbc.getJdbcTemplate().queryForObject("select pg_advisory_xact_lock(?)", Object.class, LOCK);
    }

    /**
     * Nhắc do quản lý bấm chưa có thư, xếp theo người rồi giờ bấm. Lấy cả nhắc không còn hiệu lực để lý do không gửi
     * được ghi lại ở bước kiểm tra trước khi gửi.
     */
    List<Candidate> manualCandidates(Instant enabledAt, Instant now) {
        return jdbc.query("""
            select '%s' as kind, r.user_id, r.recipient_id, r.enrollment_id, m.reminder_id,
                   m.due_at_snapshot as due_at, m.scheduled_at
            from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id
            where m.idempotency_key like :manual and m.scheduled_at >= :enabledAt and m.scheduled_at <= :now
              and not exists (select 1 from learning_hub.email_delivery_items i
                              where i.dedupe_key = 'reminder:' || m.reminder_id)
            order by r.user_id, m.scheduled_at, m.reminder_id
            """.formatted(ItemKind.MANUAL), params().addValue("manual", ReminderKey.MANUAL_PREFIX + "%")
                .addValue("enabledAt", Timestamp.from(enabledAt)).addValue("now", Timestamp.from(now)),
            CANDIDATE);
    }

    /**
     * Khóa sắp đến hạn chưa có thư: nhắc hạn đến giờ trước remindBefore, khóa đã mở và chưa quá hạn. Nhắc hạn có trước
     * lúc bật tính năng bị bỏ qua để lần bật đầu không gửi dồn.
     */
    List<Candidate> dueSoon(Instant enabledAt, Instant remindBefore, Instant now) {
        return jdbc.query("""
            select '%s' as kind, r.user_id, r.recipient_id, r.enrollment_id, m.reminder_id,
                   coalesce(r.effective_due_at, a.due_at) as due_at, m.scheduled_at
            from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id
            %s
            where m.kind = :deadline and m.status = :reminderPending and m.idempotency_key not like :manual
              and m.scheduled_at >= :enabledAt and m.scheduled_at < :remindBefore
              and coalesce(r.effective_due_at, a.due_at) >= :now
              and %s and %s
              and not exists (select 1 from learning_hub.email_delivery_items i
                              where i.dedupe_key = 'reminder:' || m.reminder_id)
            order by r.user_id, due_at, r.recipient_id
            """.formatted(ItemKind.DUE_SOON, OBLIGATION, UNFINISHED, COURSE_OPEN), obligationParams(now)
                .addValue("deadline", ReminderKind.DEADLINE).addValue("reminderPending", ReminderStatus.PENDING)
                .addValue("manual", ReminderKey.MANUAL_PREFIX + "%").addValue("enabledAt", Timestamp.from(enabledAt))
                .addValue("remindBefore", Timestamp.from(remindBefore)), CANDIDATE);
    }

    /**
     * Khóa quá hạn từ dueFrom chưa từng được báo. Đợt giao thường phải đang bật nhắc học; đợt do lộ trình tạo luôn tắt
     * nhắc nhưng vẫn được báo quá hạn.
     */
    List<Candidate> overdue(Instant dueFrom, Instant now) {
        return jdbc.query("""
            select '%s' as kind, r.user_id, r.recipient_id, r.enrollment_id, cast(null as bigint) as reminder_id,
                   coalesce(r.effective_due_at, a.due_at) as due_at, cast(null as timestamptz) as scheduled_at
            from learning_hub.assignment_recipients r
            %s
            where coalesce(r.effective_due_at, a.due_at) >= :dueFrom and coalesce(r.effective_due_at, a.due_at) < :now
              and (a.reminder_enabled or a.path_id is not null)
              and %s and %s
              and not exists (select 1 from learning_hub.email_delivery_items i
                              where i.dedupe_key = 'overdue:' || r.recipient_id)
            order by r.user_id, due_at, r.recipient_id
            """.formatted(ItemKind.OVERDUE, OBLIGATION, UNFINISHED, COURSE_OPEN), obligationParams(now)
                .addValue("dueFrom", Timestamp.from(dueFrom)), CANDIDATE);
    }

    /** Lần học có email quản lý nhắc trong ngày: đã gửi, đang chờ gửi, hoặc vừa bấm và chưa kịp lập thư. */
    Set<Long> remindedByManager(Instant enabledAt, LocalDate today, Instant now) {
        return new HashSet<>(jdbc.queryForList("""
            select r.enrollment_id
            from learning_hub.email_deliveries d
            join learning_hub.email_delivery_items i on i.delivery_id = d.delivery_id
            join learning_hub.assignment_recipients r on r.recipient_id = i.recipient_id
            where d.kind = :manualKind and i.status in (:open)
              and (d.status in (:pending, :sending) or d.send_date = :today)
            union
            select r.enrollment_id
            from learning_hub.learning_reminders m
            join learning_hub.assignment_recipients r on r.recipient_id = m.recipient_id
            where m.idempotency_key like :manual and m.status = :reminderPending
              and m.scheduled_at >= :enabledAt and m.scheduled_at <= :now
              and not exists (select 1 from learning_hub.email_delivery_items i
                              where i.dedupe_key = 'reminder:' || m.reminder_id)
            """, params().addValue("manualKind", Kind.MANUAL).addValue("pending", Status.PENDING)
                .addValue("open", List.of(Status.PENDING, Status.SENT, Status.UNCERTAIN))
                .addValue("sending", Status.SENDING).addValue("today", today)
                .addValue("manual", ReminderKey.MANUAL_PREFIX + "%")
                .addValue("reminderPending", ReminderStatus.PENDING)
                .addValue("enabledAt", Timestamp.from(enabledAt)).addValue("now", Timestamp.from(now)), Long.class));
    }

    /** Những người đã có thư tự động của ngày này. */
    Set<String> plannedToday(LocalDate today) {
        return new HashSet<>(jdbc.queryForList("""
            select user_id from learning_hub.email_deliveries
            where kind = :auto and send_date = :today and dedupe_key is not null
            """, params().addValue("auto", Kind.AUTO).addValue("today", today), String.class));
    }

    /** dedupeKey null cho thư chỉ ghi lại lý do không gửi: không chiếm chỗ của thư tự động trong ngày. */
    long create(String userId, String kind, String dedupeKey, LocalDate day, Instant expiresAt, Instant now) {
        return jdbc.queryForObject("""
            insert into learning_hub.email_deliveries (user_id, kind, send_date, status, next_attempt_at, expires_at,
                dedupe_key, planned_at)
            values (:user, :kind, :day, :pending, :now, :expiresAt, :key, :now)
            returning delivery_id
            """, params().addValue("user", userId).addValue("kind", kind).addValue("day", day)
            .addValue("pending", Status.PENDING).addValue("now", Timestamp.from(now))
            .addValue("expiresAt", Timestamp.from(expiresAt)).addValue("key", dedupeKey), Long.class);
    }

    void addItem(long deliveryId, Candidate candidate, String status, String reason) {
        jdbc.update("""
            insert into learning_hub.email_delivery_items (delivery_id, recipient_id, item_kind, due_at, reminder_id,
                status, reason_code, dedupe_key)
            values (:delivery, :recipient, :kind, :due, :reminder, :status, :reason, :key)
            """, params().addValue("delivery", deliveryId).addValue("recipient", candidate.recipientId())
            .addValue("kind", candidate.kind()).addValue("due", Timestamp.from(candidate.dueAt()))
            .addValue("reminder", candidate.reminderId()).addValue("status", status).addValue("reason", reason)
            .addValue("key", candidate.dedupeKey()));
    }

    /** Thư chờ đã quá thời hạn gửi, hoặc lập trước lần bật tính năng này. */
    List<Delivery> stale(Instant enabledAt, Instant now) {
        return jdbc.query("""
            select delivery_id, user_id, kind, attempt_count from learning_hub.email_deliveries
            where status = :pending and (expires_at <= :now or planned_at < :enabledAt)
            """, params().addValue("pending", Status.PENDING).addValue("now", Timestamp.from(now))
            .addValue("enabledAt", Timestamp.from(enabledAt)), DELIVERY);
    }

    /** Thư đang gửi mà tiến trình gửi đã chết: lease hết hạn. */
    List<Delivery> abandoned(Instant now) {
        return jdbc.query("""
            select delivery_id, user_id, kind, attempt_count from learning_hub.email_deliveries
            where status = :sending and lease_until <= :now
            """, params().addValue("sending", Status.SENDING).addValue("now", Timestamp.from(now)), DELIVERY);
    }

    /** Số thư đã giao cho máy chủ mail từ since, kể cả thư đang gửi và thư không rõ kết quả. */
    int handedOverSince(Instant since) {
        return jdbc.queryForObject("""
            select count(*) from learning_hub.email_deliveries
            where last_attempt_at > :since and status in (:statuses)
            """, params().addValue("since", Timestamp.from(since))
            .addValue("statuses", List.of(Status.SENDING, Status.SENT, Status.UNCERTAIN)), Integer.class);
    }

    /** Nhận một thư đến lượt: chuyển sang sending. Gọi trong transaction riêng và commit trước khi mở SMTP. */
    Optional<Delivery> claim(Instant now, LocalDate today, Instant leaseUntil) {
        return jdbc.query("""
            update learning_hub.email_deliveries d
            set status = :sending, attempt_count = d.attempt_count + 1, last_attempt_at = :now, lease_until = :lease,
                send_date = :today, reason_code = null
            where d.delivery_id = (
                select p.delivery_id from learning_hub.email_deliveries p
                where p.status = :pending and p.next_attempt_at <= :now and p.expires_at > :now
                order by case when p.kind = :manual then 0 else 1 end, p.next_attempt_at, p.delivery_id
                limit 1 for update skip locked)
            returning d.delivery_id, d.user_id, d.kind, d.attempt_count
            """, params().addValue("sending", Status.SENDING).addValue("pending", Status.PENDING)
                .addValue("now", Timestamp.from(now)).addValue("lease", Timestamp.from(leaseUntil))
                .addValue("today", today).addValue("manual", Kind.MANUAL),
            DELIVERY).stream().findFirst();
    }

    /** Địa chỉ của nhiều người; chỉ đọc bảng users nên optedOut luôn false. */
    List<Addressee> addressees(Collection<String> userIds) {
        return userIds.isEmpty() ? List.of() : jdbc.query(
            "select full_name, email, status from learning_hub.users where user_id in (:users)",
            params().addValue("users", userIds), (row, index) -> new Addressee(row.getString("full_name"),
                row.getString("email"), "active".equals(row.getString("status")), false));
    }

    /** Người nhận còn hiệu lực của lượt giao. Thư chuyển về hộp thư test không tính là đã tới người học. */
    List<Reach> reach(long assignmentId) {
        return jdbc.query("""
            select u.email, coalesce(bool_or(i.status = :sent), false) as emailed,
                   coalesce(bool_or(i.status in (:failed)), false) as failed
            from learning_hub.assignment_recipients r
            join learning_hub.users u on u.user_id = r.user_id
            left join (learning_hub.email_delivery_items i
                       join learning_hub.email_deliveries d on d.delivery_id = i.delivery_id and not d.redirected)
                on i.recipient_id = r.recipient_id
            where r.assignment_id = :assignment and r.status = :active
            group by u.user_id, u.email
            """, params().addValue("assignment", assignmentId).addValue("active", RecipientStatus.ACTIVE)
                .addValue("sent", Status.SENT).addValue("failed", List.of(Status.FAILED, Status.UNCERTAIN)),
            (row, index) -> new Reach(row.getString("email"), row.getBoolean("emailed"), row.getBoolean("failed")));
    }

    Optional<Addressee> addressee(String userId) {
        return jdbc.query("""
            select u.full_name, u.email, u.status, coalesce(p.reminder_email_off, false) as opted_out
            from learning_hub.users u
            left join learning_hub.learner_preferences p on p.user_id = u.user_id
            where u.user_id = :user
            """, params().addValue("user", userId),
            (row, index) -> new Addressee(row.getString("full_name"), row.getString("email"),
                "active".equals(row.getString("status")), row.getBoolean("opted_out"))).stream().findFirst();
    }

    /**
     * Các khóa còn chờ trong thư với dữ liệu lúc này. Số bài đếm như thẻ khóa học (CourseRepositoryCustomImpl). Bài học
     * tiếp là bài đang dở, nếu đã xong thì là bài bắt buộc đầu tiên chưa xong.
     */
    List<Item> pendingItems(long deliveryId, Instant now) {
        return jdbc.query("""
            select i.item_id, i.item_kind, i.due_at as planned_due_at, coalesce(r.effective_due_at, a.due_at) as due_at,
                   r.status = :recipientActive and a.status = :assignmentActive and e.status <> :withdrawn
                       as obligation_active,
                   e.status = :completed as completed,
                   %s as course_open,
                   m.status as reminder_status, e.enrollment_id, c.course_id, coalesce(v.title, c.code) as title,
                   e.status <> :notStarted as started, stats.required_count, stats.completed_count,
                   next_lesson.lesson_id, next_lesson.lesson_no
            from learning_hub.email_delivery_items i
            join learning_hub.assignment_recipients r on r.recipient_id = i.recipient_id
            %s
            left join learning_hub.learning_reminders m on m.reminder_id = i.reminder_id
            left join lateral (
                select count(*) filter (where l.is_required) as required_count,
                       count(*) filter (where l.is_required and exists (
                           select 1 from learning_hub.lesson_progress lp
                           where lp.enrollment_id = e.enrollment_id and lp.lesson_id = l.lesson_id
                             and lp.status = :completed)) as completed_count
                from learning_hub.course_chapters ch
                join learning_hub.course_lessons l on l.chapter_id = ch.chapter_id
                where ch.revision_id = e.revision_id
            ) stats on true
            left join lateral (
                select o.lesson_id, o.lesson_no
                from (
                    select l.lesson_id, l.is_required,
                           row_number() over (order by ch.sort_no, ch.chapter_id, l.sort_no, l.lesson_id) as lesson_no
                    from learning_hub.course_chapters ch
                    join learning_hub.course_lessons l on l.chapter_id = ch.chapter_id
                    where ch.revision_id = e.revision_id
                ) o
                where e.status <> :notStarted
                  and (o.is_required or o.lesson_id = e.last_lesson_id)
                  and not exists (
                      select 1 from learning_hub.lesson_progress lp
                      where lp.enrollment_id = e.enrollment_id and lp.lesson_id = o.lesson_id
                        and lp.status = :completed)
                order by coalesce(o.lesson_id = e.last_lesson_id, false) desc, o.lesson_no
                limit 1
            ) next_lesson on true
            where i.delivery_id = :delivery and i.status = :pending
            order by i.item_id
            """.formatted(COURSE_OPEN, OBLIGATION), obligationParams(now).addValue("delivery", deliveryId)
                .addValue("pending", Status.PENDING).addValue("notStarted", ProgressStatus.NOT_STARTED),
            (row, index) -> new Item(row.getLong("item_id"), row.getString("item_kind"),
                instant(row, "planned_due_at"), instant(row, "due_at"), row.getBoolean("obligation_active"),
                row.getBoolean("completed"), row.getBoolean("course_open"), row.getString("reminder_status"),
                row.getLong("enrollment_id"), row.getLong("course_id"), row.getString("title"),
                row.getBoolean("started"), row.getInt("required_count"), row.getInt("completed_count"),
                row.getObject("lesson_id", Long.class), number(row, "lesson_no")));
    }

    /** Trả thư về hàng chờ. countAttempt false khi lỗi không phải của thư này nên không tính vào lượt thử. */
    void retry(long deliveryId, String reason, Instant nextAttemptAt, boolean countAttempt) {
        jdbc.update("""
            update learning_hub.email_deliveries
            set status = :pending, reason_code = :reason, next_attempt_at = :next, lease_until = null,
                attempt_count = attempt_count - :uncounted
            where delivery_id = :delivery
            """, params().addValue("pending", Status.PENDING).addValue("reason", reason)
            .addValue("next", Timestamp.from(nextAttemptAt)).addValue("uncounted", countAttempt ? 0 : 1)
            .addValue("delivery", deliveryId));
    }

    /** Dời mọi thư đang chờ khi máy chủ mail không dùng được, để không thử kết nối lại mỗi phút. */
    void postponePending(Instant until) {
        jdbc.update("""
            update learning_hub.email_deliveries set next_attempt_at = :until
            where status = :pending and next_attempt_at < :until
            """, params().addValue("until", Timestamp.from(until)).addValue("pending", Status.PENDING));
    }

    /** Ghi trước khi gửi: lần thử sau có thể chạy với cấu hình khác. */
    void markRedirected(long deliveryId, boolean redirected) {
        jdbc.update("""
            update learning_hub.email_deliveries set redirected = :redirected
            where delivery_id = :delivery and redirected <> :redirected
            """, params().addValue("delivery", deliveryId).addValue("redirected", redirected));
    }

    void skipItem(long itemId, String reason) {
        jdbc.update("""
            update learning_hub.email_delivery_items set status = :skipped, reason_code = :reason
            where item_id = :item and status = :pending
            """, params().addValue("item", itemId).addValue("reason", reason).addValue("skipped", Status.SKIPPED)
            .addValue("pending", Status.PENDING));
    }

    /** Bỏ một khóa khỏi thư và nhả khóa chống trùng, để hôm khác còn được lập lại. */
    void releaseItem(long itemId, String reason) {
        skipItem(itemId, reason);
        jdbc.update("update learning_hub.email_delivery_items set dedupe_key = null where item_id = :item",
            params().addValue("item", itemId));
    }

    /** Nhả mọi khóa còn chờ của một thư hết hạn, để thư sau lập lại với dữ liệu mới. */
    void releasePendingItems(long deliveryId) {
        jdbc.update("""
            update learning_hub.email_delivery_items set dedupe_key = null
            where delivery_id = :delivery and status = :pending
            """, params().addValue("delivery", deliveryId).addValue("pending", Status.PENDING));
    }

    /** Kết thúc một thư và những khóa còn chờ trong đó với cùng trạng thái. */
    void finish(long deliveryId, String status, String reason, Instant now) {
        MapSqlParameterSource values = params().addValue("delivery", deliveryId).addValue("status", status)
            .addValue("reason", reason).addValue("sentAt", Status.SENT.equals(status) ? Timestamp.from(now) : null)
            .addValue("pending", Status.PENDING);
        jdbc.update("""
            update learning_hub.email_deliveries
            set status = :status, reason_code = :reason, lease_until = null, sent_at = cast(:sentAt as timestamptz)
            where delivery_id = :delivery
            """, values);
        jdbc.update("""
            update learning_hub.email_delivery_items set status = :status, reason_code = :reason
            where delivery_id = :delivery and status = :pending
            """, values);
    }

    private static MapSqlParameterSource obligationParams(Instant now) {
        return params().addValue("now", Timestamp.from(now)).addValue("recipientActive", RecipientStatus.ACTIVE)
            .addValue("assignmentActive", AssignmentStatus.ACTIVE).addValue("completed", ProgressStatus.COMPLETED)
            .addValue("withdrawn", ProgressStatus.WITHDRAWN).addValue("courseActive", CourseStatus.ACTIVE)
            .addValue("published", CatalogStatus.PUBLISHED);
    }

    private static MapSqlParameterSource params() {
        return new MapSqlParameterSource();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Integer number(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }
}
