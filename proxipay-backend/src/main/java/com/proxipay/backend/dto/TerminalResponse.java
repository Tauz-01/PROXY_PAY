package com.proxipay.backend.dto;

import com.proxipay.backend.entity.TerminalStatus;

import java.time.Instant;

public record TerminalResponse(
        String terminalId,
        String name,
        String location,
        TerminalStatus status,
        Instant createdAt,
        Instant updatedAt
) {
}
