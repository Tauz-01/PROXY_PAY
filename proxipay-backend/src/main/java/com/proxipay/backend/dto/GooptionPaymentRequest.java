package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Direct customer payment initiated by tapping a Gooption NFC card/tag on the
 * phone. The authenticated JWT identifies the customer wallet; the tag only
 * supplies descriptive details (merchant and amount) and an optional tag id.
 */
public record GooptionPaymentRequest(
        @NotBlank(message = "Merchant name is required")
        @Size(max = 80, message = "Merchant name must be at most 80 characters")
        String merchant,

        @NotNull(message = "Amount is required")
        @DecimalMin(value = "1.00", message = "Minimum payment amount is 1.00")
        @DecimalMax(value = "10000.00", message = "Maximum payment amount is 10000.00")
        @Digits(integer = 5, fraction = 2, message = "Amount may have at most 2 decimal places")
        BigDecimal amount,

        @JsonAlias({"tag", "tagUid", "cardId"})
        @Size(max = 64, message = "tagId must be at most 64 characters")
        String tagId,

        /**
         * Client-generated idempotency key. Replaying the same key returns the
         * original payment instead of debiting the wallet twice.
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
