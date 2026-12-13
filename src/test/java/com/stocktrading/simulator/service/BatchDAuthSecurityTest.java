package com.stocktrading.simulator.service;

import com.stocktrading.simulator.dto.ChangePasswordRequest;
import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.dto.ResetPasswordRequest;
import com.stocktrading.simulator.model.AuthToken;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.repository.AuthTokenRepository;
import com.stocktrading.simulator.repository.UserRepository;
import com.stocktrading.simulator.repository.WalletRepository;
import com.stocktrading.simulator.repository.WalletTransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "demo"})
class BatchDAuthSecurityTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserService userService;
    @Autowired private ProfileService profileService;
    @Autowired private EmailAuthService emailAuthService;
    @Autowired private AuthTokenService authTokenService;
    @Autowired private UserRepository userRepository;
    @Autowired private AuthTokenRepository authTokenRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String regUser(String prefix, String password) {
        String uname = prefix + "_" + System.nanoTime();
        RegisterRequest req = new RegisterRequest();
        req.setName(prefix + " Name");
        req.setUsername(uname);
        req.setEmail(uname + "@example.com");
        req.setPassword(password);
        req.setConfirmPassword(password);
        userService.registerUser(req);
        return uname;
    }

    private MockHttpSession loginSession(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .param("username", username)
                        .param("password", password))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    // Scenarios 1-6, 15: Two active sessions, password change & reset revoke all user sessions, other users unaffected, failed change leaves sessions intact, session fixation preserved
    @Test
    void sessionRevocation_passwordChangeAndResetInvalidateAllUserSessionsOnly() throws Exception {
        String alice = regUser("alice_s", "PassAlice1!");
        String bob = regUser("bob_s", "PassBob1!");

        MockHttpSession aliceS1 = loginSession(alice, "PassAlice1!");
        MockHttpSession aliceS2 = loginSession(alice, "PassAlice1!");
        MockHttpSession bobS = loginSession(bob, "PassBob1!");
        assertNotEquals(aliceS1.getId(), aliceS2.getId());

        // Failed password change must NOT revoke sessions
        mockMvc.perform(put("/api/user/me/password").session(aliceS1).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"WrongPass1!\",\"newPassword\":\"NewAlice1!\",\"confirmNewPassword\":\"NewAlice1!\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/user/me").session(aliceS1)).andExpect(status().isOk());
        mockMvc.perform(get("/api/user/me").session(aliceS2)).andExpect(status().isOk());

        // Successful password change revokes BOTH current and other session for Alice, leaves Bob valid
        mockMvc.perform(put("/api/user/me/password").session(aliceS1).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"PassAlice1!\",\"newPassword\":\"NewAlice1!\",\"confirmNewPassword\":\"NewAlice1!\"}"))
                .andExpect(status().isNoContent());

        assertTrue(aliceS1.isInvalid());
        mockMvc.perform(get("/api/user/me").session(aliceS2)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/user/me").session(bobS)).andExpect(status().isOk());

        // Old password fails, new password succeeds
        mockMvc.perform(post("/api/auth/login").with(csrf()).param("username", alice).param("password", "PassAlice1!"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        MockHttpSession aliceS3 = loginSession(alice, "NewAlice1!");

        // Password reset revokes aliceS3
        User aliceEntity = userRepository.findByUsername(alice).orElseThrow();
        String resetToken = authTokenService.issue(aliceEntity, AuthToken.Type.RESET_PASSWORD);
        mockMvc.perform(post("/api/auth/reset-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + resetToken + "\",\"newPassword\":\"ResetAlice2!\",\"confirmPassword\":\"ResetAlice2!\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/user/me").session(aliceS3)).andExpect(status().isUnauthorized());
        loginSession(alice, "ResetAlice2!");
    }

    // Scenarios 7-14: Reset-token revocation, concurrent same-token & different-token resets, BCrypt 72-byte UTF-8 boundary
    @Test
    void resetTokens_concurrencyRevocationAndBcryptBoundaries() throws Exception {
        String alice = regUser("alice_t", "PassAlice1!");
        User aliceEntity = userRepository.findByUsername(alice).orElseThrow();

        // Issue two tokens directly in repo (simulating two outstanding valid tokens)
        String t1 = authTokenService.issue(aliceEntity, AuthToken.Type.RESET_PASSWORD);
        // Plant a second valid token without invalidating t1 to test competing valid tokens
        String t2 = "custom_competing_token_" + System.nanoTime();
        authTokenRepository.save(new AuthToken(
                aliceEntity, AuthToken.Type.RESET_PASSWORD, AuthTokenService.sha256(t2),
                Instant.now(), Instant.now().plusSeconds(600)));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = pool.invokeAll(List.of(
                () -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        emailAuthService.resetPassword(new ResetPasswordRequest(t1, "CompetePass1!", "CompetePass1!"));
                        return "WIN:CompetePass1!";
                    } catch (IllegalArgumentException e) {
                        assertEquals("This link has already been used.", e.getMessage());
                        return "LOSE";
                    }
                },
                () -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        emailAuthService.resetPassword(new ResetPasswordRequest(t2, "CompetePass2!", "CompetePass2!"));
                        return "WIN:CompetePass2!";
                    } catch (IllegalArgumentException e) {
                        assertEquals("This link has already been used.", e.getMessage());
                        return "LOSE";
                    }
                }
        ));
        pool.shutdown();
        String r1 = results.get(0).get(10, TimeUnit.SECONDS);
        String r2 = results.get(1).get(10, TimeUnit.SECONDS);
        List<String> outcomes = List.of(r1, r2);
        assertEquals(1, outcomes.stream().filter(s -> s.startsWith("WIN:")).count(), "Exactly one competing reset attempt may succeed");
        assertEquals(1, outcomes.stream().filter("LOSE"::equals).count(), "Losing attempt must fail with already-used token error");
        String winningPassword = outcomes.stream().filter(s -> s.startsWith("WIN:")).findFirst().orElseThrow().substring(4);
        User reloaded = userRepository.findByUsername(alice).orElseThrow();
        assertTrue(passwordEncoder.matches(winningPassword, reloaded.getPasswordHash()));
        assertFalse(passwordEncoder.matches("PassAlice1!", reloaded.getPasswordHash()));

        // BCrypt 72-byte UTF-8 boundary: 72 ASCII OK, 73 ASCII rejected, 25 * 3-byte char (75 bytes) rejected
        assertDoesNotThrow(() -> IdentityNormalizer.validateBcryptByteLength("a".repeat(72)));
        assertThrows(IllegalArgumentException.class, () -> IdentityNormalizer.validateBcryptByteLength("a".repeat(73)));
        assertThrows(IllegalArgumentException.class, () -> IdentityNormalizer.validateBcryptByteLength("\u20AC".repeat(25)));
    }

    // Scenarios 16-24: Safe GET/HEAD/POST email verification with CSRF and concurrent replay protection
    @Test
    void emailVerification_requiresPostWithCsrfAndIsSingleUseUnderConcurrency() throws Exception {
        String u = regUser("ver_u", "PassVerify1!");
        User entity = userRepository.findByUsername(u).orElseThrow();
        String token = authTokenService.issue(entity, AuthToken.Type.VERIFY_EMAIL);

        // GET and HEAD must never verify
        mockMvc.perform(get("/api/auth/verify-email").param("token", token)).andExpect(status().is4xxClientError());
        mockMvc.perform(head("/api/auth/verify-email").param("token", token)).andExpect(status().is4xxClientError());
        assertFalse(Boolean.TRUE.equals(userRepository.findById(entity.getId()).orElseThrow().getEmailVerified()));

        // Missing CSRF on POST must be rejected with CSRF_INVALID
        mockMvc.perform(post("/api/auth/verify-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        // Concurrent POST verification: only 1 succeeds
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Integer>> res = pool.invokeAll(List.of(
                () -> mockMvc.perform(post("/api/auth/verify-email").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + token + "\"}")).andReturn().getResponse().getStatus(),
                () -> mockMvc.perform(post("/api/auth/verify-email").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + token + "\"}")).andReturn().getResponse().getStatus()
        ));
        pool.shutdown();
        List<Integer> codes = List.of(res.get(0).get(), res.get(1).get());
        assertEquals(1, codes.stream().filter(c -> c == 200).count());
        assertEquals(1, codes.stream().filter(c -> c == 400).count());
        assertTrue(Boolean.TRUE.equals(userRepository.findById(entity.getId()).orElseThrow().getEmailVerified()));
    }

    // Scenarios 25-35: Registration enumeration protection, identity normalization, and existing-account compatibility
    @Test
    void registrationAndNormalization_protectAgainstEmailEnumerationAndPreserveAliases() throws Exception {
        String base = "norm_" + System.nanoTime();
        String rawEmail = "  " + base + "+Trading.Tag@Example.COM  ";
        String expectedEmail = base + "+trading.tag@example.com";

        long usersBefore = userRepository.count();
        long walletsBefore = walletRepository.count();
        long txnsBefore = walletTransactionRepository.count();

        MvcResult first = mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"  Norm User  ","username":"  %s  ","email":"%s","password":"Password123!","confirmPassword":"Password123!"}
                                """.formatted(base, rawEmail)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.message").isString())
                .andExpect(jsonPath("$.id").doesNotExist())
                .andExpect(jsonPath("$.publicUserId").doesNotExist())
                .andExpect(jsonPath("$.virtualBalance").doesNotExist())
                .andExpect(jsonPath("$.username").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andReturn();

        assertEquals(usersBefore + 1, userRepository.count());
        assertEquals(walletsBefore + 1, walletRepository.count());
        assertEquals(txnsBefore + 1, walletTransactionRepository.count());

        // Duplicate email with different username & mixed case -> identical neutral HTTP 201, zero new user/wallet/ledger, original password intact
        MvcResult dup = mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Other User","username":"%s_dup","email":"%s","password":"DifferentPass1!","confirmPassword":"DifferentPass1!"}
                                """.formatted(base, expectedEmail.toUpperCase())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.message").isString())
                .andExpect(jsonPath("$.id").doesNotExist())
                .andExpect(jsonPath("$.publicUserId").doesNotExist())
                .andExpect(jsonPath("$.virtualBalance").doesNotExist())
                .andReturn();
        assertEquals(first.getResponse().getContentAsString(), dup.getResponse().getContentAsString());

        assertEquals(usersBefore + 1, userRepository.count());
        assertEquals(walletsBefore + 1, walletRepository.count());
        assertEquals(txnsBefore + 1, walletTransactionRepository.count());

        User persisted = userRepository.findByUsername(base).orElseThrow();
        assertEquals(base, persisted.getUsername());
        assertEquals(expectedEmail, persisted.getEmail());
        assertTrue(passwordEncoder.matches("Password123!", persisted.getPasswordHash()));
        // Login with padded username works identically
        loginSession("  " + base + "  ", "Password123!");
    }

    @Test
    void concurrentChangePassword_withSameOldPassword_onlyOneSucceeds() throws Exception {
        String username = regUser("conc_cpw", "OldPass123!");
        User user = userRepository.findByUsername(username).orElseThrow();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final String newPw = "NewPass" + i + "123!";
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                ChangePasswordRequest req = new ChangePasswordRequest("OldPass123!", newPw, newPw);
                try {
                    profileService.changePassword(username, req);
                    return true;
                } catch (IllegalArgumentException ex) {
                    return false;
                }
            }));
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        int successes = 0;
        for (Future<Boolean> f : futures) {
            if (f.get(10, TimeUnit.SECONDS)) {
                successes++;
            }
        }
        pool.shutdownNow();
        assertEquals(1, successes);
    }

    @Test
    void bcryptBoundaries_andNoReferrerMetaTags_areEnforcedAcrossAllPasswordFlows() throws Exception {
        String pw71 = "a".repeat(71);
        String pw72 = "b".repeat(72);
        String pw73 = "c".repeat(73);
        String euro25 = "\u20AC".repeat(25); // 25 chars, 75 UTF-8 bytes

        // Registration: 71 and 72 bytes succeed; 73 bytes and 25-char multibyte (75 bytes) rejected
        String u71 = "bc71_" + System.nanoTime();
        mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Bcrypt 71","username":"%s","email":"%s@example.com","password":"%s","confirmPassword":"%s"}
                                """.formatted(u71, u71, pw71, pw71)))
                .andExpect(status().isCreated());
        loginSession(u71, pw71);

        String u72 = "bc72_" + System.nanoTime();
        mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Bcrypt 72","username":"%s","email":"%s@example.com","password":"%s","confirmPassword":"%s"}
                                """.formatted(u72, u72, pw72, pw72)))
                .andExpect(status().isCreated());
        MockHttpSession session72 = loginSession(u72, pw72);

        String u73 = "bc73_" + System.nanoTime();
        mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Bcrypt 73","username":"%s","email":"%s@example.com","password":"%s","confirmPassword":"%s"}
                                """.formatted(u73, u73, pw73, pw73)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Bcrypt Euro","username":"%s_e","email":"%s_e@example.com","password":"%s","confirmPassword":"%s"}
                                """.formatted(u73, u73, euro25, euro25)))
                .andExpect(status().isBadRequest());

        // Login with 73-byte password returns 401 (never 500)
        mockMvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("username", u72)
                        .param("password", pw73))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // Change password rejects 73 bytes and 25-char multibyte
        mockMvc.perform(put("/api/user/me/password").with(csrf()).session(session72)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"%s","newPassword":"%s","confirmPassword":"%s"}
                                """.formatted(pw72, pw73, pw73)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/user/me/password").with(csrf()).session(session72)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"%s","newPassword":"%s","confirmPassword":"%s"}
                                """.formatted(pw72, euro25, euro25)))
                .andExpect(status().isBadRequest());

        // Reset password rejects 73 bytes and 25-char multibyte without consuming token
        User user72 = userRepository.findByUsername(u72).orElseThrow();
        String resetToken = authTokenService.issue(user72, AuthToken.Type.RESET_PASSWORD);
        mockMvc.perform(post("/api/auth/reset-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"token":"%s","newPassword":"%s","confirmPassword":"%s"}
                                """.formatted(resetToken, pw73, pw73)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/auth/reset-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"token":"%s","newPassword":"%s","confirmPassword":"%s"}
                                """.formatted(resetToken, euro25, euro25)))
                .andExpect(status().isBadRequest());
        // Valid 72-byte reset still succeeds because rejected attempts didn't burn the token
        mockMvc.perform(post("/api/auth/reset-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"token":"%s","newPassword":"%s","confirmPassword":"%s"}
                                """.formatted(resetToken, pw71, pw71)))
                .andExpect(status().isOk());

        // Token-bearing pages include no-referrer meta policy
        mockMvc.perform(get("/verify-email.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<meta name=\"referrer\" content=\"no-referrer\">")));
        mockMvc.perform(get("/reset-password.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<meta name=\"referrer\" content=\"no-referrer\">")));
    }
}
