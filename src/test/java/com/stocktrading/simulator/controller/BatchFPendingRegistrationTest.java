package com.stocktrading.simulator.controller;

import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.model.AuthToken;
import com.stocktrading.simulator.model.PendingRegistration;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.repository.*;
import com.stocktrading.simulator.service.AuthTokenService;
import com.stocktrading.simulator.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.auth.email-verification-required=true")
@AutoConfigureMockMvc
@Import(BatchFPendingRegistrationTest.RecordingMailConfig.class)
class BatchFPendingRegistrationTest {

    @TestConfiguration
    static class RecordingMailConfig {
        @Bean
        RecordingMailSender javaMailSender() {
            return new RecordingMailSender();
        }
    }

    static class RecordingMailSender extends JavaMailSenderImpl {
        final List<SimpleMailMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(SimpleMailMessage simpleMessage) {
            sent.add(simpleMessage);
        }

        @Override
        public void send(SimpleMailMessage... simpleMessages) {
            for (SimpleMailMessage m : simpleMessages) {
                sent.add(m);
            }
        }
    }

    private static final Pattern TOKEN = Pattern.compile("token=([A-Za-z0-9_-]+)");

    @Autowired private MockMvc mockMvc;
    @Autowired private RecordingMailSender mail;
    @Autowired private UserService userService;
    @Autowired private AuthTokenService authTokenService;
    @Autowired private PendingRegistrationRepository pendingRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private AuthTokenRepository authTokenRepository;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private HoldingRepository holdingRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private TradeRepository tradeRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @BeforeEach
    @AfterEach
    void cleanup() {
        mail.sent.clear();
        tradeRepository.deleteAll();
        orderRepository.deleteAll();
        holdingRepository.deleteAll();
        paymentTransactionRepository.deleteAll();
        authTokenRepository.deleteAll();
        pendingRepository.deleteAll();
        walletTransactionRepository.deleteAll();
        walletRepository.deleteAll();
        userRepository.deleteAll();
    }

