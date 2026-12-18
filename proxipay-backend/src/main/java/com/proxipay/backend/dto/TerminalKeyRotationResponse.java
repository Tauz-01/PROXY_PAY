package com.proxipay.backend.dto;

import java.time.Instant;

public record TerminalKeyRotationResponse(
        String terminalId,
        String apiKey,
        Instant rotatedAt,
        String message
) {
}
