package com.stocktrading.simulator.service;

import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;

/**
 * Immutable server-side authenticated principal capturing the exact {@code credential_version}
 * alongside the password hash loaded during authentication.
 */
public final class StockSimUserPrincipal implements UserDetails, CredentialsContainer {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Long userId;
    private final String username;
    private String password;
    private final Long credentialVersion;

    public StockSimUserPrincipal(Long userId, String username, String password, Long credentialVersion) {
        this.userId = userId;
        this.username = username;
        this.password = password;
        this.credentialVersion = credentialVersion;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getCredentialVersion() {
        return credentialVersion;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return Collections.emptyList();
    }

    @Override
    public String getPassword() {
        return password;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public void eraseCredentials() {
        this.password = null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof StockSimUserPrincipal that)) return false;
        if (userId != null && that.userId != null) {
            return Objects.equals(userId, that.userId);
        }
        return Objects.equals(username, that.username);
    }

    @Override
    public int hashCode() {
        return userId != null ? Objects.hashCode(userId) : Objects.hashCode(username);
    }

    @Override
    public String toString() {
        return "StockSimUserPrincipal[userId=" + userId + ", username=" + username + "]";
    }
}
