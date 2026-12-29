package com.reposteria.backend.identity;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @NotBlank @Size(max = 120) String names,
            @NotBlank @Size(max = 120) String surnames,
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(min = 12, max = 128) String password,
            @NotBlank @Size(max = 160) String businessName) {
    }

    public record RegisterResponse(UUID userId, UUID businessId, String status, boolean verificationRequired) {
    }

    public record DniLookupRequest(
            @NotBlank @Pattern(regexp = "^[0-9]{8}$") String dni) {
    }

    public record DniLookupResponse(String names, String surnames) {
    }

    public record LoginRequest(
            @NotBlank @Email @Size(max = 320) String email,
            @NotBlank @Size(max = 128) String password,
            @NotBlank @Size(max = 120) String deviceLabel,
            UUID sessionToRevokeId) {
    }

    public record UserView(UUID id, String names, String surnames, String email) {
    }

    public record BusinessView(UUID id, String name, String status, String timeZone, String currency, long version) {
    }

    public record BusinessUpdateRequest(
            @Size(max = 160) String name,
            @Size(max = 64) String timeZone,
            UUID logoFileId,
            @Pattern(regexp = "^#[0-9a-fA-F]{6}$") String color,
            @NotNull Long version) {
    }

    public record BusinessPauseRequest(@NotBlank @Size(max = 200) String reason) {
    }

    public record BusinessReactivateRequest(@NotNull Boolean confirmation) {
    }

    public record SessionView(
            UUID sessionId,
            String deviceLabel,
            Instant createdAt,
            Instant lastActivityAt,
            Instant expiresAt,
            boolean current) {
    }

    public record PageResponse<T>(List<T> items, int page, int size, long totalItems, int totalPages, String sort) {
    }

    public record LoginResponse(
            UserView user,
            BusinessView business,
            SessionView session,
            boolean cookieIssued,
            boolean secondFactorRequired,
            UUID challengeId) {
    }

    public record VerificationRequest(@NotNull UUID challengeId, @NotBlank @Size(min = 6, max = 10) String code) {
    }

    public record VerificationResponse(boolean verified) {
    }

    public record VerificationResendRequest(@NotBlank @Email @Size(max = 320) String email) {
    }

    public record PasswordRecoveryRequest(@NotBlank @Email @Size(max = 320) String email) {
    }

    public record PasswordResetRequest(
            @NotBlank String token,
            @NotBlank @Size(min = 12, max = 128) String newPassword) {
    }

    public record SecondFactorResponse(
            boolean verified,
            UserView user,
            BusinessView business,
            SessionView session,
            boolean cookieIssued) {
    }

    public record SecondFactorEnrollmentView(UUID challengeId, Instant expiresAt) {
    }

    public record SecondFactorEnrollmentConfirmRequest(
            @NotNull UUID challengeId,
            @NotBlank @Size(min = 6, max = 10) String code) {
    }

    public record SecondFactorView(boolean enabled, Instant enabledAt) {
    }

    public record SecondFactorDisableChallengeRequest(@NotBlank String password) {
    }

    public record SecondFactorDisableRequest(@NotNull UUID challengeId, @NotBlank @Size(min = 6, max = 10) String code) {
    }

    public record SessionCookie(String value, Instant expiresAt) {
    }
}
