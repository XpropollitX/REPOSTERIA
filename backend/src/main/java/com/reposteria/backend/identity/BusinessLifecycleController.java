package com.reposteria.backend.identity;

import static com.reposteria.backend.identity.AuthDtos.BusinessPauseRequest;
import static com.reposteria.backend.identity.AuthDtos.BusinessReactivateRequest;
import static com.reposteria.backend.identity.AuthDtos.BusinessView;

import com.reposteria.backend.api.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/business")
public class BusinessLifecycleController {

    private final IdentityService identityService;

    public BusinessLifecycleController(IdentityService identityService) {
        this.identityService = identityService;
    }

    @PostMapping("/pause")
    public ResponseEntity<BusinessView> pause(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @Valid @RequestBody BusinessPauseRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok(identityService.pauseBusiness(
                principal, request, idempotencyKey, correlationId(servletRequest)));
    }

    @PostMapping("/reactivate")
    public ResponseEntity<BusinessView> reactivate(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @Valid @RequestBody BusinessReactivateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok(identityService.reactivateBusiness(
                principal, request, idempotencyKey, correlationId(servletRequest)));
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
}
