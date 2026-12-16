package com.stocktrading.simulator.controller;

import com.stocktrading.simulator.dto.CompleteRegistrationRequest;
import com.stocktrading.simulator.dto.InitiateRegistrationRequest;
import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.dto.RegistrationAckResponse;
import com.stocktrading.simulator.dto.VerifyEmailRequest;
import com.stocktrading.simulator.service.PendingRegistrationService;
import com.stocktrading.simulator.service.UserService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserService userService;
    private final PendingRegistrationService pendingRegistrationService;
    private final boolean emailVerificationRequired;

    public AuthController(UserService userService,
                          PendingRegistrationService pendingRegistrationService,
                          @Value("${app.auth.email-verification-required:false}") boolean emailVerificationRequired) {
        this.userService = userService;
        this.pendingRegistrationService = pendingRegistrationService;
        this.emailVerificationRequired = emailVerificationRequired;
    }

    @GetMapping("/registration-mode")
    public Map<String, Boolean> registrationMode() {
        return Map.of("emailVerificationRequired", emailVerificationRequired);
    }

    @PostMapping("/register")
    public ResponseEntity<RegistrationAckResponse> register(@Valid @RequestBody RegisterRequest request) {
        if (emailVerificationRequired) {
            // Never reserve username or preconfigure password before mailbox ownership is proven
            pendingRegistrationService.initiate(request.getEmail());
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(RegistrationAckResponse.accepted());
        }
        userService.registerUser(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(RegistrationAckResponse.accepted());
    }

    @PostMapping("/register/initiate")
    public ResponseEntity<RegistrationAckResponse> initiate(@Valid @RequestBody InitiateRegistrationRequest request) {
        pendingRegistrationService.initiate(request.email());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(RegistrationAckResponse.accepted());
    }

    @PostMapping("/register/confirm-email")
    public ResponseEntity<Map<String, Object>> confirmEmail(@Valid @RequestBody VerifyEmailRequest request) {
        String verifiedEmail = pendingRegistrationService.confirmMailbox(request.token());
        return ResponseEntity.ok(Map.of("verified", true, "email", verifiedEmail));
    }

    @PostMapping("/register/complete")
    public ResponseEntity<RegistrationAckResponse> complete(@Valid @RequestBody CompleteRegistrationRequest request) {
        pendingRegistrationService.completeRegistration(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(RegistrationAckResponse.accepted());
    }
}
