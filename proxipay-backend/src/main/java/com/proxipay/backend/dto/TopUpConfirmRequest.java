package com.proxipay.backend.dto;

import jakarta.validation.constraints.NotBlank;

public record TopUpConfirmRequest(
        @NotBlank(message = "txnId is required")
        String txnId,

        @NotBlank(message = "status is required")
        String status
) {}
