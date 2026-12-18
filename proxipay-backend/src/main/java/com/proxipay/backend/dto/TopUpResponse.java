package com.proxipay.backend.dto;

import com.proxipay.backend.entity.PaymentProvider;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TopUpResponse(
        UUID transactionId,
        String referenceId,
        String status,
        boolean duplicate,
        BigDecimal amount,
        PaymentProvider provider,
        String providerDisplayName,
        BigDecimal balance,
        Instant createdAt,
        TransactionResponse transaction
) {
}
