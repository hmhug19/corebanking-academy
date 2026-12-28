package vn.com.coreacademy.learning.email;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.com.coreacademy.learning.constants.LearningCodes.ReminderStatus;
import vn.com.coreacademy.learning.email.EmailDeliveryRepository.Addressee;
import vn.com.coreacademy.learning.email.EmailDeliveryRepository.Candidate;
import vn.com.coreacademy.learning.email.EmailDeliveryRepository.Delivery;
import vn.com.coreacademy.learning.email.EmailDeliveryRepository.Item;
import vn.com.coreacademy.learning.email.EmailDeliveryRepository.State;
import vn.com.coreacademy.learning.email.EmailReminderCodes.ItemKind;
import vn.com.coreacademy.learning.email.EmailReminderCodes.Kind;
import vn.com.coreacademy.learning.email.EmailReminderCodes.Reason;
import vn.com.coreacademy.learning.email.EmailReminderCodes.Status;
import vn.com.coreacademy.learning.email.ReminderEmail.CourseLine;
import vn.com.coreacademy.learning.email.ReminderMailer.Connection;
import vn.com.coreacademy.learning.email.ReminderMailer.Outcome;
import vn.com.coreacademy.learning.email.ReminderMailer.Result;
import vn.com.coreacademy.learning.repository.LearningStreakRepository;
import vn.com.coreacademy.learning.service.LearningActivityService;

