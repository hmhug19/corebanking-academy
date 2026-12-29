package vn.com.coreacademy.coauthoring.dto;

import java.time.Instant;

/** Danh tính đã xác thực của một kết nối: lấy từ vé, không bao giờ từ tin của trang. */
public record EditingAccess(Long courseId, Long revisionId, String userId, long authorizationVersion,
                            String sessionId, Instant tokenExpiresAt) {
}
