package com.reposteria.backend.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.reposteria.backend.identity.AuthDtos.RegisterRequest;
import com.reposteria.backend.identity.AuthDtos.RegisterResponse;
import com.reposteria.backend.identity.IdentityPrincipal;
import com.reposteria.backend.identity.IdentityService;
import com.reposteria.backend.inventory.InventoryDtos.IngredientCreateRequest;
import com.reposteria.backend.inventory.InventoryDtos.OpeningBalanceRequest;
import com.reposteria.backend.inventory.InventoryService;
import com.reposteria.backend.production.ProductionDtos.MoldCreateRequest;
import com.reposteria.backend.production.ProductionDtos.MoldView;
import com.reposteria.backend.production.ProductionDtos.ProductionCancelRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionCompleteRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionCreateRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionPlanRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionPlanView;
import com.reposteria.backend.production.ProductionDtos.ProductionStartRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionView;
import com.reposteria.backend.production.ProductionDtos.ProductionBatchRequest;
import com.reposteria.backend.production.ProductionDtos.ProductionUsageRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeCreateRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeLineRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeMoldRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeMoldsUpdateRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeVersionCreateRequest;
import com.reposteria.backend.production.ProductionDtos.RecipeView;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class ProductionIntegrationTest {

    private static final String TEST_KEY = java.util.Base64.getEncoder()
            .encodeToString(new byte[32]);
    private static final UUID GRAM = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID KILOGRAM = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID UNIT = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final AtomicInteger ACCOUNT_NUMBER = new AtomicInteger();

    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
        registry.add("app.outbox.encryption-key", () -> TEST_KEY);
        registry.add("spring.mail.host", () -> "");
        registry.add("app.mail.from", () -> "");
        registry.add("app.outbox.poll-interval-ms", () -> "3600000");
    }

    @Autowired
    private IdentityService identityService;

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private ProductionService productionService;

    @Autowired
    private JdbcClient jdbc;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void recipeVersionMoldAndProductionCompleteFlow() {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID productId = insertProduct(tenant, "Pastel");
        UUID ingredientId = inventoryService.createIngredient(
                new IngredientCreateRequest(
                        "Harina", null, KILOGRAM, "0.000", true, false),
                "stage5-ingredient-" + UUID.randomUUID()).id();
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "10.000", KILOGRAM, "2.000000", false,
                        Instant.parse("2026-01-01T10:00:00Z"), "saldo"),
                "stage5-opening-" + UUID.randomUUID());

        MoldView mold = productionService.createMold(
                new MoldCreateRequest("Molde 10", 10, UNIT, 1),
                "stage5-mold-" + UUID.randomUUID());
        RecipeVersionCreateRequest firstVersion =
                new RecipeVersionCreateRequest(
                        10,
                        "Receta inicial",
                        List.of(new RecipeLineRequest(
                                ingredientId, "1.000", KILOGRAM, false, 1)));
        RecipeView recipe = productionService.createRecipe(
                new RecipeCreateRequest("Pastel base", productId, firstVersion),
                "stage5-recipe-" + UUID.randomUUID());
        productionService.updateRecipeMolds(
                recipe.id(),
                new RecipeMoldsUpdateRequest(
                        List.of(new RecipeMoldRequest(mold.id(), 10, null)),
                        1L),
                "stage5-molds-" + UUID.randomUUID());

        UUID versionId = productionService.getRecipe(recipe.id()).currentVersion().id();
        ProductionPlanView plan = productionService.planProduction(
                new ProductionPlanRequest(versionId, 10));
        assertTrue(plan.sufficient());
        assertEquals(1, plan.rounds());
        assertEquals(0, plan.surplus());

        ProductionView production = productionService.createProduction(
                new ProductionCreateRequest(versionId, 10, plan.planHash()),
                "stage5-production-" + UUID.randomUUID());
        assertEquals("CONFIRMADA", production.state());
        assertNotNull(production.reservation());

        production = productionService.startProduction(
                production.id(),
                new ProductionStartRequest(production.version()),
                "stage5-start-" + UUID.randomUUID());
        assertEquals("INICIADA", production.state());
        UUID productionId = production.id();
        long productionVersion = production.version();

        ProductionException startedCancel = assertThrows(
                ProductionException.class,
                () -> productionService.cancelProduction(
                        productionId,
                        new ProductionCancelRequest(
                                "Prueba de cancelacion iniciada",
                                null,
                                productionVersion),
                        "stage5-cancel-started-" + UUID.randomUUID()));
        assertEquals("CANCEL_STARTED_PRODUCTION_NOT_APPROVED", startedCancel.code());

        var completion = productionService.completeProduction(
                production.id(),
                new ProductionCompleteRequest(
                        10,
                        List.of(new ProductionBatchRequest(1, 10)),
                        List.of(new ProductionUsageRequest(ingredientId, "1.000")),
                        production.version()),
                "stage5-complete-" + UUID.randomUUID());
        assertEquals("COMPLETADA", completion.production().state());
        assertEquals(1, completion.lots().size());
        assertTrue(completion.costComplete());
    }

    @Test
    void insufficientStockCancelsBeforeStartAndKeepsNoConsumption() {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID productId = insertProduct(tenant, "Torta");
        UUID ingredientId = inventoryService.createIngredient(
                new IngredientCreateRequest(
                        "Azucar", null, KILOGRAM, "0.000", true, false),
                "stage5-ingredient-" + UUID.randomUUID()).id();
        MoldView mold = productionService.createMold(
                new MoldCreateRequest("Molde 5", 5, UNIT, 1),
                "stage5-mold-" + UUID.randomUUID());
        RecipeView recipe = productionService.createRecipe(
                new RecipeCreateRequest(
                        "Torta base",
                        productId,
                        new RecipeVersionCreateRequest(
                                5,
                                null,
                                List.of(new RecipeLineRequest(
                                        ingredientId, "1.000", KILOGRAM, false, 1)))),
                "stage5-recipe-" + UUID.randomUUID());
        productionService.updateRecipeMolds(
                recipe.id(),
                new RecipeMoldsUpdateRequest(
                        List.of(new RecipeMoldRequest(mold.id(), 5, null)),
                        1L),
                "stage5-molds-" + UUID.randomUUID());
        UUID versionId = productionService.getRecipe(recipe.id()).currentVersion().id();
        ProductionPlanView plan = productionService.planProduction(
                new ProductionPlanRequest(versionId, 5));

        assertFalse(plan.sufficient());
        ProductionException insufficient = assertThrows(
                ProductionException.class,
                () -> productionService.createProduction(
                        new ProductionCreateRequest(versionId, 5, plan.planHash()),
                        "stage5-no-stock-" + UUID.randomUUID()));
        assertEquals("INSUFFICIENT_STOCK", insufficient.code());
    }

    @Test
    void twoTenantsCannotReadEachOtherRecipes() {
        Tenant tenantA = tenant();
        authenticate(tenantA);
        UUID productA = insertProduct(tenantA, "Producto A");
        UUID ingredientA = inventoryService.createIngredient(
                new IngredientCreateRequest(
                        "Harina A", null, KILOGRAM, "0.000", true, false),
                "stage5-ingredient-a-" + UUID.randomUUID()).id();
        RecipeView recipeA = productionService.createRecipe(
                new RecipeCreateRequest(
                        "Receta A",
                        productA,
                        new RecipeVersionCreateRequest(
                                1,
                                null,
                                List.of(new RecipeLineRequest(
                                        ingredientA, "1.000", KILOGRAM, false, 1)))),
                "stage5-recipe-a-" + UUID.randomUUID());

        Tenant tenantB = tenant();
        authenticate(tenantB);
        ProductionException notFound = assertThrows(
                ProductionException.class,
                () -> productionService.getRecipe(recipeA.id()));
        assertEquals("TENANT_RESOURCE_NOT_FOUND", notFound.code());
    }

    private UUID insertProduct(Tenant tenant, String name) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO productos
                    (id, tenant_id, nombre, nombre_normalizado, activo)
                VALUES (:id, :tenantId, :name, :normalized, TRUE)
                """)
                .param("id", id)
                .param("tenantId", tenant.tenantId())
                .param("name", name)
                .param("normalized", name.toLowerCase())
                .update();
        return id;
    }

    private Tenant tenant() {
        int index = ACCOUNT_NUMBER.incrementAndGet();
        RegisterResponse registered = identityService.register(
                new RegisterRequest(
                        "Test",
                        "Owner",
                        "production-" + index + "-" + UUID.randomUUID() + "@example.test",
                        "correct horse battery staple",
                        "Reposteria Etapa 5"),
                "production-register-" + UUID.randomUUID(),
                UUID.randomUUID());
        return new Tenant(registered.userId(), registered.businessId());
    }

    private void authenticate(Tenant tenant) {
        IdentityPrincipal principal = new IdentityPrincipal(
                tenant.userId(), tenant.tenantId(), UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_PROPIETARIO"))));
    }

    private record Tenant(UUID userId, UUID tenantId) {
    }
}