/**
 * Một lượt của email nhắc học: lập thư từ dữ liệu nhắc và giao học hiện có, kiểm tra lại rồi gửi. Tách hẳn khỏi luồng
 * giao học và thông báo trong app: chỉ đọc dữ liệu của chúng, nên email hỏng không ảnh hưởng gì tới chúng.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailReminderService {
    /** Chờ sau lần bấm đầu để các lần nhắc liền nhau cho cùng một người vào chung một thư. */
    private static final Duration MERGE_WAIT = Duration.ofMinutes(5);
    /** Dài hơn mọi thời gian chờ của ReminderMailer cộng lại, để không coi nhầm một lần gửi chậm là tiến trình đã chết. */
    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final Duration LIMIT_WINDOW = Duration.ofHours(24);
    /** Chờ trước lần thử thứ hai, thứ ba và thứ tư. */
    private static final List<Duration> RETRY_WAITS = List.of(Duration.ofMinutes(5), Duration.ofMinutes(15),
        Duration.ofMinutes(45));
    private static final Duration UNAVAILABLE_WAIT = Duration.ofMinutes(5);

    /** Quá hạn lâu hơn thế này thì không báo nữa. */
    private static final int OVERDUE_WORKING_DAYS = 5;
    /** Khóa quá hạn bị bỏ vì các lý do này vẫn cần được báo vào ngày khác. */
    private static final Set<String> REPORT_LATER = Set.of(Reason.DUE_CHANGED, Reason.ALREADY_REMINDED);

    private final EmailReminderSettings settings;
    private final EmailDeliveryRepository deliveries;
    private final LearningStreakRepository calendar;
    private final ReminderMailer mailer;
    private final TransactionTemplate transaction;
    private final EmailReminderMetrics metrics;
    private final AtomicReference<LocalDate> warnedOn = new AtomicReference<>();

    /** Thư đã qua mọi kiểm tra, sẵn sàng truyền đi. */
    private record Outgoing(String to, ReminderEmail email) {
    }

    /** Chạy một lượt tại thời điểm now. Gọi ngoài transaction: SMTP không bao giờ được giữ transaction mở. */
    public void run(Instant now) {
        if (!settings.active()) {
            return;
        }
        State state = deliveries.state();
        if (state.enabledAt() == null || state.paused()) {
            return;
        }
        EmailReminderSchedule schedule = new EmailReminderSchedule(calendar.calendar());
        if (!schedule.manualOpen(now)) {
            return;
        }

        warnAboutMissingHolidays(schedule, now);
        transaction.executeWithoutResult(status -> plan(state, schedule, now));
        // Một lượt nhiều thư có thể kéo dài; khung giờ, trần và lease tính theo giờ thật đã trôi qua từ now.
        long startedAt = System.nanoTime();
        try (Connection connection = mailer.open()) {
            boolean goOn = true;
            while (goOn) {
                Instant current = now.plusNanos(System.nanoTime() - startedAt);
                Optional<Delivery> next = transaction.execute(status -> claim(schedule, current));
                goOn = next.isPresent() && deliver(connection, next.get(), current);
            }
        }
    }

    /** Nhận thư kế tiếp; rỗng khi đã tạm dừng, hết giờ, chạm trần hoặc hết thư. Khóa giữ trần đúng giữa các instance. */
    private Optional<Delivery> claim(EmailReminderSchedule schedule, Instant now) {
        deliveries.lock();
        if (deliveries.state().paused() || !schedule.manualOpen(now)
            || deliveries.handedOverSince(now.minus(LIMIT_WINDOW)) >= settings.dailyLimit()) {
            return Optional.empty();
        }
        return deliveries.claim(now, LearningActivityService.localDate(now), now.plus(LEASE));
    }

    private void plan(State state, EmailReminderSchedule schedule, Instant now) {
        deliveries.lock();
        for (Delivery abandoned : deliveries.abandoned(now)) {
            finish(abandoned, Status.UNCERTAIN, Reason.WORKER_LOST, now);
        }
        // Trước khi lập: thư tự động hôm trước chưa gửi được phải nhả khóa thì hôm nay mới lập lại được.
        expire(state, now);
        planManual(state, schedule, now);
        if (schedule.autoOpen(now)) {
            planAutomatic(state, schedule, now);
        }
        expire(state, now);
    }

    private void expire(State state, Instant now) {
        for (Delivery stale : deliveries.stale(state.enabledAt(), now)) {
            if (Kind.AUTO.equals(stale.kind())) {
                deliveries.releasePendingItems(stale.id());
            }
            finish(stale, Status.EXPIRED, null, now);
        }
    }

    /** Gộp các nhắc của quản lý theo người; nhắc đã quá cũ nằm ở thư riêng để không kéo nhắc mới hết hạn theo. */
    private void planManual(State state, EmailReminderSchedule schedule, Instant now) {
        Map<String, List<Candidate>> groups = deliveries.manualCandidates(state.enabledAt(), now).stream()
            .collect(Collectors.groupingBy(candidate -> candidate.userId()
                + (schedule.manualExpiry(candidate.remindedAt()).isAfter(now) ? "" : " expired"), LinkedHashMap::new,
                Collectors.toList()));
        for (List<Candidate> group : groups.values()) {
            Candidate first = group.get(0);
            if (first.remindedAt().plus(MERGE_WAIT).isAfter(now)) {
                continue;
            }
            long delivery = deliveries.create(first.userId(), Kind.MANUAL, "manual:" + first.reminderId(),
                LearningActivityService.localDate(now), schedule.manualExpiry(first.remindedAt()), now);
            group.forEach(candidate -> deliveries.addItem(delivery, candidate, Status.PENDING, null));
        }
    }

    /**
     * Mỗi người tối đa một thư tự động mỗi ngày, gồm khóa quá hạn và sắp đến hạn. Khóa quản lý đã nhắc trong ngày: phần
     * sắp đến hạn coi như xong, phần quá hạn để ngày làm việc kế tiếp.
     */
    private void planAutomatic(State state, EmailReminderSchedule schedule, Instant now) {
        LocalDate today = LearningActivityService.localDate(now);
        Instant oldest = schedule.workingDaysBefore(today, OVERDUE_WORKING_DAYS);
        Set<Long> reminded = deliveries.remindedByManager(state.enabledAt(), today, now);
        List<Candidate> candidates = new ArrayList<>(deliveries.overdue(
            oldest.isAfter(state.enabledAt()) ? oldest : state.enabledAt(), now).stream()
            .filter(candidate -> !reminded.contains(candidate.enrollmentId())).toList());
        candidates.addAll(deliveries.dueSoon(state.enabledAt(), schedule.remindBefore(today), now));

        Set<String> planned = deliveries.plannedToday(today);
        Map<String, List<Candidate>> byUser = candidates.stream()
            .filter(candidate -> !planned.contains(candidate.userId()))
            .collect(Collectors.groupingBy(Candidate::userId, LinkedHashMap::new, Collectors.toList()));
        byUser.forEach((userId, courses) -> {
            boolean nothingToSend = courses.stream().allMatch(course -> reminded.contains(course.enrollmentId()));
            long id = deliveries.create(userId, Kind.AUTO, nothingToSend ? null : "auto:" + userId + ":" + today, today,
                schedule.autoEnd(today), now);
            for (Candidate course : courses) {
                boolean repeated = reminded.contains(course.enrollmentId());
                deliveries.addItem(id, course, repeated ? Status.SKIPPED : Status.PENDING,
                    repeated ? Reason.ALREADY_REMINDED : null);
            }
            if (nothingToSend) {
                finish(new Delivery(id, userId, Kind.AUTO, 0), Status.SKIPPED, Reason.ALREADY_REMINDED, now);
            }
        });
    }

    /** Thiếu lịch nghỉ thì email vẫn chạy nhưng sẽ gửi cả ngày lễ; nhắc người vận hành mỗi ngày một lần. */
    private void warnAboutMissingHolidays(EmailReminderSchedule schedule, Instant now) {
        LocalDate today = LearningActivityService.localDate(now);
        if (schedule.isMissingYear(today.getYear()) && !today.equals(warnedOn.getAndSet(today))) {
            log.warn("Working calendar has no day of {}: reminder emails treat every holiday as a working day",
                today.getYear());
        }
    }

    /** Trả false khi máy chủ mail không dùng được và cả lượt phải dừng. */
    private boolean deliver(Connection connection, Delivery delivery, Instant now) {
        Optional<Outgoing> outgoing = transaction.execute(status -> prepare(delivery, now));
        if (outgoing.isEmpty()) {
            return true;
        }
        Result result = connection.send(outgoing.get().to(), outgoing.get().email(), now);
        transaction.executeWithoutResult(status -> record(delivery, result, now));
        return result.outcome() != Outcome.UNAVAILABLE;
    }

    private void record(Delivery delivery, Result result, Instant now) {
        switch (result.outcome()) {
            case SENT -> finish(delivery, Status.SENT, null, now);
            case REJECTED -> finish(delivery, Status.FAILED, Reason.SMTP_REJECTED, now);
            case UNCERTAIN -> finish(delivery, Status.UNCERTAIN, Reason.SMTP_NO_ANSWER, now);
            case RETRY -> {
                if (delivery.attempts() > RETRY_WAITS.size()) {
                    finish(delivery, Status.FAILED, Reason.SMTP_TEMPORARY, now);
                } else {
                    deliveries.retry(delivery.id(), Reason.SMTP_TEMPORARY,
                        now.plus(RETRY_WAITS.get(delivery.attempts() - 1)), true);
                }
            }
            case UNAVAILABLE -> {
                Instant later = now.plus(UNAVAILABLE_WAIT);
                deliveries.retry(delivery.id(), Reason.SMTP_UNAVAILABLE, later, false);
                deliveries.postponePending(later);
            }
        }
        if (result.outcome() != Outcome.SENT) {
            log.warn("Reminder email not accepted deliveryId={} outcome={} smtpCode={} attempt={}", delivery.id(),
                result.outcome(), result.smtpCode(), delivery.attempts());
        }
    }

    /** Kiểm tra lại người nhận và từng khóa bằng dữ liệu lúc này; rỗng khi thư không còn được gửi. */
    private Optional<Outgoing> prepare(Delivery delivery, Instant now) {
        Addressee addressee = deliveries.addressee(delivery.userId()).orElse(null);
        String blocked = blockedReason(addressee, delivery.kind());
        if (blocked != null) {
            finish(delivery, Status.SKIPPED, blocked, now);
            return Optional.empty();
        }

        Set<Long> reminded = Kind.AUTO.equals(delivery.kind()) ? deliveries.remindedByManager(
            deliveries.state().enabledAt(), LearningActivityService.localDate(now), now) : Set.of();
        List<Item> kept = new ArrayList<>();
        String dropped = null;
        for (Item item : deliveries.pendingItems(delivery.id(), now)) {
            String reason = droppedReason(item, reminded);
            if (reason == null) {
                kept.add(item);
            } else {
                if (ItemKind.OVERDUE.equals(item.kind()) && REPORT_LATER.contains(reason)) {
                    deliveries.releaseItem(item.id(), reason);
                } else {
                    deliveries.skipItem(item.id(), reason);
                }
                dropped = dropped == null ? reason : dropped;
            }
        }
        if (kept.isEmpty()) {
            finish(delivery, Status.SKIPPED, dropped, now);
            return Optional.empty();
        }
        ReminderEmail email = ReminderEmail.compose(delivery.kind(), addressee.fullName(), courseLines(kept, now),
            settings.webBaseUrl());
        boolean redirected = settings.redirectTo() != null;
        deliveries.markRedirected(delivery.id(), redirected);
        return Optional.of(redirected ? new Outgoing(settings.redirectTo(), email.asTrial())
            : new Outgoing(addressee.email().strip(), email));
    }

    private String blockedReason(Addressee addressee, String kind) {
        if (addressee == null || !addressee.active()) {
            return Reason.ACCOUNT_INACTIVE;
        }
        if (addressee.optedOut() && Kind.AUTO.equals(kind)) {
            return Reason.OPTED_OUT;
        }
        if (!settings.isValidAddress(addressee.email())) {
            return Reason.NO_EMAIL;
        }
        return settings.isAllowed(addressee.email()) ? null : Reason.ADDRESS_NOT_ALLOWED;
    }

    private static String droppedReason(Item item, Set<Long> remindedByManager) {
        if (!item.obligationActive()) {
            return Reason.REVOKED;
        }
        if (item.completed()) {
            return Reason.COMPLETED;
        }
        if (!item.courseOpen()) {
            return Reason.COURSE_UNAVAILABLE;
        }
        if (!item.plannedDueAt().equals(item.dueAt())) {
            return Reason.DUE_CHANGED;
        }
        if (remindedByManager.contains(item.enrollmentId())) {
            return Reason.ALREADY_REMINDED;
        }
        return item.reminderStatus() == null || ReminderStatus.PENDING.equals(item.reminderStatus()) ? null
            : Reason.READ_IN_APP;
    }

    /** Hai đợt giao cùng một lần học chỉ hiện một dòng, theo hạn gần nhất; hạn đã qua vì vậy luôn đứng trước. */
    private static List<CourseLine> courseLines(List<Item> items, Instant now) {
        Map<Long, Item> byEnrollment = new LinkedHashMap<>();
        items.stream().sorted(Comparator.comparing(Item::dueAt).thenComparing(Item::id))
            .forEach(item -> byEnrollment.putIfAbsent(item.enrollmentId(), item));
        return byEnrollment.values().stream().map(item -> new CourseLine(item.courseId(), item.title(), item.dueAt(),
            item.dueAt().isBefore(now), item.started(), item.requiredLessons(), item.completedLessons(),
            item.lessonId(), item.lessonNo())).toList();
    }

    private void finish(Delivery delivery, String status, String reason, Instant now) {
        deliveries.finish(delivery.id(), status, reason, now);
        metrics.finished(delivery.kind(), status, reason);
        // Không ghi địa chỉ, tên hay thông điệp của máy chủ mail: thông điệp thường nhắc lại địa chỉ.
        log.info("Reminder email deliveryId={} kind={} status={} reason={}", delivery.id(), delivery.kind(), status,
            reason);
    }
}
