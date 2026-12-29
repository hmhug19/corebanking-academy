package vn.com.coreacademy.coauthoring.dto;

import java.time.Instant;

public record EditingTicket(String ticket, Instant expiresAt) {
    @Override
    public String toString() {
        return "EditingTicket[redacted]";
    }
}
