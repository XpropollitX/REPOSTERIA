package com.reposteria.backend.identity;

import static com.reposteria.backend.identity.AuthDtos.BusinessUpdateRequest;
import static com.reposteria.backend.identity.AuthDtos.BusinessView;

import com.reposteria.backend.api.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/business/me")
public class BusinessController {

    private final IdentityService identityService;

    public BusinessController(IdentityService identityService) {
        this.identityService = identityService;
    }

    @GetMapping
    public ResponseEntity<BusinessView> getBusiness(@AuthenticationPrincipal IdentityPrincipal principal) {
        return ResponseEntity.ok(identityService.getBusiness(principal));
    }

    @PatchMapping
    public ResponseEntity<BusinessView> updateBusiness(
            @AuthenticationPrincipal IdentityPrincipal principal,
            @Valid @RequestBody BusinessUpdateRequest request,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok(identityService.updateBusiness(principal, request, correlationId(servletRequest)));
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
