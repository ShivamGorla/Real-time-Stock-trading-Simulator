package com.stocktrading.simulator.dto;

import com.stocktrading.simulator.service.IdentityNormalizer;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record InitiateRegistrationRequest(
        @NotBlank(message = "Email is required")
        @Email(message = "Email must be valid")
        @Size(max = 255)
        String email
) {
    public InitiateRegistrationRequest {
        email = IdentityNormalizer.normalizeEmail(email);
    }
}
