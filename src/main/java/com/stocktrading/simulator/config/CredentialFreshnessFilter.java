package com.stocktrading.simulator.config;

import com.stocktrading.simulator.repository.UserRepository;
import com.stocktrading.simulator.service.StockSimUserPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Objects;

/**
 * Validates that an authenticated session's captured {@code credential_version} still matches
 * the persisted database version before protected handlers authorize access.
 *
 * <p>Protects all subsequent requests on stale or concurrent-login sessions; does not
 * mid-thread-cancel an already-authorized request currently executing.
 */
@Component
public class CredentialFreshnessFilter extends OncePerRequestFilter {

    private final UserRepository userRepository;
    private final SessionRegistry sessionRegistry;

    public CredentialFreshnessFilter(UserRepository userRepository, SessionRegistry sessionRegistry) {
        this.userRepository = userRepository;
        this.sessionRegistry = sessionRegistry;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) {
            HttpSession session = request.getSession(false);
            Object principal = auth.getPrincipal();
            if (!isAllowedTestMockPrincipal(auth) && (!(principal instanceof StockSimUserPrincipal p) || !isFresh(p))) {
                rejectStaleSession(request, response, session);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    protected boolean isAllowedTestMockPrincipal(Authentication auth) {
        return false;
    }

    private boolean isFresh(StockSimUserPrincipal principal) {
        if (principal.getUserId() == null || principal.getCredentialVersion() == null) {
            return false;
        }
        try {
            Long currentVersion = userRepository.findCredentialVersionById(principal.getUserId()).orElse(null);
            return currentVersion != null && Objects.equals(currentVersion, principal.getCredentialVersion());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void rejectStaleSession(HttpServletRequest request,
                                    HttpServletResponse response,
                                    HttpSession session) throws IOException {
        if (session != null) {
            sessionRegistry.removeSessionInformation(session.getId());
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType("application/json");
        response.getWriter().write(
                "{\"code\":\"SESSION_EXPIRED\",\"error\":\"Your session is no longer valid. Please sign in again.\"}"
        );
    }
}
