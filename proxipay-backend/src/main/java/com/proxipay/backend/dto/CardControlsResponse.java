package com.proxipay.backend.dto;

import java.math.BigDecimal;

public record CardControlsResponse(
        boolean blocked,
        BigDecimal dailyLimit,
        BigDecimal spentToday,
        BigDecimal remainingToday
) {
}
