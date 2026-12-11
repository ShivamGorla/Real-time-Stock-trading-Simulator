package com.stocktrading.simulator.service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Single authoritative identity normalization and BCrypt byte-length policy.
 *
 * <ul>
 *   <li>Usernames: trimmed of leading/trailing whitespace; case preserved for legacy compatibility (e.g. mixed-case usernames).</li>
 *   <li>Emails: trimmed and lowercased with {@link Locale#ROOT}; dots and plus-aliases are preserved.</li>
 *   <li>Passwords: never trimmed or lowercased; validated against BCrypt's 72-byte UTF-8 limit to prevent silent truncation.</li>
 * </ul>
 */
public final class IdentityNormalizer {

    public static final int BCRYPT_MAX_BYTES = 72;

    private IdentityNormalizer() {}

    public static String normalizeUsername(String raw) {
        return raw == null ? null : raw.trim();
    }

    public static String normalizeEmail(String raw) {
        return raw == null ? null : raw.trim().toLowerCase(Locale.ROOT);
    }

    public static String normalizeDisplayName(String raw) {
        return raw == null ? null : raw.trim();
    }

    public static void validateBcryptByteLength(String rawPassword) {
        if (rawPassword == null) {
            throw new IllegalArgumentException("Password is required");
        }
        if (rawPassword.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
            throw new IllegalArgumentException("Password must not exceed 72 UTF-8 bytes");
        }
    }
}
