package com.proxipay.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Transaction view shaped for the existing Android Store.Txn model:
 * type, title, sub, amount and time are all present. Terminal payment metadata
 * is additive and ignored by older clients.
 */
public record TransactionResponse(
        UUID id,
        String referenceId,
        String type,
        String title,
        String sub,
        BigDecimal amount,
        String provider,
        String providerDisplayName,
        String status,
        BigDecimal balanceAfter,
        long time,
        Instant createdAt,
        String terminalId,
        String terminalName,
        String paymentReference
) {
}
