package com.proxipay.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record WalletResponse(
        UUID id,
        BigDecimal balance,
        String currency,
        boolean blocked,
        BigDecimal dailyLimit,
        Instant createdAt,
        Instant updatedAt
) {
}
