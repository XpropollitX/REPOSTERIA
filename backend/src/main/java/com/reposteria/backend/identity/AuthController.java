package com.reposteria.backend.identity;

import static com.reposteria.backend.identity.AuthDtos.*;

import com.reposteria.backend.api.CorrelationIdFilter;
import com.reposteria.backend.identity.SessionAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final IdentityService identityService;
    private final DniLookupService dniLookupService;
    private final boolean secureCookie;

    public AuthController(
            IdentityService identityService,
            DniLookupService dniLookupService,
            @Value("${app.identity.cookie-secure:true}") boolean secureCookie) {
        this.identityService = identityService;
        this.dniLookupService = dniLookupService;
        this.secureCookie = secureCookie;
    }

    @PostMapping("/dni/lookup")
    public ResponseEntity<AuthDtos.DniLookupResponse> lookupDni(
            @Valid @RequestBody AuthDtos.DniLookupRequest request,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(dniLookupService.lookup(request, servletRequest.getRemoteAddr()));
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(
            @Valid @RequestBody RegisterRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest servletRequest) {
        RegisterResponse response = identityService.register(
                request, idempotencyKey, servletRequest.getRemoteAddr(), correlationId(servletRequest));
        return ResponseEntity.status(201).body(response);
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        IdentityService.AuthResult result = identityService.login(
                request, servletRequest.getRemoteAddr(), correlationId(servletRequest));
        if (result.cookie() != null) {
            setSessionCookie(servletResponse, result.cookie());
        }
        return ResponseEntity.ok(result.response());
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @AuthenticationPrincipal IdentityPrincipal principal,
            HttpServletResponse response) {
        identityService.logout(principal);
        expireSessionCookie(response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/verify-email")
    public ResponseEntity<VerificationResponse> verifyEmail(
            @Valid @RequestBody VerificationRequest request,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok(identityService.verifyEmail(request, correlationId(servletRequest)));
    }

    @PostMapping("/verify-email/resend")
    public ResponseEntity<Void> resendEmailVerification(
            @Valid @RequestBody AuthDtos.VerificationResendRequest request,
            HttpServletRequest servletRequest) {
        identityService.resendEmailVerification(
                request.email(), servletRequest.getRemoteAddr(), correlationId(servletRequest));
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/password/forgot")
    public ResponseEntity<Void> forgotPassword(
            @Valid @RequestBody PasswordRecoveryRequest request,
            HttpServletRequest servletRequest) {
        identityService.requestPasswordRecovery(
                request, servletRequest.getRemoteAddr(), correlationId(servletRequest));
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/password/reset")
    public ResponseEntity<Void> resetPassword(
            @Valid @RequestBody PasswordResetRequest request,
            HttpServletRequest servletRequest) {
        identityService.resetPassword(request, correlationId(servletRequest));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/2fa/challenge")
    public ResponseEntity<SecondFactorResponse> verifySecondFactor(
            @Valid @RequestBody SecondFactorEnrollmentConfirmRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        IdentityService.SecondFactorAuthResult result =
                identityService.verifySecondFactor(request, correlationId(servletRequest));
        setSessionCookie(servletResponse, result.cookie());
        return ResponseEntity.ok(result.response());
    }

    @PostMapping("/2fa/enrollment")
    public ResponseEntity<SecondFactorEnrollmentView> startTwoFactorEnrollment(
            @AuthenticationPrincipal IdentityPrincipal principal,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok(identityService.startTwoFactorEnrollment(principal, correlationId(servletRequest)));
    }

    @PostMapping("/2fa/enrollment/confirm")
    public ResponseEntity<SecondFactorView> confirmTwoFactorEnrollment(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @Valid @RequestBody SecondFactorEnrollmentConfirmRequest request,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok(identityService.confirmTwoFactorEnrollment(
                principal, request, correlationId(servletRequest)));
    }

    @PostMapping("/2fa/disable-challenge")
    public ResponseEntity<SecondFactorEnrollmentView> startTwoFactorDisable(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @Valid @RequestBody SecondFactorDisableChallengeRequest request,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok(identityService.startTwoFactorDisable(
                principal, request, correlationId(servletRequest)));
    }

    @DeleteMapping("/2fa")
    public ResponseEntity<Void> disableTwoFactor(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @Valid @RequestBody SecondFactorDisableRequest request,
            HttpServletRequest servletRequest) {
        identityService.disableTwoFactor(principal, request, correlationId(servletRequest));
        return ResponseEntity.noContent().build();
    }

    private UUID correlationId(HttpServletRequest request) {
        Object value = request.getAttribute(CorrelationIdFilter.ATTRIBUTE);
        if (value instanceof String text) {
            try {
                return UUID.fromString(text);
            } catch (IllegalArgumentException ignored) {
                return UUID.randomUUID();
            }
        }
        return UUID.randomUUID();
    }

    private void setSessionCookie(HttpServletResponse response, SessionCookie session) {
        long maxAge = Math.max(0, Duration.between(Instant.now(), session.expiresAt()).getSeconds());
        ResponseCookie cookie = ResponseCookie.from(SessionAuthenticationFilter.COOKIE_NAME, session.value())
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Lax")
                .path("/api/v1")
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void expireSessionCookie(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(SessionAuthenticationFilter.COOKIE_NAME, "")
                .httpOnly(true)
                .secure(secureCookie)
                .sameSite("Lax")
                .path("/api/v1")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
