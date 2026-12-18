package com.proxipay.backend.dto;

import com.proxipay.backend.entity.TerminalStatus;

import java.time.Instant;

/**
 * The apiKey is returned exactly once, at terminal registration. It is never
 * available from GET endpoints and is stored only as a BCrypt hash.
 */
public record TerminalRegistrationResponse(
        String terminalId,
        String name,
        String location,
        TerminalStatus status,
        String apiKey,
        Instant createdAt,
        String message
) {
}
