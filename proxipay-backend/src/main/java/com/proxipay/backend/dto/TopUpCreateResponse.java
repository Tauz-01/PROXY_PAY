package com.proxipay.backend.dto;

import java.math.BigDecimal;

public record TopUpCreateResponse(
        String txnId,
        BigDecimal amount,
        String status,
        String receiverUpiId,
        String receiverName,
        String upiUrl
) {}
