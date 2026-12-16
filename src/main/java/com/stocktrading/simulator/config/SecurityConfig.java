package com.stocktrading.simulator.config;

import com.stocktrading.simulator.service.EmailVerificationGate;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.session.HttpSessionEventPublisher;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           EmailVerificationGate verificationGate,
                                           SessionRegistry sessionRegistry,
                                           CredentialFreshnessFilter credentialFreshnessFilter) throws Exception {
        // Expose CSRF token in a cookie so client JS can read it
        CsrfTokenRequestAttributeHandler requestHandler = new CsrfTokenRequestAttributeHandler();
        requestHandler.setCsrfRequestAttributeName(null);

        http
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(requestHandler)
            )
            .authorizeHttpRequests(auth -> auth
                // Explicit static frontend pages and assets
                .requestMatchers(
                    HttpMethod.GET,
                    "/",
                    "/index.html",
                    "/login.html",
                    "/register.html",
                    "/dashboard.html",
                    "/market.html",
                    "/portfolio.html",
                    "/assistant.html",
                    "/account.html",
                    "/forgot-password.html",
                    "/reset-password.html",
                    "/verify-email.html",
                    "/complete-registration.html",
                    "/privacy.html",
                    "/terms.html",
                    "/favicon.svg",
                    "/favicon.ico",
                    "/css/**",
                    "/js/**"
                ).permitAll()
                .requestMatchers(HttpMethod.HEAD, "/verify-email.html", "/reset-password.html", "/complete-registration.html").permitAll()
                .requestMatchers("/error").permitAll()
                // Explicit public API endpoints: health check, public stock catalog (GET only), and auth flows
                .requestMatchers(HttpMethod.GET, "/api/health", "/api/stocks/**", "/api/auth/registration-mode").permitAll()
                .requestMatchers(
                    HttpMethod.POST,
                    "/api/auth/register",
                    "/api/auth/register/initiate",
                    "/api/auth/register/confirm-email",
                    "/api/auth/register/complete",
                    "/api/auth/login",
                    "/api/auth/logout",
                    "/api/auth/verify-email",
                    "/api/auth/resend-verification",
                    "/api/auth/forgot-password",
                    "/api/auth/reset-password"
                ).permitAll()
                // Protected user, financial, trading, portfolio, payment, and reporting endpoints
                .requestMatchers(
                    "/api/user/**",
                    "/api/wallet/**",
                    "/api/orders/**",
                    "/api/trades/**",
                    "/api/portfolio/**",
                    "/api/reports/**",
                    "/api/payments/**",
                    "/api/assistant/**"
                ).authenticated()
                // Secure by default: no catch-all public access for any other /api/** or unrecognized route
                .anyRequest().authenticated()
            )
            .sessionManagement(session -> session
                .sessionFixation(fixation -> fixation.changeSessionId())
                .maximumSessions(-1)
                .sessionRegistry(sessionRegistry)
                .expiredSessionStrategy(event -> {
                    HttpSession current = event.getRequest().getSession(false);
                    if (current != null) {
                        current.invalidate();
                    }
                    SecurityContextHolder.clearContext();
                    event.getResponse().setStatus(HttpStatus.UNAUTHORIZED.value());
                    event.getResponse().setContentType("application/json");
                    event.getResponse().getWriter().write(
                        "{\"code\":\"SESSION_EXPIRED\",\"error\":\"Your session is no longer valid. Please sign in again.\"}"
                    );
                })
            )
            .exceptionHandling(exc -> exc
                .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
                .accessDeniedHandler((req, res, ex) -> {
                    res.setStatus(HttpStatus.FORBIDDEN.value());
                    res.setContentType("application/json");
                    if (ex instanceof CsrfException) {
                        res.getWriter().write(
                            "{\"code\":\"CSRF_INVALID\",\"error\":\"Your security token expired or is missing. Refresh the page and try again.\"}"
                        );
                    } else {
                        res.getWriter().write("{\"code\":\"ACCESS_DENIED\",\"error\":\"Access denied.\"}");
                    }
                })
            )
            .formLogin(form -> form
                .loginProcessingUrl("/api/auth/login")
                .successHandler((req, res, auth) -> {
                    // Runs only after password matched; blocks unverified accounts only when enforcement is enabled.
                    if (!verificationGate.isLoginAllowed(auth.getName())) {
                        SecurityContext empty = SecurityContextHolder.createEmptyContext();
                        SecurityContextHolder.setContext(empty);
                        new RequestAttributeSecurityContextRepository().saveContext(empty, req, res);
                        HttpSession session = req.getSession(false);
                        if (session != null) {
                            sessionRegistry.removeSessionInformation(session.getId());
                            session.invalidate();
                        }
                        res.setStatus(HttpStatus.FORBIDDEN.value());
                        res.setContentType("application/json");
                        res.getWriter().write(
                            "{\"code\":\"EMAIL_NOT_VERIFIED\",\"error\":\"Please verify your email first. Check your inbox for the link, or request a new one from the Forgot password page.\"}"
                        );
                        return;
                    }
                    res.setStatus(HttpStatus.OK.value());
                })
                .failureHandler((req, res, exc) -> {
                    res.setStatus(HttpStatus.UNAUTHORIZED.value());
                    res.setContentType("application/json");
                    res.getWriter().write(
                        "{\"code\":\"INVALID_CREDENTIALS\",\"error\":\"That username and password don't match. Check both and try again.\"}"
                    );
                })
            )
            .logout(logout -> logout
                .logoutUrl("/api/auth/logout")
                .logoutSuccessHandler((req, res, auth) -> res.setStatus(HttpStatus.OK.value()))
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID", "XSRF-TOKEN")
            )
            .addFilterBefore(credentialFreshnessFilter, AuthorizationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }
}
