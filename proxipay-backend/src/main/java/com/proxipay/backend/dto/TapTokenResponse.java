package com.proxipay.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record TapTokenResponse(
        String token,
        String tokenType,
        Instant expiresAt,
        long expiresInSeconds,
        BigDecimal maxAmount,
        String terminalId,
        Instant createdAt
) {
}
