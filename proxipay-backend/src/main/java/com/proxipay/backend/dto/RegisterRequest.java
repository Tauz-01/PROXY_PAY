package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @JsonAlias({"username"})
        @NotBlank(message = "Name is required")
        @Size(min = 3, max = 80, message = "Name must be between 3 and 80 characters")
        String name,

        @JsonAlias({"mobile", "mobileNumber"})
        @NotBlank(message = "Phone is required")
        @Pattern(regexp = "[6-9][0-9]{9}", message = "Phone must be a valid 10-digit Indian mobile number")
        String phone,

        @NotNull(message = "Age is required")
        @Min(value = 10, message = "Age must be at least 10")
        @Max(value = 100, message = "Age must be at most 100")
        Integer age,

        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        String password
) {
}
