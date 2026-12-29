package vn.com.coreacademy.assistant.course;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import vn.com.coreacademy.assistant.config.GenerationProperties;
import vn.com.coreacademy.assistant.exception.AssistantResponseCode;
import vn.com.coreacademy.common.exception.BusinessException;

/**
 * The daily allowance of course generation: a user starts at most {@code jobs-per-day} jobs in any 24 hours. Deleted,
 * cancelled and failed ones count too, so deleting does not give the allowance back. The sessions of a Trợ lý ngoài do
 * not count: they cost our model nothing and have their own limit of open sessions.
 */
@Component
@RequiredArgsConstructor
public class GenerationAllowance {
    private static final Duration DAY = Duration.ofHours(24);

    private final CourseJobRepository jobs;
    private final GenerationProperties properties;

    /** Serialises the check and the insert of one user's starts. Must run inside the inserting transaction. */
    public void lock(String userId) {
        jobs.lockOwner(userId);
    }

    /** Refuses a start after the day's allowance, telling the user when the oldest one leaves the 24 hours. */
    public void require(String userId) {
        List<OffsetDateTime> started = jobs.startedSince(userId, OffsetDateTime.now().minus(DAY));
        if (started.size() < properties.jobsPerDay()) {
            return;
        }
        throw BusinessException.field(AssistantResponseCode.JOB_RATE_LIMITED, "limit", "DAILY_LIMIT",
            "Bạn đã tạo " + properties.jobsPerDay() + " khóa học bằng AI trong ngày, thử lại sau "
                + waitText(started, properties.jobsPerDay()) + ".");
    }

    /** How long until the oldest of the last {@code allowed} times ({@code times} oldest first) leaves the 24 hours. */
    private static String waitText(List<OffsetDateTime> times, int allowed) {
        Duration wait = Duration.between(OffsetDateTime.now(), times.get(times.size() - allowed).plus(DAY));
        long minutes = Math.max(1, (wait.toSeconds() + 59) / 60);

        return minutes >= 60 ? (minutes + 59) / 60 + " giờ" : minutes + " phút";
    }
}
