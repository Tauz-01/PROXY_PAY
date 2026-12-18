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

public record TerminalPaymentRequest(
        @JsonAlias({"terminal_id"})
        @NotBlank(message = "terminalId is required")
        @Size(max = 40, message = "terminalId must be at most 40 characters")
        String terminalId,

        @JsonAlias({"reference", "paymentRef", "payment_reference"})
        @NotBlank(message = "paymentReference is required")
        @Size(min = 4, max = 64, message = "paymentReference must be between 4 and 64 characters")
        @Pattern(
                regexp = "[A-Za-z0-9][A-Za-z0-9._:-]{3,63}",
                message = "paymentReference may contain letters, digits, dot, underscore, colon and hyphen"
        )
        String paymentReference,

        @NotNull(message = "Amount is required")
        @DecimalMin(value = "1.00", message = "Minimum payment amount is 1.00")
        @DecimalMax(value = "10000.00", message = "Maximum payment amount is 10000.00")
        @Digits(integer = 5, fraction = 2, message = "Amount may have at most 2 decimal places")
        BigDecimal amount,

        /**
         * Short-lived, single-use token created by the authenticated customer
         * app. This is the customer's proof of authorization. It is validated
         * by the service so the ESP32 receives a clear UNAUTHORIZED status
         * rather than a generic validation error. An unregistered NFC UID
         * alone is never sufficient.
         */
        @JsonAlias({"customerAuthToken", "token"})
        @Size(max = 200, message = "customerToken is too long")
        String customerToken,

        /**
         * Opaque card UID read by the terminal, independent of the reader model.
         * When customerToken is present this is an audit hint only. When no
         * token is supplied, the service normalises the UID and resolves it to
         * a previously registered card. A UID that is not registered is never
         * treated as customer identity.
         */
        @JsonAlias({"uid", "nfc_uid"})
        @Size(max = 64, message = "nfcUid must be at most 64 characters")
        String nfcUid
) {
}
