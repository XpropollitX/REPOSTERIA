package com.reposteria.backend.production;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ProductionDtos {

    private ProductionDtos() {
    }

    public record RecipeLineRequest(
            @NotNull UUID ingredientId,
            @NotBlank @Pattern(regexp = "\\d{1,11}(\\.\\d{1,3})?") String quantity,
            @NotNull UUID unitId,
            boolean optional,
            @NotNull @PositiveOrZero Integer order) {
    }

    public record RecipeVersionCreateRequest(
            @NotNull @Positive Integer yield,
            @Size(max = 2000) String notes,
            @NotNull @Size(min = 1, max = 100) List<@Valid RecipeLineRequest> lines) {
    }

    public record RecipeCreateRequest(
            @NotBlank @Size(max = 160) String name,
            @NotNull UUID productId,
            @NotNull @Valid RecipeVersionCreateRequest firstVersion) {
    }

    public record RecipeVersionView(
            UUID id,
            int number,
            int yield,
            String notes,
            String state,
            Instant createdAt,
            List<RecipeLineView> lines) {
    }

    public record RecipeLineView(
            UUID id,
            UUID ingredientId,
            String ingredientName,
            String quantity,
            UUID unitId,
            String unitCode,
            boolean optional,
            int order) {
    }

    public record RecipeView(
            UUID id,
            UUID productId,
            String name,
            int referenceYield,
            String state,
            int currentVersion,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record RecipeDetailView(
            RecipeView recipe,
            RecipeVersionView currentVersion,
            List<RecipeVersionView> versions) {
    }

    public record RecipeDuplicateRequest(
            @NotBlank @Size(max = 160) String name) {
    }

    public record MoldView(
            UUID id,
            String name,
            int capacity,
            UUID unitId,
            String unitCode,
            int physicalQuantity,
            boolean active,
            long version) {
    }

    public record MoldCreateRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @Positive Integer capacity,
            @NotNull UUID unitId,
            @NotNull @Positive Integer physicalQuantity) {
    }

    public record MoldUpdateRequest(
            @Size(min = 1, max = 100) String name,
            @Positive Integer capacity,
            UUID unitId,
            @Positive Integer physicalQuantity,
            Boolean active,
            @NotNull @PositiveOrZero Long version) {
    }

    public record RecipeMoldRequest(
            @NotNull UUID moldId,
            @NotNull @Positive Integer effectiveCapacity,
            @Size(max = 500) String notes) {
    }

    public record RecipeMoldsUpdateRequest(
            @NotNull @Size(max = 50) List<@Valid RecipeMoldRequest> molds,
            @NotNull @PositiveOrZero Long version) {
    }

    public record RecipeMoldView(
            UUID moldId,
            String moldName,
            int effectiveCapacity,
            String notes) {
    }

    public record ProductionPlanRequest(
            @NotNull UUID recipeVersionId,
            @NotNull @Positive Integer quantity) {
    }

    public record PlanMoldView(
            UUID moldId,
            String moldName,
            int plannedQuantity,
            int effectiveCapacity,
            int physicalQuantity) {
    }

    public record PlanSupplyView(
            UUID ingredientId,
            String ingredientName,
            String requiredQuantity,
            UUID unitId,
            String unitCode,
            boolean optional,
            String availableQuantity,
            boolean sufficient) {
    }

    public record ProductionPlanView(
            UUID planId,
            UUID recipeVersionId,
            int quantity,
            int rounds,
            int surplus,
            List<PlanMoldView> molds,
            List<PlanSupplyView> supply,
            String planHash,
            Instant expiresAt,
            boolean sufficient) {
    }

    public record ProductionCreateRequest(
            @NotNull UUID recipeVersionId,
            @NotNull @Positive Integer quantity,
            @NotBlank @Size(max = 128) String planHash) {
    }

    public record ProductionReservationView(
            UUID id,
            String state,
            long version,
            List<ProductionReservationLineView> lines) {
    }

    public record ProductionReservationLineView(
            UUID ingredientId,
            UUID lotId,
            String quantity,
            UUID unitId) {
    }

    public record ProductionView(
            UUID id,
            String number,
            UUID recipeId,
            UUID recipeVersionId,
            int quantityRequested,
            Integer quantityReal,
            String state,
            int rounds,
            int surplus,
            boolean costComplete,
            String costTotal,
            Instant createdAt,
            Instant startedAt,
            Instant completedAt,
            Instant cancelledAt,
            long version,
            ProductionReservationView reservation) {
    }

    public record ProductionListView(
            UUID id,
            String number,
            UUID recipeId,
            UUID recipeVersionId,
            int quantityRequested,
            Integer quantityReal,
            String state,
            Instant createdAt) {
    }

    public record ProductionStartRequest(
            @NotNull @PositiveOrZero Long version) {
    }

    public record ProductionUsageRequest(
            @NotNull UUID ingredientId,
            @NotBlank @Pattern(regexp = "\\d{1,11}(\\.\\d{1,3})?") String quantity) {
    }

    public record ProductionBatchRequest(
            @NotNull @Positive Integer batchNumber,
            @NotNull @PositiveOrZero Integer quantityReal) {
    }

    public record ProductionCompleteRequest(
            @NotNull @Positive Integer quantityReal,
            @NotNull @Size(max = 100) List<@Valid ProductionBatchRequest> batches,
            @NotNull @Size(max = 100) List<@Valid ProductionUsageRequest> actualUsage,
            @NotNull @PositiveOrZero Long version) {
    }

    public record ProductionCancelRequest(
            @NotBlank @Size(max = 500) String reason,
            UUID authorizationId,
            @NotNull @PositiveOrZero Long version) {
    }

    public record ProductionCancellationView(
            UUID productionId,
            String state,
            boolean reservationReleased,
            String reason) {
    }

    public record ProductionCorrectionRequest(
            @NotNull @Positive Integer quantityReal,
            @NotBlank @Size(max = 500) String reason,
            UUID authorizationId,
            @NotNull @PositiveOrZero Long version) {
    }

    public record ProductionCorrectionView(
            UUID id,
            UUID productionId,
            String state,
            String beforeQuantity,
            String afterQuantity,
            Instant createdAt) {
    }

    public record FinishedLotView(
            UUID id,
            UUID productId,
            UUID productionId,
            Instant producedAt,
            int initialQuantity,
            int availableQuantity,
            String costTotal,
            String costUnit,
            boolean costComplete,
            String state) {
    }

    public record ProductionCompletionView(
            ProductionView production,
            List<FinishedLotView> lots,
            boolean costComplete) {
    }

    public record ProductDiscardRequest(
            @NotNull @Positive Integer quantity,
            @NotBlank @Size(max = 500) String reason,
            UUID unitId,
            UUID authorizationId) {
    }

    public record ProductDiscardView(
            UUID lotId,
            int discardedQuantity,
            int availableQuantity,
            String state,
            Instant occurredAt) {
    }
}
