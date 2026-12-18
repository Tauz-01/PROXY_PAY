package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TerminalRegisterRequest(
        @NotBlank(message = "Terminal name is required")
        @Size(min = 3, max = 80, message = "Terminal name must be between 3 and 80 characters")
        String name,

        @Size(max = 120, message = "Location must be at most 120 characters")
        String location
) {
}
