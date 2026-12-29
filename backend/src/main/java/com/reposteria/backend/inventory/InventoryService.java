package com.reposteria.backend.inventory;

import com.reposteria.backend.identity.IdentityCrypto;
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
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.reposteria.backend.inventory.InventorySupport.decimal;
import static com.reposteria.backend.inventory.InventorySupport.decimalOrNull;
import static com.reposteria.backend.inventory.InventorySupport.decimalRequired;
import static com.reposteria.backend.inventory.InventorySupport.money;
import static com.reposteria.backend.inventory.InventorySupport.normalizeName;
import static com.reposteria.backend.inventory.InventorySupport.notFound;

@Service
public class InventoryService {

    private static final int QUANTITY_SCALE = 3;
    private static final int COST_SCALE = 6;
    private static final int DEFAULT_PAGE_SIZE = 25;
    private static final int MAX_PAGE_SIZE = 100;

    private final JdbcClient jdbc;
    private final InventorySupport support;
    private final UnitConversionService units;
    private final IdentityCrypto crypto;

    public InventoryService(
            JdbcClient jdbc,
            InventorySupport support,
            UnitConversionService units,
            IdentityCrypto crypto) {
        this.jdbc = jdbc;
        this.support = support;
        this.units = units;
        this.crypto = crypto;
    }

    @Transactional(readOnly = true)
    public List<UnitView> listUnits() {
        support.requireOwner(false);
        return units.listUnits();
    }

