package com.stocktrading.simulator.controller;

import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.model.AuthToken;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.repository.*;
import com.stocktrading.simulator.service.AuthTokenService;
import com.stocktrading.simulator.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.auth.email-verification-required=true")
@AutoConfigureMockMvc
class EmailVerificationRequiredTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserService userService;
    @Autowired private AuthTokenService authTokenService;
    @Autowired private UserRepository userRepository;
    @Autowired private AuthTokenRepository authTokenRepository;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private HoldingRepository holdingRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private TradeRepository tradeRepository;

    @BeforeEach
    @AfterEach
    void cleanup() {
        tradeRepository.deleteAll();
        orderRepository.deleteAll();
        holdingRepository.deleteAll();
        paymentTransactionRepository.deleteAll();
        authTokenRepository.deleteAll();
        walletTransactionRepository.deleteAll();
        walletRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void unverifiedLoginDistinguishesWrongPasswordFromUnverifiedEmail() throws Exception {
        RegisterRequest req = new RegisterRequest();
        req.setName("Unverified User");
        req.setUsername("unvuser");
        req.setEmail("unvuser@example.com");
        req.setPassword("password123");
        req.setConfirmPassword("password123");
        userService.registerUser(req);

        User user = userRepository.findByUsername("unvuser").orElseThrow();
        String token = authTokenService.issue(user, AuthToken.Type.VERIFY_EMAIL);

        mockMvc.perform(formLogin("/api/auth/login").user("unvuser").password("WrongPass123!"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        mockMvc.perform(formLogin("/api/auth/login").user("unvuser").password("password123"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

        mockMvc.perform(post("/api/auth/verify-email").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}"))
            .andExpect(status().isOk());

        mockMvc.perform(formLogin("/api/auth/login").user("unvuser").password("password123"))
            .andExpect(status().isOk());
    }
}
