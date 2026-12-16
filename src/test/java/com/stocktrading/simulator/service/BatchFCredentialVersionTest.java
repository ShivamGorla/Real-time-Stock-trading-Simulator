package com.stocktrading.simulator.service;

import com.stocktrading.simulator.config.CredentialFreshnessFilter;
import com.stocktrading.simulator.dto.ChangePasswordRequest;
import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.dto.ResetPasswordRequest;
import com.stocktrading.simulator.model.AuthToken;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.repository.AuthTokenRepository;
import com.stocktrading.simulator.repository.UserRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "demo"})
class BatchFCredentialVersionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserService userService;
    @Autowired private ProfileService profileService;
    @Autowired private EmailAuthService emailAuthService;
    @Autowired private AuthTokenService authTokenService;
    @Autowired private UserRepository userRepository;
    @Autowired private AuthTokenRepository authTokenRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private SessionRegistry sessionRegistry;
    @Autowired private PlatformTransactionManager transactionManager;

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
        MvcResult res = mockMvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("username", username)
                        .param("password", password))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    @Test
    void credentialVersion_lifecycleAcrossChangeResetFailuresAndRollback() throws Exception {
        String alice = regUser("cv_alice", "PassOne123!");
        String bob = regUser("cv_bob", "PassBob123!");

        User aliceEntity = userRepository.findByUsername(alice).orElseThrow();
        assertEquals(0L, aliceEntity.getCredentialVersion());

        MockHttpSession aliceSession = loginSession(alice, "PassOne123!");
        MockHttpSession bobSession = loginSession(bob, "PassBob123!");

        SecurityContext sc = (SecurityContext) aliceSession.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertNotNull(sc);
        StockSimUserPrincipal principal = assertInstanceOf(StockSimUserPrincipal.class, sc.getAuthentication().getPrincipal());
        assertNull(principal.getPassword(), "Password hash must be erased after authentication");
        assertEquals(0L, principal.getCredentialVersion(), "Credential version must be retained after eraseCredentials");
        assertEquals(userRepository.findByUsername(alice).orElseThrow().getId(), principal.getUserId());

        mockMvc.perform(get("/api/user/me").session(aliceSession)).andExpect(status().isOk());

        // Failed password change preserves version = 0
        mockMvc.perform(put("/api/user/me/password").with(csrf()).session(aliceSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"WrongPass!\",\"newPassword\":\"PassTwo123!\",\"confirmNewPassword\":\"PassTwo123!\"}"))
                .andExpect(status().isBadRequest());
        assertEquals(0L, userRepository.findByUsername(alice).orElseThrow().getCredentialVersion());

        // Successful password change increments version -> 1, invalidates session
        mockMvc.perform(put("/api/user/me/password").with(csrf()).session(aliceSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"PassOne123!\",\"newPassword\":\"PassTwo123!\",\"confirmNewPassword\":\"PassTwo123!\"}"))
                .andExpect(status().isNoContent());
        assertEquals(1L, userRepository.findByUsername(alice).orElseThrow().getCredentialVersion());

        // Unrelated user unaffected
        mockMvc.perform(get("/api/user/me").session(bobSession)).andExpect(status().isOk());

        // Issue reset token; failed reset preserves version = 1
        String resetToken = authTokenService.issue(userRepository.findByUsername(alice).orElseThrow(), AuthToken.Type.RESET_PASSWORD);
        mockMvc.perform(post("/api/auth/reset-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + resetToken + "\",\"newPassword\":\"Mismatch1!\",\"confirmPassword\":\"Mismatch2!\"}"))
                .andExpect(status().isBadRequest());
        assertEquals(1L, userRepository.findByUsername(alice).orElseThrow().getCredentialVersion());

        // Successful reset increments version -> 2 and revokes token
        mockMvc.perform(post("/api/auth/reset-password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + resetToken + "\",\"newPassword\":\"PassThree123!\",\"confirmPassword\":\"PassThree123!\"}"))
                .andExpect(status().isOk());
        assertEquals(2L, userRepository.findByUsername(alice).orElseThrow().getCredentialVersion());

        // Transaction rollback preserves credentials and version = 2
        TransactionTemplate tt = new TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class, () -> tt.executeWithoutResult(status -> {
            profileService.changePassword(alice, new ChangePasswordRequest("PassThree123!", "PassFour123!", "PassFour123!"));
            throw new IllegalStateException("Simulated rollback");
        }));
        User afterRollback = userRepository.findByUsername(alice).orElseThrow();
        assertEquals(2L, afterRollback.getCredentialVersion());
        assertTrue(passwordEncoder.matches("PassThree123!", afterRollback.getPasswordHash()));

        // Old credentials fail; new credentials succeed
        mockMvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("username", alice).param("password", "PassOne123!"))
                .andExpect(status().isUnauthorized());
        MockHttpSession fresh = loginSession(alice, "PassThree123!");
        mockMvc.perform(get("/api/user/me").session(fresh)).andExpect(status().isOk());
    }

    @Test
    void staleLoginInterleaving_acrossPasswordChangeAndReset_rejectedBeforeProtectedHandler() throws Exception {
        String alice = regUser("cv_race", "OldPass123!");
        CountDownLatch authVerified = new CountDownLatch(1);
        CountDownLatch pwChanged = new CountDownLatch(1);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<MockHttpSession> staleLoginFuture = pool.submit(() -> {
            // Step 1: DaoAuthenticationProvider loads principal + verifies old password (credentialVersion = 0)
            StockSimUserPrincipal principal = (StockSimUserPrincipal) userService.loadUserByUsername(alice);
            assertTrue(passwordEncoder.matches("OldPass123!", principal.getPassword()));
            assertEquals(0L, principal.getCredentialVersion());
            principal.eraseCredentials();
            authVerified.countDown();

            // Step 2: Wait until password change commits (credentialVersion = 1) before registering session
            assertTrue(pwChanged.await(5, TimeUnit.SECONDS));
            MockHttpSession lateSession = new MockHttpSession();
            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
            lateSession.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, ctx);
            sessionRegistry.registerNewSession(lateSession.getId(), principal);
            return lateSession;
        });

        assertTrue(authVerified.await(5, TimeUnit.SECONDS));
        profileService.changePassword(alice, new ChangePasswordRequest("OldPass123!", "NewPass123!", "NewPass123!"));
        pwChanged.countDown();

        MockHttpSession staleAfterChange = staleLoginFuture.get(5, TimeUnit.SECONDS);
        mockMvc.perform(get("/api/portfolio").session(staleAfterChange))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

        // Same deterministic interleaving across password reset (credentialVersion 1 -> 2)
        CountDownLatch authVerified2 = new CountDownLatch(1);
        CountDownLatch pwReset = new CountDownLatch(1);
        User user = userRepository.findByUsername(alice).orElseThrow();
        String resetToken = authTokenService.issue(user, AuthToken.Type.RESET_PASSWORD);

        Future<MockHttpSession> staleResetFuture = pool.submit(() -> {
            StockSimUserPrincipal principal = (StockSimUserPrincipal) userService.loadUserByUsername(alice);
            assertTrue(passwordEncoder.matches("NewPass123!", principal.getPassword()));
            assertEquals(1L, principal.getCredentialVersion());
            principal.eraseCredentials();
            authVerified2.countDown();

            assertTrue(pwReset.await(5, TimeUnit.SECONDS));
            MockHttpSession lateSession = new MockHttpSession();
            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
            lateSession.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, ctx);
            sessionRegistry.registerNewSession(lateSession.getId(), principal);
            return lateSession;
        });

        assertTrue(authVerified2.await(5, TimeUnit.SECONDS));
        emailAuthService.resetPassword(new ResetPasswordRequest(resetToken, "ResetPass123!", "ResetPass123!"));
        pwReset.countDown();

        MockHttpSession staleAfterReset = staleResetFuture.get(5, TimeUnit.SECONDS);
        pool.shutdown();

        mockMvc.perform(get("/api/orders").session(staleAfterReset))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
    }

    @Test
    void missingCredentialVersion_andLookupFailure_failClosed() throws Exception {
        String alice = regUser("cv_fail", "FailPass123!");
        User user = userRepository.findByUsername(alice).orElseThrow();

        // 1. Principal with null credentialVersion fails closed
        MockHttpSession nullVerSession = new MockHttpSession();
        StockSimUserPrincipal nullVerPrincipal = new StockSimUserPrincipal(user.getId(), alice, null, null);
        SecurityContext ctx1 = SecurityContextHolder.createEmptyContext();
        ctx1.setAuthentication(new UsernamePasswordAuthenticationToken(nullVerPrincipal, null, Collections.emptyList()));
        nullVerSession.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, ctx1);
        mockMvc.perform(get("/api/user/me").session(nullVerSession))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

        // 2. Pre-deployment legacy User principal in HttpSession (credentials erased) fails closed
        MockHttpSession legacySession = new MockHttpSession();
        org.springframework.security.core.userdetails.User legacyUser =
                new org.springframework.security.core.userdetails.User(alice, "x", Collections.emptyList());
        legacyUser.eraseCredentials();
        SecurityContext ctx2 = SecurityContextHolder.createEmptyContext();
        ctx2.setAuthentication(new UsernamePasswordAuthenticationToken(legacyUser, null, Collections.emptyList()));
        legacySession.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, ctx2);
        mockMvc.perform(get("/api/user/me").session(legacySession))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

        // 3. Credential lookup failure (DB exception) fails closed without calling downstream filter chain
        UserRepository failingRepo = Mockito.mock(UserRepository.class);
        Mockito.when(failingRepo.findCredentialVersionById(user.getId()))
                .thenThrow(new DataAccessResourceFailureException("DB unavailable"));
        CredentialFreshnessFilter filter = new CredentialFreshnessFilter(failingRepo, sessionRegistry);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/user/me");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = Mockito.mock(FilterChain.class);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new StockSimUserPrincipal(user.getId(), alice, null, 0L), null, Collections.emptyList()));
        try {
            filter.doFilter(req, res, chain);
            assertEquals(401, res.getStatus());
            assertTrue(res.getContentAsString().contains("SESSION_EXPIRED"));
            Mockito.verifyNoInteractions(chain);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