    @Transactional(readOnly = true)
    public PageResponse<CategoryView> listCategories(int page, int size, String sort) {
        support.requireOwner(false);
        Page pageSpec = page(page, size, sort, Map.of(
                "name", "nombre_normalizado",
                "createdAt", "created_at",
                "active", "activa"));
        UUID tenantId = support.tenantId();
        long total = jdbc.sql("""
                SELECT count(*) FROM categorias_ingredientes WHERE tenant_id = :tenantId
                """)
                .param("tenantId", tenantId)
                .query(Long.class)
                .single();
        List<CategoryView> items = jdbc.sql("""
                SELECT id, nombre, activa, version
                FROM categorias_ingredientes
                WHERE tenant_id = :tenantId
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(pageSpec.sortColumn(), pageSpec.direction()))
                .param("tenantId", tenantId)
                .param("limit", pageSpec.size())
                .param("offset", pageSpec.offset())
                .query((rs, rowNum) -> new CategoryView(
                        rs.getObject("id", UUID.class),
                        rs.getString("nombre"),
                        rs.getBoolean("activa"),
                        rs.getLong("version")))
                .list();
        return pageResponse(items, pageSpec, total);
    }

    @Transactional
    public CategoryView createCategory(CategoryCreateRequest request, String idempotencyKey) {
        support.requireOwner(true);
        return support.idempotent(
                "/api/v1/ingredient-categories",
                idempotencyKey,
                request,
                CategoryView.class,
                () -> createCategoryOnce(request));
    }

    private CategoryView createCategoryOnce(CategoryCreateRequest request) {
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        UUID id = crypto.uuid();
        String normalized = normalizeName(request.name());
        try {
            jdbc.sql("""
                    INSERT INTO categorias_ingredientes
                        (id, tenant_id, nombre, nombre_normalizado)
                    VALUES (:id, :tenantId, :name, :normalized)
                    """)
                    .param("id", id)
                    .param("tenantId", tenantId)
                    .param("name", request.name().trim())
                    .param("normalized", normalized)
                    .update();
        } catch (DataIntegrityViolationException exception) {
            throw new InventoryException(
                    HttpStatus.CONFLICT, "CATEGORY_ALREADY_EXISTS", "A category with this name already exists");
        }
        CategoryView result = new CategoryView(id, request.name().trim(), true, 0);
        support.audit(
                tenantId, actorId, "INGREDIENT_CATEGORY_CREATED", "INGREDIENT_CATEGORY",
                id, id, null, result, null);
        return result;
    }

    @Transactional
    public CategoryView updateCategory(UUID categoryId, CategoryUpdateRequest request) {
        support.requireOwner(true);
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        CategoryView before = jdbc.sql("""
                SELECT id, nombre, activa, version
                FROM categorias_ingredientes
                WHERE tenant_id = :tenantId AND id = :categoryId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("categoryId", categoryId)
                .query((rs, rowNum) -> new CategoryView(
                        rs.getObject("id", UUID.class),
                        rs.getString("nombre"),
                        rs.getBoolean("activa"),
                        rs.getLong("version")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Ingredient category was not found"));
        if (before.version() != request.version()) {
            throw versionConflict();
        }
        if (request.name() == null && request.active() == null) {
            throw new InventoryException(
                    HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "At least one category field is required");
        }
        String name = request.name() == null ? before.name() : request.name().trim();
        boolean active = request.active() == null ? before.active() : request.active();
        try {
            jdbc.sql("""
                    UPDATE categorias_ingredientes
                    SET nombre = :name, nombre_normalizado = :normalized, activa = :active,
                        version = version + 1, updated_at = now()
                    WHERE tenant_id = :tenantId AND id = :categoryId AND version = :version
                    """)
                    .param("name", name)
                    .param("normalized", normalizeName(name))
                    .param("active", active)
                    .param("tenantId", tenantId)
                    .param("categoryId", categoryId)
                    .param("version", request.version())
                    .update();
        } catch (DataIntegrityViolationException exception) {
            throw new InventoryException(
                    HttpStatus.CONFLICT, "CATEGORY_ALREADY_EXISTS", "A category with this name already exists");
        }
        CategoryView after = new CategoryView(categoryId, name, active, before.version() + 1);
        support.audit(
                tenantId, actorId, "INGREDIENT_CATEGORY_UPDATED", "INGREDIENT_CATEGORY",
                categoryId, crypto.uuid(), before, after, null);
        return after;
    }

    @Transactional(readOnly = true)
    public PageResponse<IngredientView> listIngredients(
            String query,
            UUID categoryId,
            Boolean active,
            Boolean lowStock,
            int page,
            int size,
            String sort) {
        support.requireOwner(false);
        Page pageSpec = page(page, size, sort, Map.of(
                "name", "nombre_normalizado",
                "createdAt", "created_at",
                "stock", "available",
                "minimumStock", "stock_minimo"));
        UUID tenantId = support.tenantId();
        String normalizedQuery = query == null || query.isBlank() ? null : normalizeName(query);
        String source = ingredientQuerySource();
        String conditions = """
                WHERE tenant_id = :tenantId
                  AND (CAST(:q AS text) IS NULL OR nombre_normalizado LIKE :q)
                  AND (CAST(:categoryId AS uuid) IS NULL OR categoria_id = :categoryId)
                  AND (CAST(:active AS boolean) IS NULL OR activo = :active)
                  AND (CAST(:lowStock AS boolean) IS NULL OR :lowStock = FALSE OR available <= stock_minimo)
                """;
        var countStatement = jdbc.sql("SELECT count(*) FROM (" + source + ") ingredient_rows " + conditions)
                .param("tenantId", tenantId)
                .param("q", normalizedQuery == null ? null : "%" + normalizedQuery + "%")
                .param("categoryId", categoryId)
                .param("active", active)
                .param("lowStock", lowStock);
        long total = countStatement.query(Long.class).single();

        String orderColumn = "stock".equals(pageSpec.sortField()) ? "available" : pageSpec.sortColumn();
        List<IngredientView> items = jdbc.sql("""
                SELECT id, nombre, categoria_id, categoria_nombre, unidad_inventario_id,
                       stock_minimo, activo, version, physical, reserved, available, created_at
                FROM (%s) ingredient_rows
                %s
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(source, conditions, orderColumn, pageSpec.direction()))
                .param("tenantId", tenantId)
                .param("q", normalizedQuery == null ? null : "%" + normalizedQuery + "%")
                .param("categoryId", categoryId)
                .param("active", active)
                .param("lowStock", lowStock)
                .param("limit", pageSpec.size())
                .param("offset", pageSpec.offset())
                .query((rs, rowNum) -> ingredientView(rs))
                .list();
        return pageResponse(items, pageSpec, total);
    }

    @Transactional
    public IngredientView createIngredient(IngredientCreateRequest request, String idempotencyKey) {
        support.requireOwner(true);
        return support.idempotent(
                "/api/v1/ingredients",
                idempotencyKey,
                request,
                IngredientView.class,
                () -> createIngredientOnce(request));
    }

    private IngredientView createIngredientOnce(IngredientCreateRequest request) {
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        String name = request.name().trim();
        String normalized = normalizeName(name);
        lockName(tenantId, normalized);
        units.requireUnit(request.inventoryUnitId());
        validateQuantity(decimalRequired(request.minimumStock(), "minimumStock"), request.inventoryUnitId());
        if (request.categoryId() != null) {
            requireCategory(tenantId, request.categoryId());
        }
        List<Map<String, Object>> duplicates = jdbc.sql("""
                SELECT id, nombre FROM ingredientes
                WHERE tenant_id = :tenantId AND nombre_normalizado = :normalized
                ORDER BY id LIMIT 10
                """)
                .param("tenantId", tenantId)
                .param("normalized", normalized)
                .query((rs, rowNum) -> Map.<String, Object>of(
                        "id", rs.getObject("id", UUID.class),
                        "name", rs.getString("nombre")))
                .list();
        if (!duplicates.isEmpty() && !request.confirmPossibleDuplicate()) {
            throw new InventoryException(
                    HttpStatus.CONFLICT,
                    "POSSIBLE_DUPLICATE",
                    "Confirm creation explicitly if this is a separate ingredient",
                    Map.of("possibleDuplicates", duplicates));
        }

        UUID id = crypto.uuid();
        jdbc.sql("""
                INSERT INTO ingredientes
                    (id, tenant_id, categoria_id, nombre, nombre_normalizado,
                     unidad_inventario_id, stock_minimo, activo)
                VALUES (:id, :tenantId, :categoryId, :name, :normalized,
                        :unitId, :minimumStock, :active)
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("categoryId", request.categoryId())
                .param("name", name)
                .param("normalized", normalized)
                .param("unitId", request.inventoryUnitId())
                .param("minimumStock", decimalRequired(request.minimumStock(), "minimumStock"))
                .param("active", request.active() == null || request.active())
                .update();
        IngredientView result = getIngredient(tenantId, id);
        support.audit(
                tenantId, actorId, "INGREDIENT_CREATED", "INGREDIENT",
                id, id, null, result, null);
        return result;
    }

    @Transactional
    public IngredientView updateIngredient(UUID ingredientId, IngredientUpdateRequest request) {
        support.requireOwner(true);
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        support.lockIngredient(tenantId, ingredientId);
        IngredientView before = getIngredient(tenantId, ingredientId);
        if (before.version() != request.version()) {
            throw versionConflict();
        }
        if (request.name() == null && request.categoryId() == null
                && request.inventoryUnitId() == null && request.minimumStock() == null
                && request.active() == null) {
            throw new InventoryException(
                    HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "At least one ingredient field is required");
        }
        String name = request.name() == null ? before.name() : request.name().trim();
        String normalized = normalizeName(name);
        if (!normalized.equals(normalizeName(before.name()))) {
            lockName(tenantId, normalized);
            long matches = jdbc.sql("""
                    SELECT count(*) FROM ingredientes
                    WHERE tenant_id = :tenantId AND nombre_normalizado = :normalized AND id <> :ingredientId
                    """)
                    .param("tenantId", tenantId)
                    .param("normalized", normalized)
                    .param("ingredientId", ingredientId)
                    .query(Long.class)
                    .single();
            if (matches > 0 && !request.confirmPossibleDuplicate()) {
                throw new InventoryException(
                        HttpStatus.CONFLICT,
                        "POSSIBLE_DUPLICATE",
                        "Confirm the update explicitly if this is a separate ingredient");
            }
        }
        UUID unitId = request.inventoryUnitId() == null
                ? before.inventoryUnit().id()
                : request.inventoryUnitId();
        units.requireUnit(unitId);
        if (!unitId.equals(before.inventoryUnit().id())) {
            BigDecimal stock = support.physicalBalance(tenantId, ingredientId);
            BigDecimal reserved = support.reservedBalance(tenantId, ingredientId);
            if (stock.signum() != 0 || reserved.signum() != 0) {
                throw new InventoryException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "UNIT_CHANGE_WITH_STOCK",
                        "Inventory unit cannot change while stock or reservations remain");
            }
        }
        if (request.categoryId() != null) {
            requireCategory(tenantId, request.categoryId());
        }
        BigDecimal minimum = request.minimumStock() == null
                ? decimalRequired(before.minimumStock(), "minimumStock")
                : decimalRequired(request.minimumStock(), "minimumStock");
        validateQuantity(minimum, unitId);
        boolean active = request.active() == null ? before.active() : request.active();
        jdbc.sql("""
                UPDATE ingredientes
                SET nombre = :name,
                    nombre_normalizado = :normalized,
                    categoria_id = COALESCE(:categoryId, categoria_id),
                    unidad_inventario_id = :unitId,
                    stock_minimo = :minimumStock,
                    activo = :active,
                    version = version + 1,
                    updated_at = now()
                WHERE tenant_id = :tenantId AND id = :ingredientId AND version = :version
                """)
                .param("name", name)
                .param("normalized", normalized)
                .param("categoryId", request.categoryId())
                .param("unitId", unitId)
                .param("minimumStock", minimum)
                .param("active", active)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("version", request.version())
                .update();
        IngredientView after = getIngredient(tenantId, ingredientId);
        support.audit(
                tenantId, actorId, "INGREDIENT_UPDATED", "INGREDIENT",
                ingredientId, crypto.uuid(), before, after, null);
        return after;
    }

    @Transactional(readOnly = true)
    public IngredientDetailView getIngredientDetail(UUID ingredientId) {
        support.requireOwner(false);
        UUID tenantId = support.tenantId();
        IngredientView ingredient = getIngredient(tenantId, ingredientId);
        boolean incomplete = jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1
                    FROM lotes_ingredientes l
                    WHERE l.tenant_id = :tenantId
                      AND l.ingrediente_id = :ingredientId
                      AND l.costo_desconocido = TRUE
                      AND (SELECT COALESCE(SUM(m.cantidad_delta), 0)
                           FROM movimientos_ingredientes m
                           WHERE m.tenant_id = l.tenant_id AND m.lote_id = l.id) > 0
                )
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query(Boolean.class)
                .single();
        return new IngredientDetailView(ingredient, incomplete ? "INCOMPLETE" : "COMPLETE");
    }

    @Transactional(readOnly = true)
    public PageResponse<IngredientLotView> listLots(
            UUID ingredientId,
            String state,
            Instant asOf,
            int page,
            int size,
            String sort) {
        support.requireOwner(false);
        UUID tenantId = support.tenantId();
        getIngredient(tenantId, ingredientId);
        Page pageSpec = page(page, size, sort, Map.of(
                "receivedAt", "fecha_ingreso",
                "origin", "tipo_origen",
                "remaining", "remaining"));
        String normalizedState = state == null || state.isBlank() ? null : state.toUpperCase(Locale.ROOT);
        if (normalizedState != null && !List.of("AVAILABLE", "DEPLETED").contains(normalizedState)) {
            throw validation("Unsupported lot state filter");
        }
        Timestamp asOfTimestamp = asOf == null ? null : Timestamp.from(asOf);
        String source = """
                SELECT l.id, l.tipo_origen, l.fecha_ingreso, l.cantidad_inicial,
                       l.costo_unitario, l.costo_desconocido, l.referencia,
                       l.unidad_compra_id, l.cantidad_compra, i.unidad_inventario_id,
                       COALESCE((SELECT SUM(m.cantidad_delta) FROM movimientos_ingredientes m
                                 WHERE m.tenant_id = l.tenant_id AND m.lote_id = l.id
                                   AND (CAST(:asOf AS timestamptz) IS NULL OR m.ocurrido_at <= :asOf)), 0) AS remaining,
                       COALESCE((SELECT SUM(CASE WHEN e.tipo = 'RESERVAR' THEN e.cantidad ELSE -e.cantidad END)
                                 FROM eventos_reserva_insumos e
                                 JOIN reservas_insumos_detalle d
                                   ON d.tenant_id = e.tenant_id AND d.id = e.reserva_detalle_id
                                 WHERE e.tenant_id = l.tenant_id AND d.lote_id = l.id
                                   AND (CAST(:asOf AS timestamptz) IS NULL OR e.ocurrido_at <= :asOf)), 0) AS reserved
                FROM lotes_ingredientes l
                JOIN ingredientes i ON i.tenant_id = l.tenant_id AND i.id = l.ingrediente_id
                WHERE l.tenant_id = :tenantId AND l.ingrediente_id = :ingredientId
                  AND (CAST(:asOf AS timestamptz) IS NULL OR l.fecha_ingreso <= :asOf)
                """;
        String filter = """
                WHERE (CAST(:state AS text) IS NULL
                       OR (:state = 'AVAILABLE' AND remaining - reserved > 0)
                       OR (:state = 'DEPLETED' AND remaining - reserved <= 0))
                """;
        long total = jdbc.sql("SELECT count(*) FROM (" + source + ") lots " + filter)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("asOf", asOfTimestamp)
                .param("state", normalizedState)
                .query(Long.class)
                .single();
        String orderColumn = "remaining".equals(pageSpec.sortColumn()) ? "remaining" : pageSpec.sortColumn();
        List<IngredientLotView> items = jdbc.sql("""
                SELECT * FROM (%s) lots
                %s
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(source, filter, orderColumn, pageSpec.direction()))
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("asOf", asOfTimestamp)
                .param("state", normalizedState)
                .param("limit", pageSpec.size())
                .param("offset", pageSpec.offset())
                .query((rs, rowNum) -> lotView(rs))
                .list();
        return pageResponse(items, pageSpec, total);
    }

    @Transactional(readOnly = true)
    public PageResponse<MovementView> listMovements(
            UUID ingredientId,
            Instant from,
            Instant to,
            String type,
            UUID lotId,
            int page,
            int size,
            String sort) {
        support.requireOwner(false);
        UUID tenantId = support.tenantId();
        getIngredient(tenantId, ingredientId);
        if (from != null && to != null && from.isAfter(to)) {
            throw validation("The from date must not be after the to date");
        }
        Page pageSpec = page(page, size, sort, Map.of(
                "occurredAt", "ocurrido_at",
                "type", "tipo",
                "quantity", "cantidad_delta"));
        String filter = """
                tenant_id = :tenantId AND ingrediente_id = :ingredientId
                AND (CAST(:from AS timestamptz) IS NULL OR ocurrido_at >= :from)
                AND (CAST(:to AS timestamptz) IS NULL OR ocurrido_at <= :to)
                AND (CAST(:type AS text) IS NULL OR tipo = :type)
                AND (CAST(:lotId AS uuid) IS NULL OR lote_id = :lotId)
                """;
        long total = jdbc.sql("SELECT count(*) FROM movimientos_ingredientes WHERE " + filter)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("from", from == null ? null : Timestamp.from(from))
                .param("to", to == null ? null : Timestamp.from(to))
                .param("type", type == null || type.isBlank() ? null : type.toUpperCase(Locale.ROOT))
                .param("lotId", lotId)
                .query(Long.class)
                .single();
        List<UUID> movementIds = jdbc.sql("""
                SELECT id FROM movimientos_ingredientes
                WHERE %s
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(filter, pageSpec.sortColumn(), pageSpec.direction()))
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("from", from == null ? null : Timestamp.from(from))
                .param("to", to == null ? null : Timestamp.from(to))
                .param("type", type == null || type.isBlank() ? null : type.toUpperCase(Locale.ROOT))
                .param("lotId", lotId)
                .param("limit", pageSpec.size())
                .param("offset", pageSpec.offset())
                .query(UUID.class)
                .list();
        List<MovementView> items = movementIds.stream()
                .map(id -> support.movementView(tenantId, id, units))
                .toList();
        return pageResponse(items, pageSpec, total);
    }

    private IngredientView getIngredient(UUID tenantId, UUID ingredientId) {
        return jdbc.sql("""
                SELECT * FROM (%s) ingredient_rows
                WHERE tenant_id = :tenantId AND id = :ingredientId
                """.formatted(ingredientQuerySource()))
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query((rs, rowNum) -> ingredientView(rs))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Ingredient was not found"));
    }

    private String ingredientQuerySource() {
        return """
                SELECT i.tenant_id, i.id, i.nombre, i.categoria_id, c.nombre AS categoria_nombre,
                       i.unidad_inventario_id, i.stock_minimo, i.activo, i.version, i.created_at,
                       COALESCE((SELECT SUM(m.cantidad_delta)
                                 FROM movimientos_ingredientes m
                                 WHERE m.tenant_id = i.tenant_id AND m.ingrediente_id = i.id), 0) AS physical,
                       COALESCE((SELECT SUM(CASE WHEN e.tipo = 'RESERVAR' THEN e.cantidad ELSE -e.cantidad END)
                                 FROM eventos_reserva_insumos e
                                 JOIN reservas_insumos r
                                   ON r.tenant_id = e.tenant_id AND r.id = e.reserva_id
                                 JOIN reservas_insumos_detalle d
                                   ON d.tenant_id = e.tenant_id AND d.id = e.reserva_detalle_id
                                 WHERE e.tenant_id = i.tenant_id
                                   AND d.ingrediente_id = i.id
                                   AND r.estado = 'ACTIVA'), 0) AS reserved,
                       COALESCE((SELECT SUM(m.cantidad_delta)
                                 FROM movimientos_ingredientes m
                                 WHERE m.tenant_id = i.tenant_id AND m.ingrediente_id = i.id), 0)
                       - COALESCE((SELECT SUM(CASE WHEN e.tipo = 'RESERVAR' THEN e.cantidad ELSE -e.cantidad END)
                                   FROM eventos_reserva_insumos e
                                   JOIN reservas_insumos r
                                     ON r.tenant_id = e.tenant_id AND r.id = e.reserva_id
                                   JOIN reservas_insumos_detalle d
                                     ON d.tenant_id = e.tenant_id AND d.id = e.reserva_detalle_id
                                   WHERE e.tenant_id = i.tenant_id
                                     AND d.ingrediente_id = i.id
                                     AND r.estado = 'ACTIVA'), 0) AS available
                FROM ingredientes i
                LEFT JOIN categorias_ingredientes c
                  ON c.tenant_id = i.tenant_id AND c.id = i.categoria_id
                """;
    }

    private IngredientView ingredientView(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new IngredientView(
                rs.getObject("id", UUID.class),
                rs.getString("nombre"),
                rs.getObject("categoria_id", UUID.class),
                rs.getString("categoria_nombre"),
                units.requireUnit(rs.getObject("unidad_inventario_id", UUID.class)),
                decimal(rs.getBigDecimal("stock_minimo")),
                rs.getBoolean("activo"),
                rs.getLong("version"),
                decimal(rs.getBigDecimal("physical")),
                decimal(rs.getBigDecimal("reserved")),
                decimal(rs.getBigDecimal("available")));
    }

    private IngredientLotView lotView(java.sql.ResultSet rs) throws java.sql.SQLException {
        UUID purchaseUnitId = rs.getObject("unidad_compra_id", UUID.class);
        BigDecimal purchasedQuantity = rs.getBigDecimal("cantidad_compra");
        BigDecimal remaining = rs.getBigDecimal("remaining");
        BigDecimal reserved = rs.getBigDecimal("reserved");
        UUID inventoryUnitId = rs.getObject("unidad_inventario_id", UUID.class);
        return new IngredientLotView(
                rs.getObject("id", UUID.class),
                rs.getString("tipo_origen"),
                rs.getTimestamp("fecha_ingreso").toInstant(),
                purchaseUnitId == null ? null : new InventoryDtos.UnitAmountView(
                        decimal(purchasedQuantity), units.requireUnit(purchaseUnitId)),
                decimal(rs.getBigDecimal("cantidad_inicial")),
                decimal(remaining),
                decimal(reserved),
                decimal(remaining.subtract(reserved)),
                units.requireUnit(inventoryUnitId),
                decimalOrNull(rs.getBigDecimal("costo_unitario")),
                rs.getBoolean("costo_desconocido"),
                rs.getString("referencia"));
    }

    private void requireCategory(UUID tenantId, UUID categoryId) {
        boolean found = jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM categorias_ingredientes
                    WHERE tenant_id = :tenantId AND id = :categoryId AND activa = TRUE
                )
                """)
                .param("tenantId", tenantId)
                .param("categoryId", categoryId)
                .query(Boolean.class)
                .single();
        if (!found) {
            throw notFound("Ingredient category was not found or is inactive");
        }
    }

    private void validateQuantity(BigDecimal quantity, UUID unitId) {
        if (quantity.signum() < 0) {
            throw validation("Quantity cannot be negative");
        }
        units.requireQuantity(quantity, unitId);
    }

    private void lockName(UUID tenantId, String normalizedName) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", tenantId + ":" + normalizedName)
                .query((rs, rowNum) -> 1)
                .single();
    }

    @Transactional
    public OpeningBalanceView createOpeningBalance(
            OpeningBalanceRequest request,
            String idempotencyKey) {
        support.requireOwner(true);
        return support.idempotent(
                "/api/v1/inventory/opening-balances",
                idempotencyKey,
                request,
                OpeningBalanceView.class,
                () -> createOpeningBalanceOnce(request));
    }

    private OpeningBalanceView createOpeningBalanceOnce(OpeningBalanceRequest request) {
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        if (request.costUnknown() == (request.unitCost() != null)) {
            throw validation("Unknown cost must omit unitCost; known cost must provide it");
        }
        IngredientUnit ingredient = lockIngredientForOperation(tenantId, request.ingredientId());
        BigDecimal enteredQuantity = decimalRequired(request.quantity(), "quantity");
        validatePositiveQuantity(enteredQuantity, request.unitId());
        BigDecimal quantityBase = units.convert(
                enteredQuantity, request.unitId(), ingredient.inventoryUnitId());
        if (quantityBase.signum() <= 0) {
            throw validation("Opening quantity must be greater than zero");
        }

        BigDecimal unitCost = request.unitCost() == null
                ? null
                : decimalRequired(request.unitCost(), "unitCost");
        if (unitCost != null && unitCost.signum() < 0) {
            throw validation("unitCost cannot be negative");
        }
        BigDecimal baseUnitCost = units.convertUnitCostToBase(
                unitCost, request.unitId(), ingredient.inventoryUnitId());
        UUID openingId = crypto.uuid();
        UUID lotId = crypto.uuid();
        UUID movementId = crypto.uuid();
        BigDecimal balanceBefore = support.physicalBalance(tenantId, request.ingredientId());

        insertLot(
                tenantId,
                lotId,
                request.ingredientId(),
                null,
                "INICIAL",
                request.asOf(),
                quantityBase,
                baseUnitCost,
                request.costUnknown(),
                request.reference(),
                request.unitId(),
                enteredQuantity);
        insertMovement(
                tenantId,
                actorId,
                movementId,
                request.ingredientId(),
                lotId,
                "APERTURA",
                quantityBase,
                ingredient.inventoryUnitId(),
                baseUnitCost,
                "APERTURA",
                openingId,
                request.asOf(),
                request.reference(),
                "MANUAL",
                openingId);
        jdbc.sql("""
                INSERT INTO inventarios_iniciales
                    (id, tenant_id, ingrediente_id, lote_id, cantidad, unidad_id,
                     fecha_corte, movimiento_id, creado_por)
                VALUES (:id, :tenantId, :ingredientId, :lotId, :quantity, :unitId,
                        :asOf, :movementId, :actorId)
                """)
                .param("id", openingId)
                .param("tenantId", tenantId)
                .param("ingredientId", request.ingredientId())
                .param("lotId", lotId)
                .param("quantity", quantityBase)
                .param("unitId", ingredient.inventoryUnitId())
                .param("asOf", Timestamp.from(request.asOf()))
                .param("movementId", movementId)
                .param("actorId", actorId)
                .update();

        BigDecimal balanceAfter = balanceBefore.add(quantityBase);
        support.audit(
                tenantId, actorId, "INVENTORY_OPENING_RECORDED", "INGREDIENT",
                request.ingredientId(), openingId,
                Map.of("physicalStock", decimal(balanceBefore)),
                Map.of("physicalStock", decimal(balanceAfter), "lotId", lotId),
                request.reference());
        return new OpeningBalanceView(
                support.lotView(tenantId, lotId, units),
                support.movementView(tenantId, movementId, units));
    }

    @Transactional
    public AdjustmentView createAdjustment(
            InventoryAdjustmentRequest request,
            String idempotencyKey) {
        support.requireOwner(true);
        return support.idempotent(
                "/api/v1/inventory/adjustments",
                idempotencyKey,
                request,
                AdjustmentView.class,
                () -> createAdjustmentOnce(request));
    }

    private AdjustmentView createAdjustmentOnce(InventoryAdjustmentRequest request) {
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        if (request.authorizationId() != null) {
            throw new InventoryException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "AUTHORIZATION_UNAVAILABLE",
                    "Authorization tokens are not available for manual inventory operations");
        }
        IngredientUnit ingredient = lockIngredientForOperation(tenantId, request.ingredientId());
        BigDecimal requestedDelta = decimalRequired(request.quantityDelta(), "quantityDelta");
        if (requestedDelta.signum() == 0) {
            throw validation("quantityDelta cannot be zero");
        }
        BigDecimal baseDelta = units.convert(
                requestedDelta, request.unitId(), ingredient.inventoryUnitId());
        if (baseDelta.signum() == 0) {
            throw validation("quantityDelta is below the supported base-unit precision");
        }
        if (request.lotId() != null) {
            lockLot(tenantId, request.ingredientId(), request.lotId());
        }

        BigDecimal physicalBefore = support.physicalBalance(tenantId, request.ingredientId());
        BigDecimal availableBefore = support.availableBalance(tenantId, request.ingredientId());
        UUID adjustmentOperationId = crypto.uuid();
        List<LotAllocation> allocations;
        if (baseDelta.signum() > 0) {
            if (request.lotId() == null) {
                UUID lotId = crypto.uuid();
                insertLot(
                        tenantId,
                        lotId,
                        request.ingredientId(),
                        null,
                        "AJUSTE",
                        Instant.now(),
                        baseDelta,
                        null,
                        true,
                        request.reason(),
                        null,
                        null);
                allocations = List.of(new LotAllocation(lotId, baseDelta, null, true));
            } else {
                LotCost lot = lotCost(tenantId, request.ingredientId(), request.lotId());
                allocations = List.of(new LotAllocation(
                        request.lotId(), baseDelta, lot.unitCost(), lot.costUnknown()));
            }
        } else {
            allocations = planNegativeAdjustment(
                    tenantId, request.ingredientId(), request.lotId(), baseDelta.abs());
        }

        List<UUID> movementIds = new ArrayList<>();
        for (LotAllocation allocation : allocations) {
            UUID movementId = crypto.uuid();
            BigDecimal delta = baseDelta.signum() > 0
                    ? allocation.quantity()
                    : allocation.quantity().negate();
            insertMovement(
                    tenantId,
                    actorId,
                    movementId,
                    request.ingredientId(),
                    allocation.lotId(),
                    delta.signum() > 0 ? "AJUSTE_POSITIVO" : "AJUSTE_NEGATIVO",
                    delta,
                    ingredient.inventoryUnitId(),
                    allocation.unitCost(),
                    "AJUSTE",
                    adjustmentOperationId,
                    Instant.now(),
                    request.reason(),
                    "MANUAL",
                    adjustmentOperationId);
            jdbc.sql("""
                    INSERT INTO ajustes_inventario
                        (id, tenant_id, ingrediente_id, lote_id, cantidad_delta, unidad_id,
                         motivo, movimiento_id, creado_por)
                    VALUES (:id, :tenantId, :ingredientId, :lotId, :delta, :unitId,
                            :reason, :movementId, :actorId)
                    """)
                    .param("id", crypto.uuid())
                    .param("tenantId", tenantId)
                    .param("ingredientId", request.ingredientId())
                    .param("lotId", allocation.lotId())
                    .param("delta", delta)
                    .param("unitId", ingredient.inventoryUnitId())
                    .param("reason", request.reason().trim())
                    .param("movementId", movementId)
                    .param("actorId", actorId)
                    .update();
            movementIds.add(movementId);
        }

        BigDecimal physicalAfter = physicalBefore.add(baseDelta);
        BigDecimal availableAfter = support.availableBalance(tenantId, request.ingredientId());
        support.audit(
                tenantId, actorId, "INVENTORY_ADJUSTED", "INGREDIENT",
                request.ingredientId(), adjustmentOperationId,
                Map.of("physicalStock", decimal(physicalBefore), "availableStock", decimal(availableBefore)),
                Map.of("physicalStock", decimal(physicalAfter), "availableStock", decimal(availableAfter)),
                request.reason().trim());
        List<MovementView> movements = movementIds.stream()
                .map(id -> support.movementView(tenantId, id, units))
                .toList();
        return new AdjustmentView(
                movementIds,
                Map.of(request.ingredientId(), decimal(physicalAfter)),
                movements);
    }

    @Transactional(readOnly = true)
    public PageResponse<InventoryAlertView> listAlerts(
            String kind,
            UUID ingredientId,
            int page,
            int size,
            String sort) {
        support.requireOwner(false);
        if (kind != null && !kind.isBlank() && !"LOW_STOCK".equalsIgnoreCase(kind)) {
            throw validation("Unsupported inventory alert kind");
        }
        Page pageSpec = page(page, size, sort, Map.of(
                "name", "nombre_normalizado",
                "available", "available",
                "minimumStock", "stock_minimo"));
        UUID tenantId = support.tenantId();
        String source = ingredientQuerySource();
        String filter = """
                WHERE tenant_id = :tenantId
                  AND available <= stock_minimo
                  AND (CAST(:ingredientId AS uuid) IS NULL OR id = :ingredientId)
                """;
        long total = jdbc.sql("SELECT count(*) FROM (" + source + ") ingredient_rows " + filter)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query(Long.class)
                .single();
        List<InventoryAlertView> items = jdbc.sql("""
                SELECT id, nombre, stock_minimo, physical, reserved, available
                FROM (%s) ingredient_rows
                %s
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(source, filter, pageSpec.sortColumn(), pageSpec.direction()))
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("limit", pageSpec.size())
                .param("offset", pageSpec.offset())
                .query((rs, rowNum) -> new InventoryAlertView(
                        rs.getObject("id", UUID.class),
                        rs.getString("nombre"),
                        decimal(rs.getBigDecimal("physical")),
                        decimal(rs.getBigDecimal("reserved")),
                        decimal(rs.getBigDecimal("available")),
                        decimal(rs.getBigDecimal("stock_minimo")),
                        "LOW_STOCK"))
                .list();
        return pageResponse(items, pageSpec, total);
    }

