package com.reposteria.backend.inventory;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reposteria.backend.api.ApiErrorFactory;
import com.reposteria.backend.api.ApiExceptionHandler;
import com.reposteria.backend.api.CorrelationIdFilter;
import com.reposteria.backend.identity.IdentityCrypto;
import com.reposteria.backend.identity.IdentityPrincipal;
import com.reposteria.backend.security.SecurityConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = InventoryController.class)
@Import({
    SecurityConfiguration.class,
    ApiErrorFactory.class,
    ApiExceptionHandler.class,
    CorrelationIdFilter.class
})
class InventoryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InventoryService inventoryService;

    @MockitoBean
    private PurchaseService purchaseService;

    @MockitoBean
    private UnitConversionService unitConversionService;

    @MockitoBean
    private JdbcClient jdbcClient;

    @MockitoBean
    private IdentityCrypto identityCrypto;

    @Test
    void unitCatalogRouteReturnsExplicitDto() throws Exception {
        UUID unitId = UUID.randomUUID();
        when(inventoryService.listUnits()).thenReturn(List.of(
                new InventoryDtos.UnitView(unitId, "kg", "kilogramo", "MASA", false, 3)));

        mockMvc.perform(get("/api/v1/units")
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("kg"))
                .andExpect(jsonPath("$[0].precision").value(3));

        verify(inventoryService).listUnits();
    }

    @Test
    void openingBalanceRouteValidatesAndForwardsTheIdempotencyKey() throws Exception {
        UUID ingredientId = UUID.randomUUID();
        UUID unitId = UUID.randomUUID();
        UUID lotId = UUID.randomUUID();
        var response = new InventoryDtos.OpeningBalanceView(
                new InventoryDtos.IngredientLotView(
                        lotId,
                        "INICIAL",
                        Instant.parse("2026-02-01T10:00:00Z"),
                        null,
                        "1",
                        "1",
                        "0",
                        "1",
                        new InventoryDtos.UnitView(unitId, "kg", "kilogramo", "MASA", false, 3),
                        null,
                        true,
                        "inicio"),
                null);
        when(inventoryService.createOpeningBalance(any(), eq("opening-route-key"))).thenReturn(response);

        mockMvc.perform(post("/api/v1/inventory/opening-balances")
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .header("Idempotency-Key", "opening-route-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "ingredientId": "%s",
                                  "quantity": "1.000",
                                  "unitId": "%s",
                                  "costUnknown": true,
                                  "asOf": "2026-02-01T10:00:00Z",
                                  "reference": "inicio"
                                }
                                """.formatted(ingredientId, unitId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lot.id").value(lotId.toString()))
                .andExpect(jsonPath("$.lot.costUnknown").value(true));

        verify(inventoryService).createOpeningBalance(any(), eq("opening-route-key"));
    }

    @Test
    void categoryAndIngredientRoutesReturnTheirContractDtos() throws Exception {
        UUID categoryId = UUID.randomUUID();
        UUID ingredientId = UUID.randomUUID();
        UUID unitId = UUID.randomUUID();
        var unit = new InventoryDtos.UnitView(unitId, "kg", "kilogramo", "MASA", false, 3);
        var category = new InventoryDtos.CategoryView(categoryId, "Secos", true, 0);
        var categoryPage = new InventoryDtos.PageResponse<>(
                List.of(category), 0, 25, 1, 1, "name,asc");
        var ingredient = new InventoryDtos.IngredientView(
                ingredientId, "Harina", categoryId, "Secos", unit,
                "0", true, 0, "0", "0", "0");
        var ingredientPage = new InventoryDtos.PageResponse<>(
                List.of(ingredient), 0, 25, 1, 1, "name,asc");
        var emptyLots = new InventoryDtos.PageResponse<InventoryDtos.IngredientLotView>(
                List.of(), 0, 25, 0, 0, "receivedAt,asc");
        var emptyMovements = new InventoryDtos.PageResponse<InventoryDtos.MovementView>(
                List.of(), 0, 25, 0, 0, "occurredAt,desc");

        when(inventoryService.listCategories(0, 25, "name,asc")).thenReturn(categoryPage);
        when(inventoryService.createCategory(any(), eq("category-route-key"))).thenReturn(category);
        when(inventoryService.updateCategory(eq(categoryId), any())).thenReturn(
                new InventoryDtos.CategoryView(categoryId, "Harinas", true, 1));
        when(inventoryService.listIngredients(any(), any(), any(), any(), eq(0), eq(25), eq("name,asc")))
                .thenReturn(ingredientPage);
        when(inventoryService.createIngredient(any(), eq("ingredient-route-key"))).thenReturn(ingredient);
        when(inventoryService.getIngredientDetail(ingredientId)).thenReturn(
                new InventoryDtos.IngredientDetailView(ingredient, "COMPLETE"));
        when(inventoryService.updateIngredient(eq(ingredientId), any())).thenReturn(ingredient);
        when(inventoryService.listLots(
                eq(ingredientId), any(), any(), eq(0), eq(25), eq("receivedAt,asc")))
                .thenReturn(emptyLots);
        when(inventoryService.listMovements(
                eq(ingredientId), any(), any(), any(), any(), eq(0), eq(25), eq("occurredAt,desc")))
                .thenReturn(emptyMovements);

        mockMvc.perform(get("/api/v1/ingredient-categories")
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("Secos"));
        mockMvc.perform(post("/api/v1/ingredient-categories")
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .header("Idempotency-Key", "category-route-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Secos"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(categoryId.toString()));
        mockMvc.perform(patch("/api/v1/ingredient-categories/" + categoryId)
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Harinas","version":0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(get("/api/v1/ingredients")
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].inventoryUnit.code").value("kg"));
        mockMvc.perform(post("/api/v1/ingredients")
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .header("Idempotency-Key", "ingredient-route-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"Harina",
                                  "categoryId":"%s",
                                  "inventoryUnitId":"%s",
                                  "minimumStock":"0",
                                  "active":true,
                                  "confirmPossibleDuplicate":false
                                }
                                """.formatted(categoryId, unitId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(ingredientId.toString()));
        mockMvc.perform(get("/api/v1/ingredients/" + ingredientId)
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ingredient.id").value(ingredientId.toString()));
        mockMvc.perform(patch("/api/v1/ingredients/" + ingredientId)
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"active":false,"confirmPossibleDuplicate":false,"version":0}
                                """))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/ingredients/" + ingredientId + "/lots")
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
        mockMvc.perform(get("/api/v1/ingredients/" + ingredientId + "/movements")
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    @Test
    void inventoryAndPurchaseRoutesAcceptContractRequests() throws Exception {
        UUID ingredientId = UUID.randomUUID();
        UUID unitId = UUID.randomUUID();
        UUID purchaseId = UUID.randomUUID();
        UUID purchaseLineId = UUID.randomUUID();
        var unit = new InventoryDtos.UnitView(unitId, "kg", "kilogramo", "MASA", false, 3);
        var adjustment = new InventoryDtos.AdjustmentView(List.of(), java.util.Map.of(), List.of());
        var alert = new InventoryDtos.InventoryAlertView(
                ingredientId, "Harina", "1", "0", "1", "1", "LOW_STOCK");
        var alertPage = new InventoryDtos.PageResponse<>(
                List.of(alert), 0, 25, 1, 1, "available,asc");
        var purchase = new InventoryDtos.PurchaseView(
                purchaseId, "C-001", Instant.parse("2026-02-01T10:00:00Z"), "Proveedor",
                "2.00", "2.00", "PEN", Instant.parse("2026-02-01T10:00:00Z"),
                "EFECTIVO", null, null);
        var purchaseDetail = new InventoryDtos.PurchaseDetailView(
                purchase, List.of(), List.of(), List.of());
        var purchasePage = new InventoryDtos.PageResponse<>(
                List.of(purchase), 0, 25, 1, 1, "purchasedAt,desc");
        var correction = new InventoryDtos.PurchaseCorrectionView(
                UUID.randomUUID(), purchaseId, "corrección", Instant.parse("2026-02-02T10:00:00Z"),
                List.of(new InventoryDtos.PurchaseCorrectionLineView(purchaseLineId, "-1", "-1")),
                List.of());

        when(inventoryService.createAdjustment(any(), eq("adjustment-route-key"))).thenReturn(adjustment);
        when(inventoryService.listAlerts(any(), any(), eq(0), eq(25), eq("available,asc")))
                .thenReturn(alertPage);
        when(purchaseService.listPurchases(
                any(), any(), any(), eq(0), eq(25), eq("purchasedAt,desc")))
                .thenReturn(purchasePage);
        when(purchaseService.createPurchase(any(), eq("purchase-route-key"))).thenReturn(purchaseDetail);
        when(purchaseService.getPurchase(purchaseId)).thenReturn(purchaseDetail);
        when(purchaseService.correctPurchase(
                eq(purchaseId), any(), eq("correction-route-key"))).thenReturn(correction);

        mockMvc.perform(post("/api/v1/inventory/adjustments")
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .header("Idempotency-Key", "adjustment-route-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "ingredientId":"%s",
                                  "quantityDelta":"1.000",
                                  "unitId":"%s",
                                  "reason":"conteo físico"
                                }
                                """.formatted(ingredientId, unitId)))
                .andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/inventory/alerts")
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].kind").value("LOW_STOCK"));
        mockMvc.perform(get("/api/v1/purchases")
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].number").value("C-001"));
        mockMvc.perform(post("/api/v1/purchases")
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .header("Idempotency-Key", "purchase-route-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "purchasedAt":"2026-02-01T10:00:00Z",
                                  "lines":[{
                                    "ingredientId":"%s",
                                    "quantity":"1.000",
                                    "purchaseUnitId":"%s",
                                    "unitPrice":"2.000000",
                                    "totalPrice":"2.00"
                                  }],
                                  "payment":{"method":"EFECTIVO"}
                                }
                                """.formatted(ingredientId, unitId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchase.id").value(purchaseId.toString()));
        mockMvc.perform(get("/api/v1/purchases/" + purchaseId)
                        .with(authentication(authenticatedOwner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purchase.number").value("C-001"));
        mockMvc.perform(post("/api/v1/purchases/" + purchaseId + "/corrections")
                        .with(csrf())
                        .with(authentication(authenticatedOwner()))
                        .header("Idempotency-Key", "correction-route-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "reason":"corrección",
                                  "lines":[{"purchaseLineId":"%s","quantityDelta":"-1.000"}]
                                }
                                """.formatted(purchaseLineId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.purchaseId").value(purchaseId.toString()));
    }

    private TestingAuthenticationToken authenticatedOwner() {
        IdentityPrincipal principal = new IdentityPrincipal(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        return new TestingAuthenticationToken(principal, null, List.of());
    }
}
