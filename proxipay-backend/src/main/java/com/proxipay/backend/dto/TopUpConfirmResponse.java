package com.proxipay.backend.dto;

import java.math.BigDecimal;

public record TopUpConfirmResponse(
        String status,
        String message,
        String txnId,
        BigDecimal amount,
        BigDecimal balance,
        boolean duplicate
) {}