    private IngredientUnit lockIngredientForOperation(UUID tenantId, UUID ingredientId) {
        return jdbc.sql("""
                SELECT unidad_inventario_id, activo
                FROM ingredientes
                WHERE tenant_id = :tenantId AND id = :ingredientId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query((rs, rowNum) -> new IngredientUnit(
                        rs.getObject("unidad_inventario_id", UUID.class),
                        rs.getBoolean("activo")))
                .list()
                .stream()
                .findFirst()
                .filter(IngredientUnit::active)
                .orElseThrow(() -> notFound("Ingredient was not found or is inactive"));
    }

    private List<LotAllocation> planNegativeAdjustment(
            UUID tenantId,
            UUID ingredientId,
            UUID requestedLotId,
            BigDecimal required) {
        String sql = """
                SELECT id
                FROM lotes_ingredientes
                WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId
                """ + (requestedLotId == null ? "" : " AND id = :lotId")
                + " ORDER BY fecha_ingreso, id FOR UPDATE";
        var query = jdbc.sql(sql)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId);
        if (requestedLotId != null) {
            query = query.param("lotId", requestedLotId);
        }
        List<UUID> lotIds = query.query(UUID.class).list();
        if (requestedLotId != null && lotIds.isEmpty()) {
            throw notFound("Ingredient lot was not found");
        }

        BigDecimal remaining = required;
        List<LotAllocation> allocations = new ArrayList<>();
        for (UUID lotId : lotIds) {
            BigDecimal available = support.availableBalanceByLot(tenantId, lotId);
            if (available.signum() <= 0) {
                continue;
            }
            BigDecimal allocated = available.min(remaining);
            LotCost lotCost = lotCost(tenantId, ingredientId, lotId);
            allocations.add(new LotAllocation(lotId, allocated, lotCost.unitCost(), lotCost.costUnknown()));
            remaining = remaining.subtract(allocated);
            if (remaining.signum() == 0) {
                break;
            }
        }
        if (remaining.signum() > 0) {
            throw insufficientStock();
        }
        return allocations;
    }

    private LotCost lotCost(UUID tenantId, UUID ingredientId, UUID lotId) {
        return jdbc.sql("""
                SELECT costo_unitario, costo_desconocido
                FROM lotes_ingredientes
                WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId AND id = :lotId
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("lotId", lotId)
                .query((rs, rowNum) -> new LotCost(
                        rs.getBigDecimal("costo_unitario"),
                        rs.getBoolean("costo_desconocido")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Ingredient lot was not found"));
    }

    private void lockLot(UUID tenantId, UUID ingredientId, UUID lotId) {
        List<UUID> found = jdbc.sql("""
                SELECT id FROM lotes_ingredientes
                WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId AND id = :lotId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("lotId", lotId)
                .query(UUID.class)
                .list();
        if (found.isEmpty()) {
            throw notFound("Ingredient lot was not found");
        }
    }

    private void insertLot(
            UUID tenantId,
            UUID lotId,
            UUID ingredientId,
            UUID purchaseDetailId,
            String origin,
            Instant receivedAt,
            BigDecimal baseQuantity,
            BigDecimal unitCost,
            boolean costUnknown,
            String reference,
            UUID purchaseUnitId,
            BigDecimal purchasedQuantity) {
        jdbc.sql("""
                INSERT INTO lotes_ingredientes
                    (id, tenant_id, ingrediente_id, compra_detalle_id, tipo_origen,
                     fecha_ingreso, cantidad_inicial, costo_unitario, costo_desconocido,
                     referencia, unidad_compra_id, cantidad_compra)
                VALUES (:id, :tenantId, :ingredientId, :purchaseDetailId, :origin,
                        :receivedAt, :quantity, :unitCost, :costUnknown, :reference,
                        :purchaseUnitId, :purchasedQuantity)
                """)
                .param("id", lotId)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("purchaseDetailId", purchaseDetailId)
                .param("origin", origin)
                .param("receivedAt", Timestamp.from(receivedAt))
                .param("quantity", baseQuantity)
                .param("unitCost", unitCost)
                .param("costUnknown", costUnknown)
                .param("reference", reference)
                .param("purchaseUnitId", purchaseUnitId)
                .param("purchasedQuantity", purchasedQuantity)
                .update();
    }

    private void insertMovement(
            UUID tenantId,
            UUID actorId,
            UUID movementId,
            UUID ingredientId,
            UUID lotId,
            String type,
            BigDecimal delta,
            UUID unitId,
            BigDecimal unitCost,
            String referenceType,
            UUID referenceId,
            Instant occurredAt,
            String reason,
            String origin,
            UUID correlationId) {
        jdbc.sql("""
                INSERT INTO movimientos_ingredientes
                    (id, tenant_id, ingrediente_id, lote_id, tipo, cantidad_delta, unidad_id,
                     costo_unitario_snapshot, referencia_tipo, referencia_id, ocurrido_at,
                     motivo, origen, correlation_id, creado_por)
                VALUES (:id, :tenantId, :ingredientId, :lotId, :type, :delta, :unitId,
                        :unitCost, :referenceType, :referenceId, :occurredAt,
                        :reason, :origin, :correlationId, :actorId)
                """)
                .param("id", movementId)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("lotId", lotId)
                .param("type", type)
                .param("delta", delta)
                .param("unitId", unitId)
                .param("unitCost", unitCost)
                .param("referenceType", referenceType)
                .param("referenceId", referenceId)
                .param("occurredAt", Timestamp.from(occurredAt))
                .param("reason", reason)
                .param("origin", origin)
                .param("correlationId", correlationId)
                .param("actorId", actorId)
                .update();
    }

    private void validatePositiveQuantity(BigDecimal quantity, UUID unitId) {
        if (quantity.signum() <= 0) {
            throw validation("Quantity must be greater than zero");
        }
        units.requireQuantity(quantity, unitId);
    }

    private Page page(int page, int size, String sort, Map<String, String> allowedSorts) {
        if (page < 0 || !List.of(10, 25, 50, 100).contains(size)) {
            throw validation("Invalid page or size");
        }
        String defaultField = allowedSorts.containsKey("name")
                ? "name"
                : allowedSorts.containsKey("occurredAt")
                        ? "occurredAt"
                        : allowedSorts.containsKey("receivedAt")
                                ? "receivedAt"
                                : allowedSorts.containsKey("available")
                                        ? "available"
                                        : allowedSorts.keySet().stream().sorted().findFirst().orElseThrow();
        String requestedSort = sort == null || sort.isBlank() ? defaultField : sort;
        String[] parts = requestedSort.split(",", -1);
        String field = parts[0].trim();
        String direction = parts.length > 1 ? parts[1].trim().toLowerCase(Locale.ROOT) : "asc";
        if (parts.length > 2 || !allowedSorts.containsKey(field)
                || !List.of("asc", "desc").contains(direction)) {
            throw validation("Unsupported sort field or direction");
        }
        return new Page(
                page,
                size,
                (long) page * size,
                field,
                allowedSorts.get(field),
                direction.toUpperCase(Locale.ROOT));
    }

    private <T> PageResponse<T> pageResponse(List<T> items, Page page, long total) {
        int totalPages = total == 0 ? 0 : (int) ((total + page.size() - 1) / page.size());
        return new PageResponse<>(
                items,
                page.number(),
                page.size(),
                total,
                totalPages,
                page.sortField() + "," + page.direction().toLowerCase(Locale.ROOT));
    }

    private static InventoryException validation(String message) {
        return new InventoryException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    private static InventoryException versionConflict() {
        return new InventoryException(
                HttpStatus.CONFLICT,
                "VERSION_CONFLICT",
                "The resource was changed by another request");
    }

    private static InventoryException insufficientStock() {
        return new InventoryException(
                HttpStatus.CONFLICT,
                "INSUFFICIENT_STOCK",
                "Available ingredient stock is insufficient");
    }

    private record Page(
            int number,
            int size,
            long offset,
            String sortField,
            String sortColumn,
            String direction) {
    }

    private record IngredientUnit(UUID inventoryUnitId, boolean active) {
    }

    private record LotCost(BigDecimal unitCost, boolean costUnknown) {
    }

    private record LotAllocation(
            UUID lotId,
            BigDecimal quantity,
            BigDecimal unitCost,
            boolean costUnknown) {
    }
}
