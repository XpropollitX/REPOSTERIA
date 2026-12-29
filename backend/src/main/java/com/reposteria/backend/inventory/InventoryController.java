package com.reposteria.backend.inventory;

import com.reposteria.backend.inventory.InventoryDtos.AdjustmentView;
import com.reposteria.backend.inventory.InventoryDtos.CategoryCreateRequest;
import com.reposteria.backend.inventory.InventoryDtos.CategoryUpdateRequest;
import com.reposteria.backend.inventory.InventoryDtos.CategoryView;
import com.reposteria.backend.inventory.InventoryDtos.IngredientCreateRequest;
import com.reposteria.backend.inventory.InventoryDtos.IngredientDetailView;
import com.reposteria.backend.inventory.InventoryDtos.IngredientLotView;
import com.reposteria.backend.inventory.InventoryDtos.IngredientUpdateRequest;
import com.reposteria.backend.inventory.InventoryDtos.IngredientView;
import com.reposteria.backend.inventory.InventoryDtos.InventoryAdjustmentRequest;
import com.reposteria.backend.inventory.InventoryDtos.InventoryAlertView;
import com.reposteria.backend.inventory.InventoryDtos.MovementView;
import com.reposteria.backend.inventory.InventoryDtos.OpeningBalanceRequest;
import com.reposteria.backend.inventory.InventoryDtos.OpeningBalanceView;
import com.reposteria.backend.inventory.InventoryDtos.PageResponse;
import com.reposteria.backend.inventory.InventoryDtos.UnitView;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class InventoryController {

    private final InventoryService inventoryService;
    private final PurchaseService purchaseService;
    private final UnitConversionService unitConversionService;

    public InventoryController(
            InventoryService inventoryService,
            PurchaseService purchaseService,
            UnitConversionService unitConversionService) {
        this.inventoryService = inventoryService;
        this.purchaseService = purchaseService;
        this.unitConversionService = unitConversionService;
    }

    @GetMapping("/units")
    public java.util.List<UnitView> listUnits() {
        return inventoryService.listUnits();
    }

    @GetMapping("/ingredient-categories")
    public PageResponse<CategoryView> listCategories(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "name,asc") String sort) {
        return inventoryService.listCategories(page, size, sort);
    }

    @PostMapping("/ingredient-categories")
    public ResponseEntity<CategoryView> createCategory(
            @Valid @RequestBody CategoryCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201).body(inventoryService.createCategory(request, idempotencyKey));
    }

    @PatchMapping("/ingredient-categories/{id}")
    public CategoryView updateCategory(
            @PathVariable UUID id,
            @Valid @RequestBody CategoryUpdateRequest request) {
        return inventoryService.updateCategory(id, request);
    }

    @GetMapping("/ingredients")
    public PageResponse<IngredientView> listIngredients(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) Boolean lowStock,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "name,asc") String sort) {
        return inventoryService.listIngredients(q, categoryId, active, lowStock, page, size, sort);
    }

    @PostMapping("/ingredients")
    public ResponseEntity<IngredientView> createIngredient(
            @Valid @RequestBody IngredientCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201).body(inventoryService.createIngredient(request, idempotencyKey));
    }

    @GetMapping("/ingredients/{id}")
    public IngredientDetailView getIngredient(@PathVariable UUID id) {
        return inventoryService.getIngredientDetail(id);
    }

    @PatchMapping("/ingredients/{id}")
    public IngredientView updateIngredient(
            @PathVariable UUID id,
            @Valid @RequestBody IngredientUpdateRequest request) {
        return inventoryService.updateIngredient(id, request);
    }

    @GetMapping("/ingredients/{id}/lots")
    public PageResponse<IngredientLotView> listLots(
            @PathVariable UUID id,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) Instant asOf,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "receivedAt,asc") String sort) {
        return inventoryService.listLots(id, state, asOf, page, size, sort);
    }

    @GetMapping("/ingredients/{id}/movements")
    public PageResponse<MovementView> listMovements(
            @PathVariable UUID id,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) UUID lotId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "occurredAt,desc") String sort) {
        return inventoryService.listMovements(id, from, to, type, lotId, page, size, sort);
    }

    @PostMapping("/inventory/opening-balances")
    public ResponseEntity<OpeningBalanceView> createOpeningBalance(
            @Valid @RequestBody OpeningBalanceRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201)
                .body(inventoryService.createOpeningBalance(request, idempotencyKey));
    }

    @PostMapping("/inventory/adjustments")
    public ResponseEntity<AdjustmentView> createAdjustment(
            @Valid @RequestBody InventoryAdjustmentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201)
                .body(inventoryService.createAdjustment(request, idempotencyKey));
    }

    @GetMapping("/inventory/alerts")
    public PageResponse<InventoryAlertView> listAlerts(
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) UUID ingredientId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "available,asc") String sort) {
        return inventoryService.listAlerts(kind, ingredientId, page, size, sort);
    }

    @GetMapping("/purchases")
    public PageResponse<InventoryDtos.PurchaseView> listPurchases(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String number,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "purchasedAt,desc") String sort) {
        return purchaseService.listPurchases(from, to, number, page, size, sort);
    }

    @PostMapping("/purchases")
    public ResponseEntity<InventoryDtos.PurchaseDetailView> createPurchase(
            @Valid @RequestBody InventoryDtos.PurchaseCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201).body(purchaseService.createPurchase(request, idempotencyKey));
    }

    @GetMapping("/purchases/{id}")
    public InventoryDtos.PurchaseDetailView getPurchase(@PathVariable UUID id) {
        return purchaseService.getPurchase(id);
    }

    @PostMapping("/purchases/{id}/corrections")
    public ResponseEntity<InventoryDtos.PurchaseCorrectionView> correctPurchase(
            @PathVariable UUID id,
            @Valid @RequestBody InventoryDtos.PurchaseCorrectionRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201)
                .body(purchaseService.correctPurchase(id, request, idempotencyKey));
    }
}