    private static String sha256(String raw) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(digest);
    }

    private String tokenFromLastMail(int expectedCount) {
        await().atMost(Duration.ofSeconds(5)).until(() -> mail.sent.size() >= expectedCount);
        Matcher m = TOKEN.matcher(mail.sent.get(mail.sent.size() - 1).getText());
        assertTrue(m.find(), "Expected token in email body");
        return m.group(1);
    }

    @Test
    void twoPhaseRegistration_protectsMultiRequestPrivacyAndCompletesAtomically() throws Exception {
        // 1-4: New email initiation returns 202, stores only hashed token, creates 0 users/wallets
        String rawEmail = "  New.User+Tag@Example.COM  ";
        String expectedEmail = "new.user+tag@example.com";

        MvcResult initNew = mockMvc.perform(post("/api/auth/register/initiate").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + rawEmail + "\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andReturn();

        assertEquals(0, userRepository.count());
        assertEquals(0, walletRepository.count());
        String token = tokenFromLastMail(1);
        assertThat(pendingRepository.findAll()).noneMatch(p -> p.getTokenHash().equals(token));

        // 5: GET/HEAD on confirmation page do not verify or consume token; no-referrer meta present
        mockMvc.perform(get("/complete-registration.html").param("token", token))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<meta name=\"referrer\" content=\"no-referrer\">")));
        mockMvc.perform(head("/complete-registration.html").param("token", token))
                .andExpect(status().isOk());
        PendingRegistration stillUnverified = pendingRepository.findByTokenHash(sha256(token)).orElseThrow();
        assertNull(stillUnverified.getVerifiedAt());
        assertNull(stillUnverified.getConsumedAt());

        // 10: Completion before explicit POST email confirmation fails
        mockMvc.perform(post("/api/auth/register/complete").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"token":"%s","name":"Alice","username":"alice_p2","password":"Password123!","confirmPassword":"Password123!"}
                                """.formatted(token)))
                .andExpect(status().isBadRequest());

        // 7: Missing CSRF rejected
        mockMvc.perform(post("/api/auth/register/confirm-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        // 6: Explicit POST confirm-email establishes mailbox ownership
        mockMvc.perform(post("/api/auth/register/confirm-email").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true))
                .andExpect(jsonPath("$.email").value(expectedEmail));
        assertEquals(0, userRepository.count());

        // 11 & 15: Multi-request privacy: unverified requester calling /api/auth/register cannot reserve username or preconfigure password
        MvcResult probe1 = mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Attacker","username":"reserved_probe","email":"probe1@example.com","password":"AttackerPass1!","confirmPassword":"AttackerPass1!"}
                                """))
                .andExpect(status().isAccepted())
                .andReturn();
        MvcResult probe2 = mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Attacker2","username":"reserved_probe","email":"%s","password":"OtherPass1!","confirmPassword":"OtherPass1!"}
                                """.formatted(expectedEmail)))
                .andExpect(status().isAccepted())
                .andReturn();
        assertEquals(probe1.getResponse().getContentAsString(), probe2.getResponse().getContentAsString());
        assertEquals(0, userRepository.count());

        // 12 & 13: Concurrent completion with same verified token (plus ignored spoofed email) creates exactly 1 User + 1 Wallet + 1 ledger row
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> statuses = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final String uname = (i == 0) ? "reserved_probe" : "alice_other";
            statuses.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/auth/register/complete").with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"token":"%s","name":"Real Owner","username":"%s","email":"spoofed@evil.com","password":"RealPassword1!","confirmPassword":"RealPassword1!"}
                                        """.formatted(token, uname)))
                        .andReturn().getResponse().getStatus();
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        int createdCount = 0;
        int rejectedCount = 0;
        for (Future<Integer> f : statuses) {
            int st = f.get(10, TimeUnit.SECONDS);
            if (st == 201) createdCount++;
            else if (st == 400) rejectedCount++;
        }
        pool.shutdownNow();
        assertEquals(1, createdCount);
        assertEquals(1, rejectedCount);
        assertEquals(1, userRepository.count());
        assertEquals(1, walletRepository.count());
        assertEquals(1, walletTransactionRepository.count());

        User created = userRepository.findAll().get(0);
        assertEquals(expectedEmail, created.getEmail());
        assertTrue(Boolean.TRUE.equals(created.getEmailVerified()));
        assertTrue(passwordEncoder.matches("RealPassword1!", created.getPasswordHash()));
        assertEquals(0, new BigDecimal("100000.00").compareTo(walletRepository.findByUserId(created.getId()).orElseThrow().getBalance()));

        // 9: Replay of consumed token fails
        mockMvc.perform(post("/api/auth/register/complete").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"token":"%s","name":"Replay","username":"replay_u","password":"Password123!","confirmPassword":"Password123!"}
                                """.formatted(token)))
                .andExpect(status().isBadRequest());

        // 2, 3, 14: Existing-email initiation returns identical 202, sends no pending registration, and never overwrites user
        mail.sent.clear();
        MvcResult initExisting = mockMvc.perform(post("/api/auth/register/initiate").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + expectedEmail.toUpperCase() + "\"}"))
                .andExpect(status().isAccepted())
                .andReturn();
        assertEquals(initNew.getResponse().getContentAsString(), initExisting.getResponse().getContentAsString());
        assertEquals(1, userRepository.count());
        assertTrue(passwordEncoder.matches("RealPassword1!", userRepository.findById(created.getId()).orElseThrow().getPasswordHash()));

        // 8: Invalid and expired tokens fail
        mockMvc.perform(post("/api/auth/register/confirm-email").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"nonexistent-token\"}"))
                .andExpect(status().isBadRequest());

        String expiredRaw = "expired-pending-" + System.nanoTime();
        pendingRepository.save(new PendingRegistration(
                "exp@example.com", sha256(expiredRaw),
                Instant.now().minusSeconds(3600), Instant.now().minusSeconds(60)));
        mockMvc.perform(post("/api/auth/register/confirm-email").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + expiredRaw + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void historicalAccountsAndPasswordRecovery_remainFunctionalUnderVerifiedMode() throws Exception {
        // 17: Historical legacy verified account (email_verified = NULL) logs in cleanly
        RegisterRequest leg = new RegisterRequest();
        leg.setName("Legacy User");
        leg.setUsername("legacy_hist");
        leg.setEmail("legacy_hist@example.com");
        leg.setPassword("LegacyPass123!");
        leg.setConfirmPassword("LegacyPass123!");
        userService.registerUser(leg);
        User legacy = userRepository.findByUsername("legacy_hist").orElseThrow();
        legacy.setEmailVerified(null);
        userRepository.saveAndFlush(legacy);

        mockMvc.perform(formLogin("/api/auth/login").user("legacy_hist").password("LegacyPass123!"))
                .andExpect(status().isOk());

        // 18: Historical unverified account (email_verified = false) blocked at login until POST /api/auth/verify-email
        RegisterRequest unv = new RegisterRequest();
        unv.setName("Unverified Hist");
        unv.setUsername("unv_hist");
        unv.setEmail("unv_hist@example.com");
        unv.setPassword("UnvPass123!");
        unv.setConfirmPassword("UnvPass123!");
        userService.registerUser(unv);
        User unvUser = userRepository.findByUsername("unv_hist").orElseThrow();
        String verifyTok = authTokenService.issue(unvUser, AuthToken.Type.VERIFY_EMAIL);

        mockMvc.perform(formLogin("/api/auth/login").user("unv_hist").password("UnvPass123!"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

        mockMvc.perform(post("/api/auth/verify-email").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + verifyTok + "\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(formLogin("/api/auth/login").user("unv_hist").password("UnvPass123!"))
                .andExpect(status().isOk());

        // 19: Password recovery remains functional
        mail.sent.clear();
        mockMvc.perform(post("/api/auth/forgot-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"legacy_hist@example.com\"}"))
                .andExpect(status().isAccepted());
        String resetTok = tokenFromLastMail(1);
        mockMvc.perform(post("/api/auth/reset-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + resetTok + "\",\"newPassword\":\"Recovered123!\",\"confirmPassword\":\"Recovered123!\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(formLogin("/api/auth/login").user("legacy_hist").password("Recovered123!"))
                .andExpect(status().isOk());
    }
}
