package com.stocktrading.simulator.model;

import com.stocktrading.simulator.exception.InsufficientBalanceException;
import jakarta.persistence.*;
import org.hibernate.annotations.Check;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

@Entity
@Table(name = "wallets", uniqueConstraints = {
    @UniqueConstraint(name = "uq_wallets_user_id", columnNames = "user_id")
})
@Check(constraints = "balance >= 0")
public class Wallet {

    /** MySQL DECIMAL(15,2) maximum; shared by persistence and read-only trade previews. */
    public static final BigDecimal MAX_BALANCE = new BigDecimal("9999999999999.99");
    public static final BigDecimal MIN_MUTATION_AMOUNT = new BigDecimal("0.01");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false, unique = true)
    private User user;

    @Column(name = "balance", nullable = false, precision = 15, scale = 2)
    private BigDecimal balance;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected Wallet() {}

    public Wallet(User user, BigDecimal balance, String currency) {
        if (user == null) {
            throw new IllegalArgumentException("User cannot be null");
        }
        if (balance == null) {
            throw new IllegalArgumentException("Balance cannot be null");
        }
        BigDecimal normalizedBalance = balance.setScale(2, RoundingMode.HALF_UP);
        if (normalizedBalance.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Initial balance cannot be negative");
        }
        if (normalizedBalance.compareTo(MAX_BALANCE) > 0) {
            throw new IllegalArgumentException("Initial balance exceeds maximum supported balance: " + MAX_BALANCE);
        }
        this.user = user;
        this.balance = normalizedBalance;
        this.currency = (currency != null && !currency.isBlank()) ? currency : "INR";
    }

    public void debit(BigDecimal amount) {
        if (amount == null) {
            throw new IllegalArgumentException("Debit amount must be positive");
        }
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_UP);
        if (normalized.compareTo(MIN_MUTATION_AMOUNT) < 0) {
            throw new IllegalArgumentException("Debit amount must be positive");
        }
        if (this.balance.compareTo(normalized) < 0) {
            throw new InsufficientBalanceException(
                "Insufficient balance: current balance is " + this.balance + " " + this.currency +
                ", required " + normalized + " " + this.currency
            );
        }
        this.balance = this.balance.subtract(normalized).setScale(2, RoundingMode.HALF_UP);
    }

    public void credit(BigDecimal amount) {
        if (amount == null) {
            throw new IllegalArgumentException("Credit amount must be positive");
        }
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_UP);
        if (normalized.compareTo(MIN_MUTATION_AMOUNT) < 0) {
            throw new IllegalArgumentException("Credit amount must be positive");
        }
        BigDecimal resultingBalance = this.balance.add(normalized).setScale(2, RoundingMode.HALF_UP);
        if (resultingBalance.compareTo(MAX_BALANCE) > 0) {
            throw new IllegalStateException(
                "Credit of " + normalized + " would cause wallet balance to exceed maximum allowed limit of " + MAX_BALANCE
            );
        }
        this.balance = resultingBalance;
    }

    @PrePersist
    private void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    private void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public User getUser() { return user; }
    public BigDecimal getBalance() { return balance; }
    public void setBalance(BigDecimal balance) {
        if (balance == null) {
            throw new IllegalArgumentException("Balance cannot be null");
        }
        BigDecimal normalized = balance.setScale(2, RoundingMode.HALF_UP);
        if (normalized.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Balance cannot be negative");
        }
        if (normalized.compareTo(MAX_BALANCE) > 0) {
            throw new IllegalArgumentException("Balance exceeds maximum supported balance: " + MAX_BALANCE);
        }
        this.balance = normalized;
    }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public Long getVersion() { return version; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
