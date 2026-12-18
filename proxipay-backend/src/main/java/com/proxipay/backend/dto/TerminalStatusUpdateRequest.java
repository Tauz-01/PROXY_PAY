package com.proxipay.backend.dto;

import com.proxipay.backend.entity.TerminalStatus;
import jakarta.validation.constraints.NotNull;

public record TerminalStatusUpdateRequest(
        @NotNull(message = "Terminal status is required")
        TerminalStatus status
) {
}
