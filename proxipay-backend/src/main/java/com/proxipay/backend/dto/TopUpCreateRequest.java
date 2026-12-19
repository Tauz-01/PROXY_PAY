package com.proxipay.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

public record TopUpCreateRequest(
        @NotNull(message = "Amount is required")
        @DecimalMin(value = "1.00", message = "Minimum top-up amount is ₹1.00")
        @DecimalMax(value = "10000.00", message = "Maximum top-up amount is ₹10,000.00")
        BigDecimal amount,

        String provider
) {}
