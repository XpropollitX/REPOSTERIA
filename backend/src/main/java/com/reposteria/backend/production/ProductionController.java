package com.reposteria.backend.production;

import com.reposteria.backend.production.ProductionDtos.MoldCreateRequest;
import com.reposteria.backend.production.ProductionDtos.MoldUpdateRequest;
import com.reposteria.backend.production.ProductionDtos.MoldView;
import com.reposteria.backend.production.ProductionDtos.ProductDiscardRequest;
import com.reposteria.backend.production.ProductionDtos.ProductDiscardView;
import com.reposteria.backend.production.ProductionDtos.ProductionCancelRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionCancellationView;
import com.reposteria.backend.production.ProductionDtos.ProductionCompleteRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionCompletionView;
import com.reposteria.backend.production.ProductionDtos.ProductionCorrectionRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionCorrectionView;
import com.reposteria.backend.production.ProductionDtos.ProductionCreateRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionListView;
import com.reposteria.backend.production.ProductionDtos.ProductionPlanRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionPlanView;
import com.reposteria.backend.production.ProductionDtos.ProductionStartRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionView;
import com.reposteria.backend.production.ProductionDtos.RecipeCreateRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeDetailView;
import com.reposteria.backend.production.ProductionDtos.RecipeDuplicateRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeMoldView;
import com.reposteria.backend.production.ProductionDtos.RecipeMoldsUpdateRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeVersionCreateRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeVersionView;
import com.reposteria.backend.production.ProductionDtos.RecipeView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ProductionController {

    private final ProductionService productionService;

    public ProductionController(ProductionService productionService) {
        this.productionService = productionService;
    }

    @GetMapping("/recipes")
    public com.reposteria.backend.inventory.InventoryDtos.PageResponse<RecipeView> listRecipes(
            @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "name,asc") String sort) {
        return productionService.listRecipes(productId, state, page, size, sort);
    }

    @PostMapping("/recipes")
    public ResponseEntity<RecipeView> createRecipe(
            @Valid @RequestBody RecipeCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201).body(productionService.createRecipe(request, idempotencyKey));
    }

    @GetMapping("/recipes/{id}")
    public RecipeDetailView getRecipe(@PathVariable UUID id) {
        return productionService.getRecipe(id);
    }

    @PostMapping("/recipes/{id}/versions")
    public RecipeVersionView createRecipeVersion(
            @PathVariable UUID id,
            @Valid @RequestBody RecipeVersionCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.createRecipeVersion(id, request, idempotencyKey);
    }

    @PostMapping("/recipes/{id}/duplicate")
    public RecipeView duplicateRecipe(
            @PathVariable UUID id,
            @Valid @RequestBody RecipeDuplicateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.duplicateRecipe(id, request, idempotencyKey);
    }

    @GetMapping("/molds")
    public com.reposteria.backend.inventory.InventoryDtos.PageResponse<MoldView> listMolds(
            @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "name,asc") String sort) {
        return productionService.listMolds(active, page, size, sort);
    }

    @PostMapping("/molds")
    public ResponseEntity<MoldView> createMold(
            @Valid @RequestBody MoldCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201).body(productionService.createMold(request, idempotencyKey));
    }

    @PatchMapping("/molds/{id}")
    public MoldView updateMold(
            @PathVariable UUID id,
            @Valid @RequestBody MoldUpdateRequest request) {
        return productionService.updateMold(id, request);
    }

    @PutMapping("/recipes/{id}/molds")
    public List<RecipeMoldView> updateRecipeMolds(
            @PathVariable UUID id,
            @Valid @RequestBody RecipeMoldsUpdateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.updateRecipeMolds(id, request, idempotencyKey);
    }

    @PostMapping("/production/plans")
    public ProductionPlanView planProduction(@Valid @RequestBody ProductionPlanRequest request) {
        return productionService.planProduction(request);
    }

    @PostMapping("/production")
    public ResponseEntity<ProductionView> createProduction(
            @Valid @RequestBody ProductionCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(201).body(productionService.createProduction(request, idempotencyKey));
    }

    @GetMapping("/production")
    public com.reposteria.backend.inventory.InventoryDtos.PageResponse<ProductionListView> listProductions(
            @RequestParam(required = false) String state,
            @RequestParam(required = false) UUID recipeId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return productionService.listProductions(state, recipeId, page, size, sort);
    }

    @GetMapping("/production/{id}")
    public ProductionView getProduction(@PathVariable UUID id) {
        return productionService.getProduction(id);
    }

    @PostMapping("/production/{id}/start")
    public ProductionView startProduction(
            @PathVariable UUID id,
            @Valid @RequestBody ProductionStartRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.startProduction(id, request, idempotencyKey);
    }

    @PostMapping("/production/{id}/complete")
    public ProductionCompletionView completeProduction(
            @PathVariable UUID id,
            @Valid @RequestBody ProductionCompleteRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.completeProduction(id, request, idempotencyKey);
    }

    @PostMapping("/production/{id}/cancel")
    public ProductionCancellationView cancelProduction(
            @PathVariable UUID id,
            @Valid @RequestBody ProductionCancelRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.cancelProduction(id, request, idempotencyKey);
    }

    @PostMapping("/production/{id}/corrections")
    public ProductionCorrectionView correctProduction(
            @PathVariable UUID id,
            @Valid @RequestBody ProductionCorrectionRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.correctProduction(id, request, idempotencyKey);
    }

    @PostMapping("/product-lots/{id}/discards")
    public ProductDiscardView discardProduct(
            @PathVariable UUID id,
            @Valid @RequestBody ProductDiscardRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return productionService.discardProductLot(id, request, idempotencyKey);
    }
}
