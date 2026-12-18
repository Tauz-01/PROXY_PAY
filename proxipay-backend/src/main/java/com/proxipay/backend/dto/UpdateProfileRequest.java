package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

public record UpdateProfileRequest(
        @JsonAlias({"username"})
        @Size(min = 3, max = 80, message = "Name must be between 3 and 80 characters")
        String name,

        @Min(value = 10, message = "Age must be at least 10")
        @Max(value = 100, message = "Age must be at most 100")
        Integer age
) {
}
