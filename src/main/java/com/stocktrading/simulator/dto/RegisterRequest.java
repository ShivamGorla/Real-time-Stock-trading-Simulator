package com.stocktrading.simulator.dto;

import com.stocktrading.simulator.service.IdentityNormalizer;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class RegisterRequest {

    @NotBlank(message = "Name is required")
    @Size(max = 100)
    private String name;

    @NotBlank(message = "Username is required")
    @Size(min = 3, max = 50)
    private String username;

    @NotBlank(message = "Email is required")
    @Email(message = "Valid email is required")
    private String email;

    @NotBlank(message = "Password is required")
    @Size(min = 8, message = "Password must be at least 8 characters")
    private String password;

    @NotBlank(message = "Confirm password is required")
    private String confirmPassword;

    public String getName() { return name; }
    public void setName(String name) { this.name = IdentityNormalizer.normalizeDisplayName(name); }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = IdentityNormalizer.normalizeUsername(username); }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = IdentityNormalizer.normalizeEmail(email); }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getConfirmPassword() { return confirmPassword; }
    public void setConfirmPassword(String confirmPassword) { this.confirmPassword = confirmPassword; }
}
