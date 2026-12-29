package com.reposteria.backend.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class InventoryDtos {

    private InventoryDtos() {
    }

    public record UnitView(
            UUID id,
            String code,
            String name,
            String dimension,
            boolean discrete,
            int precision) {
    }

    public record CategoryView(UUID id, String name, boolean active, long version) {
    }

    public record CategoryCreateRequest(
            @NotBlank @Size(max = 100) String name) {
    }

    public record CategoryUpdateRequest(
            @Size(min = 1, max = 100) String name,
            Boolean active,
            @NotNull @PositiveOrZero Long version) {
    }

    public record IngredientCreateRequest(
            @NotBlank @Size(max = 160) String name,
            UUID categoryId,
            @NotNull UUID inventoryUnitId,
            @NotNull @Pattern(regexp = "\\d{1,11}(\\.\\d{1,3})?") String minimumStock,
            Boolean active,
            boolean confirmPossibleDuplicate) {
    }

    public record IngredientUpdateRequest(
            @Size(min = 1, max = 160) String name,
            UUID categoryId,
            UUID inventoryUnitId,
            @Pattern(regexp = "\\d{1,11}(\\.\\d{1,3})?") String minimumStock,
            Boolean active,
            boolean confirmPossibleDuplicate,
            @NotNull @PositiveOrZero Long version) {
    }

    public record IngredientView(
            UUID id,
            String name,
            UUID categoryId,
            String categoryName,
            UnitView inventoryUnit,
            String minimumStock,
            boolean active,
            long version,
            String physicalStock,
            String reserved,
            String available) {
    }

    public record IngredientDetailView(
            IngredientView ingredient,
            String costCompleteness) {
    }

    public record OpeningBalanceRequest(
            @NotNull UUID ingredientId,
            @NotBlank @Pattern(regexp = "\\d{1,11}(\\.\\d{1,3})?") String quantity,
            @NotNull UUID unitId,
            @Pattern(regexp = "\\d{1,8}(\\.\\d{1,6})?") String unitCost,
            boolean costUnknown,
            @NotNull Instant asOf,
            @Size(max = 160) String reference) {
    }

    public record InventoryAdjustmentRequest(
            @NotNull UUID ingredientId,
            UUID lotId,
            @NotBlank @Pattern(regexp = "-?\\d{1,11}(\\.\\d{1,3})?") String quantityDelta,
            @NotNull UUID unitId,
            @NotBlank @Size(max = 500) String reason,
            UUID authorizationId) {
    }

    public record PurchasePaymentRequest(
            @NotBlank String method,
            @Size(max = 120) String reference) {
    }

    public record PurchaseLineRequest(
            @NotNull UUID ingredientId,
            @NotBlank @Pattern(regexp = "\\d{1,11}(\\.\\d{1,3})?") String quantity,
            @NotNull UUID purchaseUnitId,
            @NotBlank @Pattern(regexp = "\\d{1,8}(\\.\\d{1,6})?") String unitPrice,
            @NotBlank @Pattern(regexp = "\\d{1,11}(\\.\\d{1,2})?") String totalPrice) {
    }

    public record PurchaseCreateRequest(
            @NotNull Instant purchasedAt,
            @Size(max = 160) String supplierNameSnapshot,
            @NotNull @Size(min = 1, max = 100) List<@Valid PurchaseLineRequest> lines,
            @NotNull @Valid PurchasePaymentRequest payment,
            @Size(max = 500) String note) {
    }

    public record PurchaseCorrectionLineRequest(
            @NotNull UUID purchaseLineId,
            @NotBlank @Pattern(regexp = "-?\\d{1,11}(\\.\\d{1,3})?") String quantityDelta) {
    }

    public record PurchaseCorrectionRequest(
            @NotBlank @Size(max = 500) String reason,
            @NotNull @Size(min = 1, max = 100) List<@Valid PurchaseCorrectionLineRequest> lines,
            UUID authorizationId) {
    }

    public record UnitAmountView(String quantity, UnitView unit) {
    }

    public record IngredientLotView(
            UUID id,
            String origin,
            Instant receivedAt,
            UnitAmountView purchased,
            String initialQuantity,
            String remainingQuantity,
            String reservedQuantity,
            String availableQuantity,
            UnitView inventoryUnit,
            String unitCost,
            boolean costUnknown,
            String reference) {
    }

    public record MovementView(
            UUID id,
            UUID ingredientId,
            UUID lotId,
            String type,
            String quantityDelta,
            UnitView unit,
            String unitCostSnapshot,
            String referenceType,
            UUID referenceId,
            Instant occurredAt,
            String reason) {
    }

    public record OpeningBalanceView(IngredientLotView lot, MovementView movement) {
    }

    public record AdjustmentView(
            List<UUID> movementIds,
            java.util.Map<UUID, String> balances,
            List<MovementView> movements) {
    }

    public record InventoryAlertView(
            UUID ingredientId,
            String ingredientName,
            String physicalStock,
            String reserved,
            String available,
            String minimumStock,
            String kind) {
    }

    public record PurchaseView(
            UUID id,
            String number,
            Instant purchasedAt,
            String supplierNameSnapshot,
            String subtotal,
            String total,
            String currency,
            Instant paidAt,
            String paymentMethod,
            String paymentReference,
            String note) {
    }

    public record PurchaseLineView(
            UUID id,
            UUID ingredientId,
            String ingredientName,
            String quantity,
            UnitView purchaseUnit,
            String baseQuantity,
            UnitView baseUnit,
            String unitPrice,
            String totalPrice,
            String baseUnitCost,
            UUID lotId) {
    }

    public record PurchaseCorrectionView(
            UUID id,
            UUID purchaseId,
            String reason,
            Instant createdAt,
            List<PurchaseCorrectionLineView> lines,
            List<UUID> movementIds) {
    }

    public record PurchaseCorrectionLineView(
            UUID purchaseLineId,
            String quantityDelta,
            String baseQuantityDelta) {
    }

    public record PurchaseDetailView(
            PurchaseView purchase,
            List<PurchaseLineView> lines,
            List<IngredientLotView> lots,
            List<PurchaseCorrectionView> corrections) {
    }

    public record PageResponse<T>(
            List<T> items,
            int page,
            int size,
            long totalItems,
            int totalPages,
            String sort) {
    }
}
