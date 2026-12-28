package vn.com.coreacademy.learning.email;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;

import vn.com.coreacademy.learning.service.LearningActivityService;
import vn.com.coreacademy.learning.service.WorkingDayStreak;

/** Khung giờ gửi theo ngày làm việc Asia/Ho_Chi_Minh; calendar là lịch nghỉ và làm bù chung. */
record EmailReminderSchedule(Map<LocalDate, String> calendar) {
    private static final LocalTime AUTO_START = LocalTime.of(8, 30);
    private static final LocalTime AUTO_END = LocalTime.of(11, 30);
    private static final LocalTime MANUAL_START = LocalTime.of(8, 0);
    private static final LocalTime MANUAL_END = LocalTime.of(17, 0);

    boolean autoOpen(Instant now) {
        return open(now, AUTO_START, AUTO_END);
    }

    Instant autoEnd(LocalDate day) {
        return at(day, AUTO_END);
    }

    /**
     * Nhắc hạn đến giờ trước mốc này thì gửi trong ngày day: chờ tới khung giờ kế tiếp là trễ hơn ngày nhắc, và qua kỳ
     * nghỉ có thể trễ hơn cả hạn.
     */
    Instant remindBefore(LocalDate day) {
        return at(nextWorkingDay(day), AUTO_START);
    }

    /** Đầu ngày làm việc thứ count trước day. */
    Instant workingDaysBefore(LocalDate day, int count) {
        LocalDate result = day;
        for (int left = count; left > 0; ) {
            result = result.minusDays(1);
            if (isWorkingDay(result)) {
                left--;
            }
        }
        return at(result, LocalTime.MIN);
    }

    /** Lịch chưa có ngày ngoại lệ nào của năm: ngày lễ sẽ bị coi là ngày làm việc. */
    boolean isMissingYear(int year) {
        return calendar.keySet().stream().noneMatch(day -> day.getYear() == year);
    }

    boolean manualOpen(Instant now) {
        return open(now, MANUAL_START, MANUAL_END);
    }

    /** Nhắc của quản lý còn đúng nghĩa đến hết giờ gửi của ngày làm việc kế tiếp. */
    Instant manualExpiry(Instant clickedAt) {
        return at(nextWorkingDay(LearningActivityService.localDate(clickedAt)), MANUAL_END);
    }

    LocalDate nextWorkingDay(LocalDate day) {
        LocalDate next = day.plusDays(1);
        while (!isWorkingDay(next)) {
            next = next.plusDays(1);
        }
        return next;
    }

    private boolean open(Instant now, LocalTime from, LocalTime to) {
        LocalDate today = LearningActivityService.localDate(now);
        return isWorkingDay(today) && !now.isBefore(at(today, from)) && now.isBefore(at(today, to));
    }

    private boolean isWorkingDay(LocalDate day) {
        return WorkingDayStreak.isWorkingDay(day, calendar);
    }

    private static Instant at(LocalDate day, LocalTime time) {
        return day.atTime(time).atZone(LearningActivityService.ZONE).toInstant();
    }
}
