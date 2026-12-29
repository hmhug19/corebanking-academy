package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import vn.com.coreacademy.learning.constants.LearningCodes.FollowUpResult;
import vn.com.coreacademy.learning.repository.custom.CourseFollowUpRepository.Obligation;

/**
 * Các nghĩa vụ còn hiệu lực của một người với một khóa tại một thời điểm. Danh sách và thao tác dùng chung lớp này để
 * nút bị khóa trên màn hình và kết quả của server có cùng lý do.
 */
record FollowUpObligations(List<Obligation> all, Instant now) {
    private static final Comparator<Obligation> BY_DUE = Comparator.comparing(FollowUpObligations::due)
        .thenComparing(obligation -> obligation.recipient().getId());

    static Instant due(Obligation obligation) {
        return obligation.recipient().getEffectiveDueAt();
    }

    static boolean ofPath(Obligation obligation) {
        return obligation.assignment().getPathId() != null;
    }

    /** Hạn sớm nhất trong các nghĩa vụ đã mở, đúng quy tắc của báo cáo. */
    Optional<Instant> currentDue() {
        return withDue().stream().map(FollowUpObligations::due).min(Comparator.naturalOrder());
    }

    /** Nghĩa vụ giao tay có hạn sớm nhất: nơi lời nhắc được gắn vào. */
    Optional<Obligation> toRemind() {
        return withDue().stream().filter(obligation -> !ofPath(obligation)).min(BY_DUE);
    }

    /** Mọi nghĩa vụ có hạn sớm hơn dueAt, kể cả chưa mở: để sót một cái thì hạn cũ quay lại khi nó mở. */
    List<Obligation> dueBefore(Instant dueAt) {
        return all.stream().filter(obligation -> due(obligation) != null && due(obligation).isBefore(dueAt)).toList();
    }

    /** Lý do chung khi không có hạn nào đang hiệu lực. */
    String withoutDue() {
        if (all.isEmpty()) {
            return FollowUpResult.NO_OBLIGATION;
        }
        return started().isEmpty() ? FollowUpResult.NOT_OPEN_YET : FollowUpResult.NO_DUE_DATE;
    }

    private List<Obligation> started() {
        return all.stream().filter(obligation -> !obligation.recipient().getEffectiveStartAt().isAfter(now)).toList();
    }

    private List<Obligation> withDue() {
        return started().stream().filter(obligation -> Objects.nonNull(due(obligation))).toList();
    }
}
