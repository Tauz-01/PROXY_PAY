package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Created by the authenticated Android user after biometric confirmation.
 * The returned token is presented to the terminal over NFC/HCE and is
 * single-use, short-lived and capped at maxAmount.
 */
public record CreateTapTokenRequest(
        @JsonAlias({"max_amount"})
        @NotNull(message = "maxAmount is required")
        @DecimalMin(value = "1.00", message = "maxAmount must be at least 1.00")
        @DecimalMax(value = "10000.00", message = "maxAmount must be at most 10000.00")
        @Digits(integer = 5, fraction = 2, message = "maxAmount may have at most 2 decimal places")
        BigDecimal maxAmount,

        @JsonAlias({"ttl", "ttl_seconds"})
        @Min(value = 30, message = "ttlSeconds must be at least 30")
        @Max(value = 300, message = "ttlSeconds must be at most 300")
        Integer ttlSeconds,

        @JsonAlias({"terminal_id"})
        @Size(max = 40, message = "terminalId must be at most 40 characters")
        String terminalId
) {
}
