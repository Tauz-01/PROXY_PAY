package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @JsonAlias({"mobile", "mobileNumber"})
        @NotBlank(message = "Phone is required")
        @Pattern(regexp = "[6-9][0-9]{9}", message = "Phone must be a valid 10-digit Indian mobile number")
        String phone,

        @NotBlank(message = "Password is required")
        @Size(max = 72, message = "Password is too long")
        String password
) {
}
