package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.proxipay.backend.entity.PaymentProvider;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record AddMoneyRequest(
        @NotNull(message = "Amount is required")
        @DecimalMin(value = "1.00", message = "Minimum top-up amount is 1.00")
        @DecimalMax(value = "10000.00", message = "Maximum top-up amount is 10000.00")
        @Digits(integer = 5, fraction = 2, message = "Amount may have at most 2 decimal places")
        BigDecimal amount,

        @JsonAlias({"method"})
        @NotNull(message = "Payment provider is required")
        PaymentProvider provider,

        /**
         * Client-generated idempotency key. Replaying the same key returns the
         * original transaction instead of crediting the wallet twice.
         */
        @JsonAlias({"idempotencyKey", "requestId"})
        @NotBlank(message = "clientRequestId is required")
        @Size(max = 64, message = "clientRequestId must be at most 64 characters")
        @Pattern(
                regexp = "[A-Za-z0-9][A-Za-z0-9._:-]{0,63}",
                message = "clientRequestId may contain letters, digits, dot, underscore, colon and hyphen"
        )
        String clientRequestId
) {
}
