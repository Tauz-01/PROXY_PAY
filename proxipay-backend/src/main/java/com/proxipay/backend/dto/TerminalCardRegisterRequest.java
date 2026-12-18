package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Sent by the terminal application after the customer taps a card. The
 * customerToken proves the customer's intent; the terminal headers prove which
 * terminal performed the tap. The UID itself is not trusted as identity.
 */
public record TerminalCardRegisterRequest(
        @JsonAlias({"customerAuthToken", "token"})
        @NotBlank(message = "customerToken is required")
        @Size(max = 200, message = "customerToken is too long")
        String customerToken,

        @JsonAlias({"uid", "nfc_uid"})
        @NotBlank(message = "nfcUid is required")
        @Size(max = 64, message = "nfcUid must be at most 64 characters")
        String nfcUid,

        @Size(max = 80, message = "label must be at most 80 characters")
        String label
) {
}
