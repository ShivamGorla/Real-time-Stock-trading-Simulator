package com.stocktrading.simulator.service;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Expires all active Spring Security {@link SessionInformation} entries for a user
 * after credential updates commit, ensuring all concurrent sessions are invalidated.
 */
@Service
public class SessionRevocationService {

    private final SessionRegistry sessionRegistry;

    public SessionRevocationService(SessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
    }

    public void revokeAfterCommit(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        String target = IdentityNormalizer.normalizeUsername(username);
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    revokeAllSessionsForUser(target);
                }
            });
        } else {
            revokeAllSessionsForUser(target);
        }
    }

    public void revokeAllSessionsForUser(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        for (Object principal : sessionRegistry.getAllPrincipals()) {
            String principalName = (principal instanceof UserDetails ud) ? ud.getUsername() : principal.toString();
            if (username.equals(principalName)) {
                for (SessionInformation info : sessionRegistry.getAllSessions(principal, false)) {
                    info.expireNow();
                }
            }
        }
    }
}
