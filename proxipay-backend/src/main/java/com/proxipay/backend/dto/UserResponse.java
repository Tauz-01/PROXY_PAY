package com.proxipay.backend.dto;

import java.time.Instant;
import java.util.UUID;

public record UserResponse(
        UUID id,
        String name,
        String phone,
        Integer age,
        String cardNumber,
        Instant createdAt
) {
}
