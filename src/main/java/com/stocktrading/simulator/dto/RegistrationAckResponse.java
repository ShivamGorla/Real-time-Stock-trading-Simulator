package com.stocktrading.simulator.dto;

/**
 * Neutral, externally consistent registration acknowledgement returned by {@code POST /api/auth/register}
 * so new registrations and duplicate-email requests cannot be distinguished.
 */
public record RegistrationAckResponse(String status, String message) {

    public static RegistrationAckResponse accepted() {
        return new RegistrationAckResponse(
            "ACCEPTED",
            "If registration can be completed using the supplied details, you can sign in or follow any verification instructions for your account."
        );
    }
}
