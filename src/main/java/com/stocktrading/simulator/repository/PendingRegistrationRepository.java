package com.stocktrading.simulator.repository;

import com.stocktrading.simulator.model.PendingRegistration;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface PendingRegistrationRepository extends JpaRepository<PendingRegistration, Long> {

    Optional<PendingRegistration> findByTokenHash(String tokenHash);

    boolean existsByEmailAndCreatedAtAfter(String email, Instant since);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PendingRegistration p SET p.expiresAt = :now "
            + "WHERE p.email = :email AND p.consumedAt IS NULL AND p.expiresAt > :now")
    int invalidateOutstandingForEmail(@Param("email") String email, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PendingRegistration p SET p.verifiedAt = :now "
            + "WHERE p.tokenHash = :hash AND p.consumedAt IS NULL AND p.expiresAt > :now AND p.verifiedAt IS NULL")
    int markVerifiedIfValid(@Param("hash") String hash, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PendingRegistration p SET p.consumedAt = :now "
            + "WHERE p.tokenHash = :hash AND p.verifiedAt IS NOT NULL AND p.consumedAt IS NULL AND p.expiresAt > :now")
    int consumeIfVerifiedAndValid(@Param("hash") String hash, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM PendingRegistration p WHERE p.expiresAt < :cutoff OR (p.consumedAt IS NOT NULL AND p.consumedAt < :cutoff)")
    int deleteExpiredOrConsumedBefore(@Param("cutoff") Instant cutoff);
}
