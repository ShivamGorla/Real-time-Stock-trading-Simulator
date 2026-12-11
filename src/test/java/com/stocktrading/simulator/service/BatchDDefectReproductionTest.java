package com.stocktrading.simulator.service;

import com.stocktrading.simulator.dto.ChangePasswordRequest;
import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.model.AuthToken;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Baseline reproduction of SEC-001, SEC-003, SEC-004, SEC-005, and SEC-006 prior to Batch D fixes.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "demo"})
class BatchDDefectReproductionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserService userService;
    @Autowired private ProfileService profileService;
    @Autowired private AuthTokenService authTokenService;
    @Autowired private UserRepository userRepository;

    @Test
    void sec001_passwordChangeRevokesOutstandingResetTokens() {
        RegisterRequest req = new RegisterRequest();
        req.setName("Sec1 User");
        req.setUsername("sec1_" + System.nanoTime());
        req.setEmail("sec1_" + System.nanoTime() + "@example.com");
        req.setPassword("Password123!");
        req.setConfirmPassword("Password123!");
        userService.registerUser(req);

        User u = userRepository.findByUsername(req.getUsername()).orElseThrow();
        String resetToken = authTokenService.issue(u, AuthToken.Type.RESET_PASSWORD);

        profileService.changePassword(u.getUsername(), new ChangePasswordRequest("Password123!", "NewPassword123!", "NewPassword123!"));

        assertThrows(IllegalArgumentException.class, () ->
                authTokenService.consume(resetToken, AuthToken.Type.RESET_PASSWORD),
                "SEC-001: outstanding reset token must be invalidated after password change");
    }

    @Test
    void sec003_getVerifyEmailMustNotVerifyAccount() throws Exception {
        RegisterRequest req = new RegisterRequest();
        req.setName("Sec3 User");
        req.setUsername("sec3_" + System.nanoTime());
        req.setEmail("sec3_" + System.nanoTime() + "@example.com");
        req.setPassword("Password123!");
        req.setConfirmPassword("Password123!");
        userService.registerUser(req);

        User u = userRepository.findByUsername(req.getUsername()).orElseThrow();
        String token = authTokenService.issue(u, AuthToken.Type.VERIFY_EMAIL);

        mockMvc.perform(get("/api/auth/verify-email").param("token", token))
                .andExpect(status().is4xxClientError());
        assertFalse(Boolean.TRUE.equals(userRepository.findById(u.getId()).orElseThrow().getEmailVerified()),
                "SEC-003: GET /api/auth/verify-email must not verify account");
    }

    @Test
    void sec004_duplicateEmailRegistrationMustNotDiscloseExistence() throws Exception {
        String email = "sec4_" + System.nanoTime() + "@example.com";
        RegisterRequest req1 = new RegisterRequest();
        req1.setName("Sec4 One");
        req1.setUsername("sec4a_" + System.nanoTime());
        req1.setEmail(email);
        req1.setPassword("Password123!");
        req1.setConfirmPassword("Password123!");
        userService.registerUser(req1);

        String body = """
                {"name":"Sec4 Two","username":"sec4b_%d","email":"%s","password":"Password123!","confirmPassword":"Password123!"}
                """.formatted(System.nanoTime(), email);
        mockMvc.perform(post("/api/auth/register").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    @Test
    void sec005_whitespaceUsernameAndMixedCaseEmailAreNormalized() {
        String base = "sec5_" + System.nanoTime();
        RegisterRequest req = new RegisterRequest();
        req.setName("  Sec5 User  ");
        req.setUsername("  " + base + "  ");
        req.setEmail("  " + base.toUpperCase() + "@Example.COM  ");
        req.setPassword("Password123!");
        req.setConfirmPassword("Password123!");
        var resp = userService.registerUser(req);

        assertEquals(base, resp.getUsername(), "SEC-005: username must be trimmed");
        assertEquals(base + "@example.com", resp.getEmail(), "SEC-005: email must be trimmed and lowercased");
    }

    @Test
    void sec006_csrfFailureOnLoginReturnsStructuredCsrfCode() throws Exception {
        mockMvc.perform(post("/api/auth/login").param("username", "nobody").param("password", "wrong").with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    }
}
