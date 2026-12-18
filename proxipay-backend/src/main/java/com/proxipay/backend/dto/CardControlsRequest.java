package com.proxipay.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;

import java.math.BigDecimal;

/**
 * Partial update for the Android app's "Block card" and "Daily spending limit" controls.
 */
public record CardControlsRequest(
        Boolean blocked,

        @DecimalMin(value = "100.00", message = "Daily limit must be at least 100.00")
        @DecimalMax(value = "2000.00", message = "Daily limit must be at most 2000.00")
        @Digits(integer = 4, fraction = 2, message = "Daily limit may have at most 2 decimal places")
        BigDecimal dailyLimit
) {
}
