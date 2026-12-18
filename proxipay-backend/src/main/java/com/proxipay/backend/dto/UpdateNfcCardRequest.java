package com.proxipay.backend.dto;

import jakarta.validation.constraints.Size;

/**
 * Partial update for a registered card. At least one field must be present;
 * the service enforces that rule so an empty body cannot silently succeed.
 */
public record UpdateNfcCardRequest(
        Boolean active,

        @Size(max = 80, message = "label must be at most 80 characters")
        String label
) {
}
