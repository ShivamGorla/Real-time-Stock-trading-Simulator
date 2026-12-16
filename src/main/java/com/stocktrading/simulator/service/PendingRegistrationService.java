package com.stocktrading.simulator.service;

import com.stocktrading.simulator.dto.CompleteRegistrationRequest;
import com.stocktrading.simulator.model.PendingRegistration;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.repository.PendingRegistrationRepository;
import com.stocktrading.simulator.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * Two-phase registration service for {@code email-verification-required=true} mode.
 * Establishes mailbox ownership via a short-lived, single-use hashed token before any
 * permanent {@link User} or {@code Wallet} is created or any username is reserved.
 */
@Service
public class PendingRegistrationService {

    private static final Duration TOKEN_TTL = Duration.ofMinutes(30);
    private static final Duration COOLDOWN = Duration.ofSeconds(60);
    private static final Duration CLEANUP_RETENTION = Duration.ofHours(24);
    private static final int MAX_SAVE_ATTEMPTS = 10;

    private final PendingRegistrationRepository pendingRepository;
    private final UserRepository userRepository;
    private final WalletService walletService;
    private final PublicUserIdGenerator publicUserIdGenerator;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final SecureRandom random = new SecureRandom();

    public PendingRegistrationService(PendingRegistrationRepository pendingRepository,
                                      UserRepository userRepository,
                                      WalletService walletService,
                                      PublicUserIdGenerator publicUserIdGenerator,
                                      PasswordEncoder passwordEncoder,
                                      EmailService emailService) {
        this.pendingRepository = pendingRepository;
        this.userRepository = userRepository;
        this.walletService = walletService;
        this.publicUserIdGenerator = publicUserIdGenerator;
        this.passwordEncoder = passwordEncoder;
        this.emailService = emailService;
    }

    /**
     * Initiates registration for an email address without revealing whether the address
     * already exists and without creating any user, wallet, or username reservation.
     */
    @Transactional
    public void initiate(String rawEmail) {
        String normalizedEmail = IdentityNormalizer.normalizeEmail(rawEmail);
        if (normalizedEmail == null || normalizedEmail.isBlank()) {
            return;
        }
        // Work-factor parity / no-op when account already exists
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            return;
        }
        Instant now = Instant.now();
        if (pendingRepository.existsByEmailAndCreatedAtAfter(normalizedEmail, now.minus(COOLDOWN))) {
            return;
        }
        pendingRepository.invalidateOutstandingForEmail(normalizedEmail, now);

        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String hash = AuthTokenService.sha256(rawToken);
        pendingRepository.save(new PendingRegistration(normalizedEmail, hash, now, now.plus(TOKEN_TTL)));
        emailService.sendPendingRegistration(normalizedEmail, rawToken);
    }

    /**
     * Establishes mailbox ownership via explicit CSRF-protected POST before revealing
     * the verified email or allowing account completion.
     */
    @Transactional
    public String confirmMailbox(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("This link is invalid.");
        }
        String hash = AuthTokenService.sha256(rawToken.trim());
        Instant now = Instant.now();
        pendingRepository.markVerifiedIfValid(hash, now);
        PendingRegistration pending = pendingRepository.findByTokenHash(hash)
                .orElseThrow(() -> new IllegalArgumentException("This link is invalid."));
        if (pending.getConsumedAt() != null) {
            throw new IllegalArgumentException("This link has already been used.");
        }
        if (!pending.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException("This link has expired. Request a new one.");
        }
        if (userRepository.existsByEmailIgnoreCase(pending.getEmail())) {
            throw new IllegalArgumentException("This link is no longer valid.");
        }
        return pending.getEmail();
    }

    /**
     * Atomically consumes the verified mailbox token and creates the permanent User + Wallet.
     * Any email supplied outside the verified token is never accepted.
     */
    @Transactional
    public User completeRegistration(CompleteRegistrationRequest request) {
        if (request == null || request.token() == null || request.token().isBlank()) {
            throw new IllegalArgumentException("This link is invalid.");
        }
        if (!request.password().equals(request.confirmPassword())) {
            throw new IllegalArgumentException("Passwords do not match");
        }
        IdentityNormalizer.validateBcryptByteLength(request.password());

        String normalizedName = request.name() == null ? null : request.name().trim();
        String normalizedUsername = IdentityNormalizer.normalizeUsername(request.username());
        if (normalizedName == null || normalizedName.isBlank()) {
            throw new IllegalArgumentException("Name is required");
        }
        if (normalizedUsername == null || normalizedUsername.length() < 3 || normalizedUsername.length() > 50) {
            throw new IllegalArgumentException("Username must be between 3 and 50 characters");
        }

        String hash = AuthTokenService.sha256(request.token().trim());
        Instant now = Instant.now();
        PendingRegistration pending = pendingRepository.findByTokenHash(hash)
                .orElseThrow(() -> new IllegalArgumentException("This link is invalid."));
        if (pending.getConsumedAt() != null) {
            throw new IllegalArgumentException("This link has already been used.");
        }
        if (!pending.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException("This link has expired. Request a new one.");
        }
        if (pending.getVerifiedAt() == null) {
            throw new IllegalArgumentException("Confirm your email address first before completing registration.");
        }

        int consumed = pendingRepository.consumeIfVerifiedAndValid(hash, now);
        if (consumed != 1) {
            throw new IllegalArgumentException("This link has already been used.");
        }

        String verifiedEmail = pending.getEmail();
        if (userRepository.existsByEmailIgnoreCase(verifiedEmail)) {
            throw new IllegalArgumentException("An account for this email already exists.");
        }
        if (userRepository.existsByUsername(normalizedUsername)) {
            throw new IllegalArgumentException("Username is already taken");
        }

        String passwordHash = passwordEncoder.encode(request.password());
        for (int attempt = 0; attempt < MAX_SAVE_ATTEMPTS; attempt++) {
            try {
                User user = new User(normalizedName, normalizedUsername, verifiedEmail, passwordHash);
                user.setPublicUserId(publicUserIdGenerator.next());
                user.setEmailVerified(true);
                User saved = userRepository.saveAndFlush(user);
                walletService.createWalletWithInitialBalance(saved);
                return saved;
            } catch (DataIntegrityViolationException ex) {
                if (userRepository.existsByUsername(normalizedUsername)) {
                    throw new IllegalArgumentException("Username is already taken");
                }
                if (userRepository.existsByEmailIgnoreCase(verifiedEmail)) {
                    throw new IllegalArgumentException("An account for this email already exists.");
                }
            }
        }
        throw new IllegalStateException("Could not create the account, please try again");
    }

    @Scheduled(fixedDelay = 3600_000L)
    @Transactional
    public int purgeAbandonedRegistrations() {
        return pendingRepository.deleteExpiredOrConsumedBefore(Instant.now().minus(CLEANUP_RETENTION));
    }
}
