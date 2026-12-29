package vn.com.coreacademy.coauthoring.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.coauthoring.config.EditingProperties;
import vn.com.coreacademy.coauthoring.constants.EditingLimits;
import vn.com.coreacademy.coauthoring.dto.EditingAccess;
import vn.com.coreacademy.coauthoring.dto.EditingTicket;
import vn.com.coreacademy.coauthoring.repository.EditingRepository;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.learning.service.LearningDraftAccess;
import vn.com.coreacademy.security.SecurityContextUtils;

/** Vé dùng một lần: token đăng nhập không bao giờ nằm trong URL của WebSocket. */
@Service
@RequiredArgsConstructor
public class EditingTickets {
    private static final int TICKET_BYTES = 32;

    private final EditingRepository repository;
    private final EditingProperties properties;
    private final LearningIdentityService identity;
    private final LearningDraftAccess drafts;
    private final SecureRandom random = new SecureRandom();

    @Transactional
    public EditingTicket issue(Long courseId, Long revisionId) {
        String userId = SecurityContextUtils.getUserId();
        Instant tokenExpiresAt = SecurityContextUtils.getExpiresAt();
        if (tokenExpiresAt == null) {
            throw new BusinessException(ResponseCode.UNAUTHORIZED);
        }
        var access = new EditingAccess(courseId, revisionId, userId, SecurityContextUtils.getAuthorizationVersion(),
            SecurityContextUtils.getSessionId(), tokenExpiresAt);
        requireValid(access);

        boolean full = repository.present(revisionId).stream().map(EditingRepository.Presence::userId)
            .filter(other -> !other.equals(userId)).distinct().count() >= EditingLimits.MAX_PEOPLE;
        if (full || repository.waitingTickets(userId) >= EditingLimits.MAX_WAITING_TICKETS) {
            throw new BusinessException(ResponseCode.TOO_MANY_REQUESTS);
        }
        byte[] secret = new byte[TICKET_BYTES];
        random.nextBytes(secret);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return new EditingTicket(ticket, repository.addTicket(hash(ticket), access, properties.ticketTtl()));
    }

    /** Đổi vé lấy danh tính; vé sai, hết hạn hoặc đã dùng, hay quyền vừa mất thì từ chối. */
    public EditingAccess take(String ticket) {
        EditingAccess access = repository.takeTicket(hash(ticket == null ? "" : ticket))
            .orElseThrow(() -> new BusinessException(ResponseCode.UNAUTHORIZED));
        requireValid(access);
        return access;
    }

    /** Phiên và quyền viết còn hiệu lực; trả version hiện tại của bản nháp. */
    public long requireValid(EditingAccess access) {
        if (!access.tokenExpiresAt().isAfter(Instant.now())) {
            throw new BusinessException(ResponseCode.UNAUTHORIZED);
        }
        identity.requireSession(access.userId(), access.authorizationVersion(), access.sessionId());
        return drafts.requireWritable(access.userId(), access.courseId(), access.revisionId());
    }

    private static String hash(String ticket) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(ticket.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
