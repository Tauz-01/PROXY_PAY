package com.proxipay.backend.dto;

import java.time.Instant;
import java.util.UUID;

public record NfcCardResponse(
        UUID id,
        String uid,
        String label,
        boolean active,
        Instant createdAt,
        Instant updatedAt,
        Instant lastUsedAt,
        boolean alreadyRegistered
) {
}
