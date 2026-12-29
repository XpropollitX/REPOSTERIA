package com.reposteria.backend.identity;

import static com.reposteria.backend.identity.AuthDtos.PageResponse;
import static com.reposteria.backend.identity.AuthDtos.SessionView;

import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    private final IdentityService identityService;
    private final boolean secureCookie;

    public SessionController(
            IdentityService identityService,
            @Value("${app.identity.cookie-secure:true}") boolean secureCookie) {
        this.identityService = identityService;
        this.secureCookie = secureCookie;
    }

    @GetMapping
    public ResponseEntity<PageResponse<SessionView>> listSessions(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return ResponseEntity.ok(identityService.listSessions(principal, page, size, sort));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revokeSession(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @PathVariable UUID id,
            HttpServletResponse response) {
        identityService.revokeSession(principal, id);
        if (principal.sessionId().equals(id)) {
            expireSessionCookie(response);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/close-others")
    public ResponseEntity<Void> closeOtherSessions(@AuthenticationPrincipal IdentityPrincipal principal) {
        identityService.closeOtherSessions(principal);
        return ResponseEntity.noContent().build();
    }

    private void expireSessionCookie(HttpServletResponse response) {
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                ResponseCookie.from(SessionAuthenticationFilter.COOKIE_NAME, "")
                        .httpOnly(true)
                        .secure(secureCookie)
                        .sameSite("Lax")
                        .path("/api/v1")
                        .maxAge(0)
                        .build()
                        .toString());
    }
}
