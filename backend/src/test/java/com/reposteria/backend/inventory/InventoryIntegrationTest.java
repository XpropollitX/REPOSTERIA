package com.reposteria.backend.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.reposteria.backend.identity.AuthDtos.RegisterRequest;
import com.reposteria.backend.identity.AuthDtos.RegisterResponse;
import com.reposteria.backend.identity.IdentityPrincipal;
import com.reposteria.backend.identity.IdentityService;
import com.reposteria.backend.inventory.InventoryDtos.CategoryCreateRequest;
import com.reposteria.backend.inventory.InventoryDtos.CategoryUpdateRequest;
import com.reposteria.backend.inventory.InventoryDtos.IngredientCreateRequest;
import com.reposteria.backend.inventory.InventoryDtos.InventoryAdjustmentRequest;
import com.reposteria.backend.inventory.InventoryDtos.OpeningBalanceRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCorrectionLineRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCorrectionRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCreateRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseLineRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchasePaymentRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class InventoryIntegrationTest {

    private static final String TEST_KEY = java.util.Base64.getEncoder()
            .encodeToString(new byte[32]);
    private static final UUID GRAM = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID KILOGRAM = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID MILLILITER = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID LITER = UUID.fromString("00000000-0000-4000-8000-000000000004");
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
    private PurchaseService purchaseService;

    @Autowired
    private UnitConversionService units;

    @Autowired
    private InventoryReservationService reservations;

    @Autowired
    private JdbcClient jdbc;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void convertsOnlyCataloguedDimensionsAndRoundsToThreeDecimalsHalfUp() {
        Tenant tenant = tenant();
        authenticate(tenant);

        assertEquals(new BigDecimal("1.234"),
                units.convert(new BigDecimal("1.234"), KILOGRAM, KILOGRAM));
        assertEquals(new BigDecimal("0.001"),
                units.convert(new BigDecimal("0.500"), GRAM, KILOGRAM));
        assertEquals(new BigDecimal("2000.000"),
                units.convert(new BigDecimal("2.000"), LITER, MILLILITER)
                        .setScale(3));
        InventoryException precisionLoss = assertThrows(
                InventoryException.class,
                () -> units.convert(new BigDecimal("0.001"), GRAM, KILOGRAM));
        assertEquals("CONVERSION_PRECISION_LOSS", precisionLoss.code());
        InventoryException fractionalUnit = assertThrows(
                InventoryException.class,
                () -> units.requireQuantity(new BigDecimal("0.500"), UNIT));
        assertEquals("DISCRETE_UNIT_FRACTION", fractionalUnit.code());
        InventoryException incompatible = assertThrows(
                InventoryException.class,
                () -> units.convert(new BigDecimal("1.000"), KILOGRAM, LITER));
        assertEquals("INCOMPATIBLE_UNITS", incompatible.code());
    }

    @Test
    void openingBalancePreservesUnknownCostAndReplaysIdempotently() {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID ingredientId = ingredient("Harina", KILOGRAM, "0");
        OpeningBalanceRequest opening = new OpeningBalanceRequest(
                ingredientId, "2.000", KILOGRAM, null, true,
                Instant.parse("2026-01-01T10:00:00Z"), "saldo inicial");

        String key = "opening-" + UUID.randomUUID();
        var first = inventoryService.createOpeningBalance(opening, key);
        var replay = inventoryService.createOpeningBalance(opening, key);

        assertNotNull(first.lot());
        assertTrue(first.lot().costUnknown());
        assertNull(first.lot().unitCost());
        assertEquals("2", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().physicalStock());
        assertEquals(1L, count("SELECT count(*) FROM inventarios_iniciales WHERE tenant_id = :tenantId",
                tenant.businessId()));
        assertEquals(first.lot().id(), replay.lot().id());
        InventoryException conflict = assertThrows(
                InventoryException.class,
                () -> inventoryService.createOpeningBalance(
                        new OpeningBalanceRequest(
                                ingredientId, "3.000", KILOGRAM, null, true,
                                Instant.parse("2026-01-01T10:00:00Z"), "saldo inicial"),
                        key));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());

        jdbc.sql("""
                UPDATE claves_idempotencia_negocio
                SET created_at = now() - interval '31 days',
                    expires_at = now() - interval '1 minute'
                WHERE tenant_id = :tenantId AND ruta = '/api/v1/inventory/opening-balances'
                """)
                .param("tenantId", tenant.businessId())
                .update();
        identityService.expireRegistrationResponses();
        InventoryException expired = assertThrows(
                InventoryException.class,
                () -> inventoryService.createOpeningBalance(opening, key));
        assertEquals("IDEMPOTENCY_RESULT_EXPIRED", expired.code());
        assertEquals(1L, count("SELECT count(*) FROM inventarios_iniciales WHERE tenant_id = :tenantId",
                tenant.businessId()));
    }

    @Test
    void duplicateIngredientRequiresExplicitConfirmation() {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID ingredientId = ingredient("Harina", KILOGRAM, "0");

        InventoryException warning = assertThrows(
                InventoryException.class,
                () -> inventoryService.createIngredient(
                        new IngredientCreateRequest(" harina ", null, KILOGRAM, "0", true, false),
                        "possible-duplicate-" + UUID.randomUUID()));
        assertEquals("POSSIBLE_DUPLICATE", warning.code());
        var confirmed = inventoryService.createIngredient(
                new IngredientCreateRequest(" harina ", null, KILOGRAM, "0", true, true),
                "confirmed-duplicate-" + UUID.randomUUID());
        assertNotEquals(ingredientId, confirmed.id());
        assertEquals(2L, count("""
                SELECT count(*) FROM ingredientes
                WHERE tenant_id = :tenantId AND nombre_normalizado = 'harina'
                """, tenant.businessId()));
    }

    @Test
    void categoriesAreTenantScopedAndLowStockAlertsUseAvailableQuantity() {
        Tenant tenant = tenant();
        authenticate(tenant);
        var category = inventoryService.createCategory(
                new CategoryCreateRequest("Secos"),
                "category-" + UUID.randomUUID());
        UUID ingredientId = inventoryService.createIngredient(
                new IngredientCreateRequest(
                        "Harina para alerta", category.id(), KILOGRAM, "1.000", true, false),
                "alert-ingredient-" + UUID.randomUUID()).id();
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "1.000", KILOGRAM, null, true,
                        Instant.parse("2026-01-01T10:00:00Z"), null),
                "alert-opening-" + UUID.randomUUID());

        var alerts = inventoryService.listAlerts(
                "LOW_STOCK", ingredientId, 0, 25, "available,asc");
        assertEquals(1, alerts.items().size());
        assertEquals("1", alerts.items().get(0).available());

        var updated = inventoryService.updateCategory(
                category.id(), new CategoryUpdateRequest("Almacén", null, category.version()));
        assertEquals("Almacén", updated.name());
        assertEquals(1L, updated.version());
    }

    @Test
    void fifoAdjustmentNeverConsumesReservedOrCreatesNegativeStock() {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID ingredientId = ingredient("Azucar", KILOGRAM, "0");
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "2.000", KILOGRAM, null, true,
                        Instant.parse("2026-01-01T10:00:00Z"), "lote desconocido"),
                "opening-old-" + UUID.randomUUID());
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "5.000", KILOGRAM, "3.000000", false,
                        Instant.parse("2026-01-02T10:00:00Z"), "lote conocido"),
                "opening-new-" + UUID.randomUUID());

        InventoryAdjustmentRequest adjustment = new InventoryAdjustmentRequest(
                ingredientId, null, "-3.000", KILOGRAM, "conteo físico", null);
        inventoryService.createAdjustment(adjustment, "adjust-" + UUID.randomUUID());
        assertEquals(1L, count("""
                SELECT count(*) FROM registros_auditoria_negocio
                WHERE tenant_id = :tenantId AND recurso_id = :resourceId
                  AND accion = 'INVENTORY_ADJUSTED'
                """, tenant.businessId(), "resourceId", ingredientId));
        List<MovementLot> consumed = jdbc.sql("""
                SELECT lote_id, cantidad_delta
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId
                  AND tipo = 'AJUSTE_NEGATIVO'
                ORDER BY ocurrido_at, id
                """)
                .param("tenantId", tenant.businessId())
                .param("ingredientId", ingredientId)
                .query((rs, rowNum) -> new MovementLot(
                        rs.getObject("lote_id", UUID.class),
                        rs.getBigDecimal("cantidad_delta")))
                .list();
        assertEquals(2, consumed.size());
        assertEquals(new BigDecimal("-2.000"), consumed.get(0).delta());
        assertEquals(new BigDecimal("-1.000"), consumed.get(1).delta());
        assertEquals("4", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().physicalStock());

        InventoryException insufficient = assertThrows(
                InventoryException.class,
                () -> inventoryService.createAdjustment(
                        new InventoryAdjustmentRequest(
                                ingredientId, null, "-5.000", KILOGRAM, "conteo", null),
                        "adjust-insufficient-" + UUID.randomUUID()));
        assertEquals("INSUFFICIENT_STOCK", insufficient.code());
        assertEquals("4", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().physicalStock());
    }

    @Test
    void reservationsAreFifoAtomicAndConsumptionChangesTheLedger() {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID ingredientId = ingredient("Mantequilla", KILOGRAM, "0");
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "2.000", KILOGRAM, null, true,
                        Instant.parse("2026-01-01T10:00:00Z"), null),
                "reserve-opening-old-" + UUID.randomUUID());
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "5.000", KILOGRAM, "4.000000", false,
                        Instant.parse("2026-01-02T10:00:00Z"), null),
                "reserve-opening-new-" + UUID.randomUUID());

        UUID firstOperation = UUID.randomUUID();
        var reservation = reservations.reserve(firstOperation, Map.of(
                ingredientId, new BigDecimal("3.000")));
        assertEquals("3", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().reserved());
        assertEquals(2, reservation.lines().size());

        InventoryException insufficient = assertThrows(
                InventoryException.class,
                () -> reservations.reserve(UUID.randomUUID(), Map.of(
                        ingredientId, new BigDecimal("5.000"))));
        assertEquals("INSUFFICIENT_STOCK", insufficient.code());
        assertEquals(1L, count("SELECT count(*) FROM reservas_insumos WHERE tenant_id = :tenantId",
                tenant.businessId()));

        reservations.consume(firstOperation, Map.of(ingredientId, new BigDecimal("2.000")));
        List<MovementLot> consumedLots = jdbc.sql("""
                SELECT m.lote_id, m.cantidad_delta
                FROM movimientos_ingredientes m
                JOIN lotes_ingredientes l
                  ON l.tenant_id = m.tenant_id AND l.id = m.lote_id
                WHERE m.tenant_id = :tenantId AND m.referencia_tipo = 'PRODUCCION'
                  AND m.referencia_id = :operationId AND m.tipo = 'CONSUMO'
                ORDER BY l.fecha_ingreso, l.id
                """)
                .param("tenantId", tenant.businessId())
                .param("operationId", firstOperation)
                .query((rs, rowNum) -> new MovementLot(
                        rs.getObject("lote_id", UUID.class),
                        rs.getBigDecimal("cantidad_delta")))
                .list();
        assertEquals(1, consumedLots.size());
        assertEquals(new BigDecimal("-2.000"), consumedLots.get(0).delta());
        assertTrue(consumedLots.get(0).lotId().equals(
                jdbc.sql("""
                        SELECT id FROM lotes_ingredientes
                        WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId
                        ORDER BY fecha_ingreso, id LIMIT 1
                        """)
                        .param("tenantId", tenant.businessId())
                        .param("ingredientId", ingredientId)
                        .query(UUID.class)
                        .single()));
        assertEquals("5", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().physicalStock());
        assertEquals("0", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().reserved());
        assertEquals(2L, count("""
                SELECT count(*) FROM eventos_reserva_insumos
                WHERE tenant_id = :tenantId AND reserva_id = :reservationId
                  AND tipo IN ('CONSUMIR', 'LIBERAR')
                """, tenant.businessId(), "reservationId", reservation.id()));
        UUID consumedLotId = consumedLots.get(0).lotId();
        List<UUID> reversals = reservations.reverseConsumption(
                firstOperation, consumedLotId, new BigDecimal("1.000"), "reversal after correction");
        assertEquals(1, reversals.size());
        assertEquals("6", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().physicalStock());
        UUID releaseOperation = UUID.randomUUID();
        reservations.reserve(releaseOperation, Map.of(ingredientId, new BigDecimal("1.000")));
        reservations.release(releaseOperation, "operation cancelled");
        assertEquals("0", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().reserved());
    }

    @Test
    void purchasesCreateOneLotPerLineAndCorrectionsProtectConsumedHistory() {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID flourId = ingredient("Harina de compra", KILOGRAM, "0");
        UUID sugarId = ingredient("Azucar de compra", KILOGRAM, "0");
        PurchaseCreateRequest request = new PurchaseCreateRequest(
                Instant.parse("2026-02-01T10:00:00Z"),
                "Proveedor",
                List.of(
                        new PurchaseLineRequest(flourId, "5.000", KILOGRAM, "2.000000", "10.00"),
                        new PurchaseLineRequest(sugarId, "2.000", KILOGRAM, "3.000000", "6.00")),
                new PurchasePaymentRequest("YAPE", "operacion-1"),
                "compra semanal");
        var purchase = purchaseService.createPurchase(request, "purchase-" + UUID.randomUUID());

        assertEquals(2, purchase.lines().size());
        assertEquals(2, purchase.lots().size());
        assertEquals("16.00", purchase.purchase().total());
        assertEquals(2L, count("""
                SELECT count(*) FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId AND referencia_tipo = 'COMPRA_DETALLE'
                """, tenant.businessId()));
        assertEquals(2L, count("""
                SELECT count(*) FROM historial_precios_compra
                WHERE tenant_id = :tenantId
                """, tenant.businessId()));

        UUID lineId = purchase.lines().stream()
                .filter(line -> line.ingredientId().equals(flourId))
                .findFirst()
                .orElseThrow()
                .id();
        UUID productionId = UUID.randomUUID();
        reservations.reserve(productionId, Map.of(flourId, new BigDecimal("3.000")));
        reservations.consume(productionId, Map.of(flourId, new BigDecimal("2.000")));
        PurchaseCorrectionRequest excessive = new PurchaseCorrectionRequest(
                "cantidad recibida incorrecta",
                List.of(new PurchaseCorrectionLineRequest(lineId, "-4.000")),
                null);
        InventoryException rejected = assertThrows(
                InventoryException.class,
                () -> purchaseService.correctPurchase(
                        purchase.purchase().id(), excessive, "correction-excess-" + UUID.randomUUID()));
        assertEquals("CORRECTION_EXCEEDS_REMAINING_STOCK", rejected.code());

        BigDecimal historicalCost = jdbc.sql("""
                SELECT costo_unitario_snapshot
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId AND referencia_tipo = 'PRODUCCION'
                  AND referencia_id = :operationId AND tipo = 'CONSUMO'
                """)
                .param("tenantId", tenant.businessId())
                .param("operationId", productionId)
                .query(BigDecimal.class)
                .single();
        PurchaseCorrectionRequest valid = new PurchaseCorrectionRequest(
                "ajuste al remanente",
                List.of(new PurchaseCorrectionLineRequest(lineId, "-2.000")),
                null);
        var correction = purchaseService.correctPurchase(
                purchase.purchase().id(), valid, "correction-valid-" + UUID.randomUUID());
        assertEquals(1, correction.movementIds().size());
        assertEquals("1", inventoryService.getIngredientDetail(flourId)
                .ingredient().physicalStock());
        assertEquals(new BigDecimal("2.000000"), historicalCost);
        assertEquals(1L, count("""
                SELECT count(*) FROM correcciones_compras
                WHERE tenant_id = :tenantId AND compra_id = :purchaseId
                """, tenant.businessId(), "purchaseId", purchase.purchase().id()));
        assertThrows(DataAccessException.class, () -> jdbc.sql("""
                UPDATE movimientos_ingredientes
                SET cantidad_delta = 0
                WHERE tenant_id = :tenantId AND id = :movementId
                """)
                .param("tenantId", tenant.businessId())
                .param("movementId", correction.movementIds().get(0))
                .update());
    }

    @Test
    void tenantCannotReadOrChangeAnotherTenantsIngredient() {
        Tenant owner = tenant();
        authenticate(owner);
        UUID ingredientId = ingredient("Privado", KILOGRAM, "0");
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "3.000", KILOGRAM, null, true, Instant.now(), null),
                "private-opening-" + UUID.randomUUID());

        Tenant other = tenant();
        authenticate(other);
        InventoryException hidden = assertThrows(
                InventoryException.class,
                () -> inventoryService.getIngredientDetail(ingredientId));
        assertEquals(HttpStatus.NOT_FOUND, hidden.status());
        InventoryException deniedMutation = assertThrows(
                InventoryException.class,
                () -> inventoryService.createAdjustment(
                        new InventoryAdjustmentRequest(
                                ingredientId, null, "-1.000", KILOGRAM, "cross tenant", null),
                        "cross-tenant-" + UUID.randomUUID()));
        assertEquals(HttpStatus.NOT_FOUND, deniedMutation.status());

        authenticate(owner);
        assertEquals("3", inventoryService.getIngredientDetail(ingredientId)
                .ingredient().physicalStock());
    }

    @Test
    void concurrentAdjustmentsCannotOverspendTheSameStock() throws Exception {
        Tenant tenant = tenant();
        authenticate(tenant);
        UUID ingredientId = ingredient("Concurrencia", KILOGRAM, "0");
        inventoryService.createOpeningBalance(
                new OpeningBalanceRequest(
                        ingredientId, "5.000", KILOGRAM, null, true, Instant.now(), null),
                "concurrency-opening-" + UUID.randomUUID());

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = executor.submit(() -> concurrentAdjustment(
                    tenant, ingredientId, start, "concurrent-a-" + UUID.randomUUID()));
            Future<Boolean> second = executor.submit(() -> concurrentAdjustment(
                    tenant, ingredientId, start, "concurrent-b-" + UUID.randomUUID()));
            start.countDown();
            assertNotEquals(first.get(), second.get());
            assertEquals("1", inventoryService.getIngredientDetail(ingredientId)
                    .ingredient().physicalStock());
        } finally {
            executor.shutdownNow();
        }
    }

    private boolean concurrentAdjustment(
            Tenant tenant,
            UUID ingredientId,
            CountDownLatch start,
            String idempotencyKey) throws Exception {
        authenticate(tenant);
        start.await();
        try {
            inventoryService.createAdjustment(
                    new InventoryAdjustmentRequest(
                            ingredientId, null, "-4.000", KILOGRAM, "concurrent count", null),
                    idempotencyKey);
            return true;
        } catch (InventoryException exception) {
            assertEquals("INSUFFICIENT_STOCK", exception.code());
            return false;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private UUID ingredient(String name, UUID unitId, String minimum) {
        var result = inventoryService.createIngredient(
                new IngredientCreateRequest(name, null, unitId, minimum, true, false),
                "ingredient-" + UUID.randomUUID());
        return result.id();
    }

    private Tenant tenant() {
        int index = ACCOUNT_NUMBER.incrementAndGet();
        RegisterResponse registered = identityService.register(
                new RegisterRequest(
                        "Test",
                        "Owner",
                        "inventory-" + index + "-" + UUID.randomUUID() + "@example.test",
                        "correct horse battery staple",
                        "Panaderia de prueba"),
                "inventory-register-" + UUID.randomUUID(),
                UUID.randomUUID());
        return new Tenant(registered.userId(), registered.businessId());
    }

    private void authenticate(Tenant tenant) {
        IdentityPrincipal principal = new IdentityPrincipal(
                tenant.userId(), tenant.businessId(), UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_PROPIETARIO"))));
    }

    private long count(String sql, UUID tenantId) {
        return jdbc.sql(sql)
                .param("tenantId", tenantId)
                .query(Long.class)
                .single();
    }

    private long count(String sql, UUID tenantId, String parameter, UUID value) {
        return jdbc.sql(sql)
                .param("tenantId", tenantId)
                .param(parameter, value)
                .query(Long.class)
                .single();
    }

    private record Tenant(UUID userId, UUID businessId) {
    }

    private record MovementLot(UUID lotId, BigDecimal delta) {
    }

}
