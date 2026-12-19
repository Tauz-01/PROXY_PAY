package com.proxipay.backend.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record GooptionPaymentResponse(
        String status,
        String message,
        boolean duplicate,
        UUID transactionId,
        String referenceId,
        String merchant,
        String tagId,
        BigDecimal amount,
        BigDecimal balance,
        TransactionResponse transaction
) {
}
