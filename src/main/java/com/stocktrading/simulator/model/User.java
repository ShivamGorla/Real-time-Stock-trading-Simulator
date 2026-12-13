package com.stocktrading.simulator.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotBlank
    @Size(max = 100)
    @Column(nullable = false, length = 100)
    private String name;

    @NotBlank
    @Size(min = 3, max = 50)
    @Column(nullable = false, unique = true, length = 50)
    private String username;

    @NotBlank
    @Email
    @Column(nullable = false, unique = true)
    private String email;

    @NotBlank
    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** Six-digit public identifier (100000-999999). Nullable only so legacy rows can be backfilled; unique at DB level. */
    @Column(name = "public_user_id", unique = true)
    private Integer publicUserId;

    /** null = legacy account created before verification existed (treated as verified). */
    @Column(name = "email_verified")
    private Boolean emailVerified;

    /** Monotonic credential version incremented atomically on every password change or reset. */
    @Column(name = "credential_version", nullable = false)
    private Long credentialVersion = 0L;

    protected User() {}

    public User(String name, String username, String email, String passwordHash) {
        this.name = name;
        this.username = username;
        this.email = email;
        this.passwordHash = passwordHash;
    }

    @PrePersist
    private void onCreate() {
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public Integer getPublicUserId() { return publicUserId; }
    public void setPublicUserId(Integer publicUserId) { this.publicUserId = publicUserId; }
    public Boolean getEmailVerified() { return emailVerified; }
    public void setEmailVerified(Boolean emailVerified) { this.emailVerified = emailVerified; }
    public Long getCredentialVersion() { return credentialVersion; }
    public void setCredentialVersion(Long credentialVersion) { this.credentialVersion = credentialVersion; }
    public void incrementCredentialVersion() {
        this.credentialVersion = (this.credentialVersion == null ? 0L : this.credentialVersion) + 1L;
    }

    /** Legacy accounts (null) count as verified. */
    public boolean isEmailVerifiedOrLegacy() { return !Boolean.FALSE.equals(emailVerified); }
}
