package com.reposteria.backend.production;

import static com.reposteria.backend.production.ProductionDtos.*;

import com.reposteria.backend.identity.IdentityCrypto;
import com.reposteria.backend.inventory.InventoryDtos;
import com.reposteria.backend.inventory.InventoryDtos.UnitView;
import com.reposteria.backend.inventory.InventoryReservationService;
import com.reposteria.backend.inventory.InventorySupport;
import com.reposteria.backend.inventory.UnitConversionService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ProductionService {

    private static final int QUANTITY_SCALE = 3;
    private static final int COST_SCALE = 6;
    private static final int DEFAULT_PAGE_SIZE = 25;
    private static final int MAX_PAGE_SIZE = 100;

    private final JdbcClient jdbc;
    private final InventorySupport inventorySupport;
    private final InventoryReservationService reservations;
    private final UnitConversionService units;
    private final IdentityCrypto crypto;
    private final ObjectMapper objectMapper;

    public ProductionService(
            JdbcClient jdbc,
            InventorySupport inventorySupport,
            InventoryReservationService reservations,
            UnitConversionService units,
            IdentityCrypto crypto,
            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.inventorySupport = inventorySupport;
        this.reservations = reservations;
        this.units = units;
        this.crypto = crypto;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public InventoryDtos.PageResponse<RecipeView> listRecipes(
            UUID productId,
            String state,
            int page,
            int size,
            String sort) {
        inventorySupport.requireOwner(false);
        UUID tenantId = inventorySupport.tenantId();
        PageSpec spec = pageSpec(page, size, sort, Map.of(
                "name", "nombre",
                "createdAt", "created_at",
                "updatedAt", "updated_at",
                "state", "estado"));
        String stateFilter = state == null ? null : state.trim().toUpperCase(Locale.ROOT);
        if (stateFilter != null && !List.of("ACTIVA", "INACTIVA").contains(stateFilter)) {
            throw validation("Recipe state is invalid");
        }
        long total = jdbc.sql("""
                SELECT count(*) FROM recetas
                WHERE tenant_id = :tenantId
                  AND (:productId IS NULL OR producto_id = :productId)
                  AND (:stateFilter IS NULL OR estado = :stateFilter)
                """)
                .param("tenantId", tenantId)
                .param("productId", productId)
                .param("stateFilter", stateFilter)
                .query(Long.class)
                .single();
        List<RecipeView> items = jdbc.sql("""
                SELECT id, producto_id, nombre, rendimiento_referencia,
                       estado, version_actual, created_at, updated_at
                FROM recetas
                WHERE tenant_id = :tenantId
                  AND (:productId IS NULL OR producto_id = :productId)
                  AND (:stateFilter IS NULL OR estado = :stateFilter)
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(spec.column(), spec.direction()))
                .param("tenantId", tenantId)
                .param("productId", productId)
                .param("stateFilter", stateFilter)
                .param("limit", spec.size())
                .param("offset", spec.offset())
                .query((rs, rowNum) -> new RecipeView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("rendimiento_referencia"),
                        rs.getString("estado"),
                        rs.getInt("version_actual"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()))
                .list();
        return page(items, spec, total);
    }

    @Transactional
    public RecipeView createRecipe(RecipeCreateRequest request, String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/recipes",
                idempotencyKey,
                request,
                RecipeView.class,
                () -> createRecipeOnce(request));
    }

    private RecipeView createRecipeOnce(RecipeCreateRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        requireProduct(tenantId, request.productId());
        validateRecipeVersion(request.firstVersion());

        UUID recipeId = crypto.uuid();
        UUID versionId = crypto.uuid();
        Instant now = Instant.now();
        jdbc.sql("""
                INSERT INTO recetas
                    (id, tenant_id, producto_id, nombre, rendimiento_referencia,
                     estado, version_actual, created_at, updated_at)
                VALUES (:id, :tenantId, :productId, :name, :yield,
                        'ACTIVA', 1, :now, :now)
                """)
                .param("id", recipeId)
                .param("tenantId", tenantId)
                .param("productId", request.productId())
                .param("name", request.name().trim())
                .param("yield", request.firstVersion().yield())
                .param("now", Timestamp.from(now))
                .update();
        insertRecipeVersion(
                tenantId, actorId, recipeId, versionId, 1,
                request.firstVersion(), now);

        RecipeView result = jdbc.sql("""
                SELECT id, producto_id, nombre, rendimiento_referencia,
                       estado, version_actual, created_at, updated_at
                FROM recetas WHERE tenant_id = :tenantId AND id = :id
                """)
                .param("tenantId", tenantId)
                .param("id", recipeId)
                .query((rs, rowNum) -> new RecipeView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("rendimiento_referencia"),
                        rs.getString("estado"),
                        rs.getInt("version_actual"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()))
                .single();
        inventorySupport.audit(
                tenantId, actorId, "RECIPE_CREATED", "RECIPE",
                recipeId, recipeId, null, result, null);
        return result;
    }

    @Transactional(readOnly = true)
    public RecipeDetailView getRecipe(UUID recipeId) {
        inventorySupport.requireOwner(false);
        UUID tenantId = inventorySupport.tenantId();
        RecipeView recipe = jdbc.sql("""
                SELECT id, producto_id, nombre, rendimiento_referencia,
                       estado, version_actual, created_at, updated_at
                FROM recetas
                WHERE tenant_id = :tenantId AND id = :recipeId
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .query((rs, rowNum) -> new RecipeView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("rendimiento_referencia"),
                        rs.getString("estado"),
                        rs.getInt("version_actual"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Recipe"));
        RecipeVersionView current = null;
        List<RecipeVersionView> versions = recipeVersions(tenantId, recipeId);
        for (RecipeVersionView version : versions) {
            if (version.number() == recipe.currentVersion()) {
                current = version;
                break;
            }
        }
        return new RecipeDetailView(recipe, current, versions);
    }

    @Transactional
    public RecipeVersionView createRecipeVersion(
            UUID recipeId,
            RecipeVersionCreateRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/recipes/" + recipeId + "/versions",
                idempotencyKey,
                request,
                RecipeVersionView.class,
                () -> createRecipeVersionOnce(recipeId, request));
    }

    private RecipeVersionView createRecipeVersionOnce(
            UUID recipeId,
            RecipeVersionCreateRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        validateRecipeVersion(request);
        RecipeVersionRow row = jdbc.sql("""
                SELECT id, version_actual
                FROM recetas
                WHERE tenant_id = :tenantId AND id = :recipeId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .query((rs, rowNum) -> new RecipeVersionRow(
                        rs.getObject("id", UUID.class),
                        rs.getInt("version_actual")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Recipe"));
        int next = row.currentVersion() + 1;
        UUID versionId = crypto.uuid();
        Instant now = Instant.now();
        jdbc.sql("""
                UPDATE recetas_versiones
                SET estado = 'OBSOLETA'
                WHERE tenant_id = :tenantId AND receta_id = :recipeId
                  AND numero_version = :current
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .param("current", row.currentVersion())
                .update();
        insertRecipeVersion(
                tenantId, actorId, recipeId, versionId, next, request, now);
        jdbc.sql("""
                UPDATE recetas
                SET rendimiento_referencia = :yield,
                    version_actual = :next,
                    updated_at = :now
                WHERE tenant_id = :tenantId AND id = :recipeId
                """)
                .param("yield", request.yield())
                .param("next", next)
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .update();
        RecipeVersionView result = recipeVersionView(tenantId, versionId);
        inventorySupport.audit(
                tenantId, actorId, "RECIPE_VERSION_CREATED", "RECIPE",
                recipeId, versionId, Map.of("version", row.currentVersion()),
                Map.of("version", next), null);
        return result;
    }

    @Transactional
    public RecipeView duplicateRecipe(
            UUID recipeId,
            RecipeDuplicateRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/recipes/" + recipeId + "/duplicate",
                idempotencyKey,
                request,
                RecipeView.class,
                () -> duplicateRecipeOnce(recipeId, request));
    }

    private RecipeView duplicateRecipeOnce(
            UUID recipeId,
            RecipeDuplicateRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        RecipeSource source = jdbc.sql("""
                SELECT id, producto_id, rendimiento_referencia, version_actual
                FROM recetas
                WHERE tenant_id = :tenantId AND id = :recipeId
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .query((rs, rowNum) -> new RecipeSource(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getInt("rendimiento_referencia"),
                        rs.getInt("version_actual")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Recipe"));
        UUID sourceVersion = jdbc.sql("""
                SELECT id FROM recetas_versiones
                WHERE tenant_id = :tenantId AND receta_id = :recipeId
                  AND numero_version = :number
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .param("number", source.currentVersion())
                .query(UUID.class)
                .single();
        RecipeVersionCreateRequest firstVersion = copyVersionRequest(tenantId, sourceVersion);
        UUID duplicateId = crypto.uuid();
        Instant now = Instant.now();
        jdbc.sql("""
                INSERT INTO recetas
                    (id, tenant_id, producto_id, nombre, rendimiento_referencia,
                     estado, version_actual, created_at, updated_at)
                VALUES (:id, :tenantId, :productId, :name, :yield,
                        'ACTIVA', 1, :now, :now)
                """)
                .param("id", duplicateId)
                .param("tenantId", tenantId)
                .param("productId", source.productId())
                .param("name", request.name().trim())
                .param("yield", source.referenceYield())
                .param("now", Timestamp.from(now))
                .update();
        insertRecipeVersion(
                tenantId, actorId, duplicateId, crypto.uuid(), 1,
                firstVersion, now);
        RecipeView result = getRecipeView(tenantId, duplicateId);
        inventorySupport.audit(
                tenantId, actorId, "RECIPE_DUPLICATED", "RECIPE",
                duplicateId, duplicateId, Map.of("sourceRecipeId", source.id()),
                result, null);
        return result;
    }


    @Transactional(readOnly = true)
    public InventoryDtos.PageResponse<MoldView> listMolds(
            Boolean active,
            int page,
            int size,
            String sort) {
        inventorySupport.requireOwner(false);
        UUID tenantId = inventorySupport.tenantId();
        PageSpec spec = pageSpec(page, size, sort, Map.of(
                "name", "nombre",
                "capacity", "capacidad",
                "physicalQuantity", "cantidad_fisica",
                "active", "activo"));
        long total = jdbc.sql("""
                SELECT count(*) FROM moldes
                WHERE tenant_id = :tenantId
                  AND (:active IS NULL OR activo = :active)
                """)
                .param("tenantId", tenantId)
                .param("active", active)
                .query(Long.class)
                .single();
        List<MoldView> items = jdbc.sql("""
                SELECT m.id, m.nombre, m.capacidad, m.unidad_capacidad_id,
                       u.codigo, m.cantidad_fisica, m.activo, m.version
                FROM moldes m
                JOIN unidades_medida u ON u.id = m.unidad_capacidad_id
                WHERE m.tenant_id = :tenantId
                  AND (:active IS NULL OR m.activo = :active)
                ORDER BY %s %s, m.id
                LIMIT :limit OFFSET :offset
                """.formatted(spec.column(), spec.direction()))
                .param("tenantId", tenantId)
                .param("active", active)
                .param("limit", spec.size())
                .param("offset", spec.offset())
                .query((rs, rowNum) -> new MoldView(
                        rs.getObject("id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("capacidad"),
                        rs.getObject("unidad_capacidad_id", UUID.class),
                        rs.getString("codigo"),
                        rs.getInt("cantidad_fisica"),
                        rs.getBoolean("activo"),
                        rs.getLong("version")))
                .list();
        return page(items, spec, total);
    }

    @Transactional
    public MoldView createMold(MoldCreateRequest request, String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/molds",
                idempotencyKey,
                request,
                MoldView.class,
                () -> createMoldOnce(request));
    }

    private MoldView createMoldOnce(MoldCreateRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        units.requireUnit(request.unitId());
        UUID id = crypto.uuid();
        Instant now = Instant.now();
        try {
            jdbc.sql("""
                    INSERT INTO moldes
                        (id, tenant_id, nombre, capacidad, unidad_capacidad_id,
                         cantidad_fisica, activo, version, created_at, updated_at)
                    VALUES (:id, :tenantId, :name, :capacity, :unitId,
                            :physicalQuantity, TRUE, 0, :now, :now)
                    """)
                    .param("id", id)
                    .param("tenantId", tenantId)
                    .param("name", request.name().trim())
                    .param("capacity", request.capacity())
                    .param("unitId", request.unitId())
                    .param("physicalQuantity", request.physicalQuantity())
                    .param("now", Timestamp.from(now))
                    .update();
        } catch (org.springframework.dao.DataIntegrityViolationException exception) {
            throw conflict("MOLD_ALREADY_EXISTS", "A mold with this name already exists");
        }
        MoldView result = getMoldView(tenantId, id);
        inventorySupport.audit(
                tenantId, actorId, "MOLD_CREATED", "MOLD",
                id, id, null, result, null);
        return result;
    }

    @Transactional
    public MoldView updateMold(UUID moldId, MoldUpdateRequest request) {
        inventorySupport.requireOwner(true);
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        MoldView before = jdbc.sql("""
                SELECT m.id, m.nombre, m.capacidad, m.unidad_capacidad_id,
                       u.codigo, m.cantidad_fisica, m.activo, m.version
                FROM moldes m
                JOIN unidades_medida u ON u.id = m.unidad_capacidad_id
                WHERE m.tenant_id = :tenantId AND m.id = :moldId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("moldId", moldId)
                .query((rs, rowNum) -> new MoldView(
                        rs.getObject("id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("capacidad"),
                        rs.getObject("unidad_capacidad_id", UUID.class),
                        rs.getString("codigo"),
                        rs.getInt("cantidad_fisica"),
                        rs.getBoolean("activo"),
                        rs.getLong("version")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Mold"));
        if (before.version() != request.version()) {
            throw conflict("VERSION_CONFLICT", "Mold version does not match");
        }
        if (request.unitId() != null) {
            units.requireUnit(request.unitId());
        }
        String name = request.name() == null ? before.name() : request.name().trim();
        int capacity = request.capacity() == null ? before.capacity() : request.capacity();
        UUID unitId = request.unitId() == null ? before.unitId() : request.unitId();
        int physicalQuantity = request.physicalQuantity() == null
                ? before.physicalQuantity() : request.physicalQuantity();
        boolean active = request.active() == null ? before.active() : request.active();
        Instant now = Instant.now();
        jdbc.sql("""
                UPDATE moldes
                SET nombre = :name, capacidad = :capacity,
                    unidad_capacidad_id = :unitId,
                    cantidad_fisica = :physicalQuantity,
                    activo = :active, version = version + 1,
                    updated_at = :now
                WHERE tenant_id = :tenantId AND id = :moldId
                """)
                .param("name", name)
                .param("capacity", capacity)
                .param("unitId", unitId)
                .param("physicalQuantity", physicalQuantity)
                .param("active", active)
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("moldId", moldId)
                .update();
        MoldView after = getMoldView(tenantId, moldId);
        inventorySupport.audit(
                tenantId, actorId, "MOLD_UPDATED", "MOLD",
                moldId, moldId, before, after, null);
        return after;
    }

    @Transactional
    public List<RecipeMoldView> updateRecipeMolds(
            UUID recipeId,
            RecipeMoldsUpdateRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        RecipeMoldsResult result = inventorySupport.idempotent(
                "/api/v1/recipes/" + recipeId + "/molds",
                idempotencyKey,
                request,
                RecipeMoldsResult.class,
                () -> new RecipeMoldsResult(updateRecipeMoldsOnce(recipeId, request)));
        return result.items();
    }

    private List<RecipeMoldView> updateRecipeMoldsOnce(
            UUID recipeId,
            RecipeMoldsUpdateRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        long version = jdbc.sql("""
                SELECT version_actual FROM recetas
                WHERE tenant_id = :tenantId AND id = :recipeId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .query(Long.class)
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Recipe"));
        if (version != request.version()) {
            throw conflict("VERSION_CONFLICT", "Recipe version does not match");
        }
        jdbc.sql("""
                DELETE FROM recetas_moldes
                WHERE tenant_id = :tenantId AND receta_id = :recipeId
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .update();
        List<RecipeMoldView> result = new ArrayList<>();
        for (RecipeMoldRequest association : request.molds()) {
            UUID associationId = crypto.uuid();
            MoldRow mold = jdbc.sql("""
                    SELECT id, nombre, activo
                    FROM moldes
                    WHERE tenant_id = :tenantId AND id = :moldId
                    """)
                    .param("tenantId", tenantId)
                    .param("moldId", association.moldId())
                    .query((rs, rowNum) -> new MoldRow(
                            rs.getObject("id", UUID.class),
                            rs.getString("nombre"),
                            rs.getBoolean("activo")))
                    .list()
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> notFound("Mold"));
            if (!mold.active()) {
                throw conflict("INVALID_STATE_TRANSITION", "The mold is inactive");
            }
            jdbc.sql("""
                    INSERT INTO recetas_moldes
                        (id, tenant_id, receta_id, molde_id, capacidad_efectiva, notas)
                    VALUES (:id, :tenantId, :recipeId, :moldId, :capacity, :notes)
                    """)
                    .param("id", associationId)
                    .param("tenantId", tenantId)
                    .param("recipeId", recipeId)
                    .param("moldId", mold.id())
                    .param("capacity", association.effectiveCapacity())
                    .param("notes", association.notes())
                    .update();
            result.add(new RecipeMoldView(
                    mold.id(), mold.name(), association.effectiveCapacity(),
                    association.notes()));
        }
        inventorySupport.audit(
                tenantId, actorId, "RECIPE_MOLDS_UPDATED", "RECIPE",
                recipeId, recipeId, null, result, null);
        return result;
    }

    @Transactional(readOnly = true)
    public ProductionPlanView planProduction(ProductionPlanRequest request) {
        inventorySupport.requireOwner(false);
        UUID tenantId = inventorySupport.tenantId();
        CalculatedPlan calculated = calculatePlan(
                tenantId, request.recipeVersionId(), request.quantity());
        return calculated.view();
    }

    @Transactional
    public ProductionView createProduction(
            ProductionCreateRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/production",
                idempotencyKey,
                request,
                ProductionView.class,
                () -> createProductionOnce(request));
    }

    private ProductionView createProductionOnce(ProductionCreateRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        CalculatedPlan calculated = calculatePlan(
                tenantId, request.recipeVersionId(), request.quantity());
        if (!calculated.view().sufficient()) {
            throw inventoryConflict(
                    "INSUFFICIENT_STOCK",
                    "Available ingredient stock is insufficient");
        }
        if (!calculated.view().planHash().equals(request.planHash())) {
            throw conflict("PLAN_HASH_INVALID", "The production plan is stale");
        }

        UUID productionId = crypto.uuid();
        Instant now = Instant.now();
        String number = "P-" + now.toEpochMilli();
        String snapshotJson = json(calculated.view());
        String snapshotHash = crypto.hex(crypto.sha256(snapshotJson));
        RecipeIdentity recipe = jdbc.sql("""
                SELECT receta_id
                FROM recetas_versiones
                WHERE tenant_id = :tenantId AND id = :versionId
                """)
                .param("tenantId", tenantId)
                .param("versionId", request.recipeVersionId())
                .query((rs, rowNum) -> new RecipeIdentity(
                        rs.getObject("receta_id", UUID.class)))
                .single();
        jdbc.sql("""
                INSERT INTO producciones
                    (id, tenant_id, numero, receta_id, receta_version_id,
                     cantidad_solicitada, estado, plan_snapshot, snapshot_hash,
                     costo_completo, creada_por, version, created_at, updated_at)
                VALUES (:id, :tenantId, :number, :recipeId, :versionId,
                        :quantity, 'CONFIRMADA', CAST(:snapshot AS jsonb),
                        decode(:snapshotHash, 'hex'), FALSE, :actorId,
                        0, :now, :now)
                """)
                .param("id", productionId)
                .param("tenantId", tenantId)
                .param("number", number)
                .param("recipeId", recipe.recipeId())
                .param("versionId", request.recipeVersionId())
                .param("quantity", request.quantity())
                .param("snapshot", snapshotJson)
                .param("snapshotHash", snapshotHash)
                .param("actorId", actorId)
                .param("now", Timestamp.from(now))
                .update();

        insertProductionBatches(
                tenantId, productionId, request.quantity(), calculated.view().molds());
        insertProductionIngredientSnapshots(
                tenantId, productionId, calculated.requirements());

        Map<UUID, BigDecimal> reservationRequirements = calculated.requirements();
        InventoryReservationService.ReservationView reservation =
                reservations.reserve(productionId, reservationRequirements);
        inventorySupport.audit(
                tenantId, actorId, "PRODUCTION_CREATED", "PRODUCTION",
                productionId, productionId, null,
                Map.of("state", "CONFIRMADA", "quantity", request.quantity(),
                        "planHash", request.planHash()),
                null);
        return getProductionView(tenantId, productionId);
    }

    @Transactional(readOnly = true)
    public InventoryDtos.PageResponse<ProductionListView> listProductions(
            String state,
            UUID recipeId,
            int page,
            int size,
            String sort) {
        inventorySupport.requireOwner(false);
        UUID tenantId = inventorySupport.tenantId();
        PageSpec spec = pageSpec(page, size, sort, Map.of(
                "createdAt", "created_at",
                "state", "estado",
                "number", "numero"));
        String stateFilter = state == null ? null : state.trim().toUpperCase(Locale.ROOT);
        long total = jdbc.sql("""
                SELECT count(*) FROM producciones
                WHERE tenant_id = :tenantId
                  AND (:recipeId IS NULL OR receta_id = :recipeId)
                  AND (:stateFilter IS NULL OR estado = :stateFilter)
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .param("stateFilter", stateFilter)
                .query(Long.class)
                .single();
        List<ProductionListView> items = jdbc.sql("""
                SELECT id, numero, receta_id, receta_version_id,
                       cantidad_solicitada, cantidad_real, estado, created_at
                FROM producciones
                WHERE tenant_id = :tenantId
                  AND (:recipeId IS NULL OR receta_id = :recipeId)
                  AND (:stateFilter IS NULL OR estado = :stateFilter)
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(spec.column(), spec.direction()))
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .param("stateFilter", stateFilter)
                .param("limit", spec.size())
                .param("offset", spec.offset())
                .query((rs, rowNum) -> new ProductionListView(
                        rs.getObject("id", UUID.class),
                        rs.getString("numero"),
                        rs.getObject("receta_id", UUID.class),
                        rs.getObject("receta_version_id", UUID.class),
                        rs.getInt("cantidad_solicitada"),
                        rs.getObject("cantidad_real", Integer.class),
                        rs.getString("estado"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
        return page(items, spec, total);
    }

    @Transactional(readOnly = true)
    public ProductionView getProduction(UUID productionId) {
        inventorySupport.requireOwner(false);
        UUID tenantId = inventorySupport.tenantId();
        return getProductionView(tenantId, productionId);
    }

    @Transactional
    public ProductionView startProduction(
            UUID productionId,
            ProductionStartRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/production/" + productionId + "/start",
                idempotencyKey,
                request,
                ProductionView.class,
                () -> startProductionOnce(productionId, request));
    }

    private ProductionView startProductionOnce(
            UUID productionId,
            ProductionStartRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        ProductionRow row = productionRowForUpdate(tenantId, productionId);
        if (row.version() != request.version()) {
            throw conflict("VERSION_CONFLICT", "Production version does not match");
        }
        if (!"CONFIRMADA".equals(row.state())) {
            throw conflict("INVALID_STATE_TRANSITION", "Production cannot be started");
        }
        CalculatedPlan recalculated = calculatePlan(
                tenantId, row.recipeVersionId(), row.quantityRequested());
        if (!recalculated.view().sufficient()) {
            throw inventoryConflict(
                    "INSUFFICIENT_STOCK",
                    "Available ingredient stock is insufficient");
        }
        reservations.reserve(productionId, recalculated.requirements());
        Instant now = Instant.now();
        jdbc.sql("""
                UPDATE producciones
                SET estado = 'INICIADA', iniciada_at = :now,
                    version = version + 1, updated_at = :now
                WHERE tenant_id = :tenantId AND id = :productionId
                """)
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .update();
        jdbc.sql("""
                UPDATE producciones_tandas
                SET estado = 'INICIADA'
                WHERE tenant_id = :tenantId AND produccion_id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .update();
        inventorySupport.audit(
                tenantId, actorId, "PRODUCTION_STARTED", "PRODUCTION",
                productionId, productionId,
                Map.of("state", "CONFIRMADA"),
                Map.of("state", "INICIADA"),
                null);
        return getProductionView(tenantId, productionId);
    }

    @Transactional
    public ProductionCompletionView completeProduction(
            UUID productionId,
            ProductionCompleteRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        ProductionCompletionView result = inventorySupport.idempotent(
                "/api/v1/production/" + productionId + "/complete",
                idempotencyKey,
                request,
                ProductionCompletionView.class,
                () -> completeProductionOnce(productionId, request));
        return result;
    }

    private ProductionCompletionView completeProductionOnce(
            UUID productionId,
            ProductionCompleteRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        ProductionRow row = productionRowForUpdate(tenantId, productionId);
        if (row.version() != request.version()) {
            throw conflict("VERSION_CONFLICT", "Production version does not match");
        }
        if (!"INICIADA".equals(row.state())) {
            throw conflict("INVALID_STATE_TRANSITION", "Production cannot be completed");
        }
        int batchesTotal = 0;
        for (ProductionBatchRequest batch : request.batches()) {
            batchesTotal += batch.quantityReal();
        }
        if (batchesTotal != request.quantityReal()) {
            throw validation("Batch quantities must sum to the real quantity");
        }

        Map<UUID, BigDecimal> usage = new HashMap<>();
        for (ProductionUsageRequest usageRequest : request.actualUsage()) {
            UUID ingredientId = usageRequest.ingredientId();
            UnitView baseUnit = ingredientBaseUnit(tenantId, ingredientId);
            BigDecimal quantity = new BigDecimal(usageRequest.quantity())
                    .setScale(QUANTITY_SCALE, RoundingMode.HALF_UP);
            units.requireQuantity(quantity, baseUnit.id());
            usage.put(ingredientId, quantity);
        }
        reservations.consume(productionId, usage);

        record ConsumptionRow(
                UUID movementId,
                UUID ingredientId,
                UUID lotId,
                BigDecimal quantity,
                UUID unitId,
                BigDecimal unitCost,
                boolean costComplete) {
        }
        List<ConsumptionRow> consumptionRows = jdbc.sql("""
                SELECT id, ingrediente_id, lote_id, ABS(cantidad_delta) AS quantity,
                       unidad_id, costo_unitario_snapshot
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId
                  AND referencia_tipo = 'PRODUCCION'
                  AND referencia_id = :productionId
                  AND tipo = 'CONSUMO'
                ORDER BY ocurrido_at, id
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query((rs, rowNum) -> new ConsumptionRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getObject("lote_id", UUID.class),
                        rs.getBigDecimal("quantity"),
                        rs.getObject("unidad_id", UUID.class),
                        rs.getBigDecimal("costo_unitario_snapshot"),
                        rs.getBigDecimal("costo_unitario_snapshot") != null))
                .list();
        for (ConsumptionRow consumption : consumptionRows) {
            BigDecimal total = consumption.unitCost() == null
                    ? null
                    : consumption.quantity().multiply(consumption.unitCost())
                            .setScale(2, RoundingMode.HALF_UP);
            jdbc.sql("""
                    INSERT INTO producciones_consumos
                        (id, tenant_id, produccion_id, ingrediente_id,
                         lote_ingrediente_id, cantidad, unidad_id,
                         costo_unitario_snapshot, costo_total_snapshot,
                         movimiento_id, costo_completo)
                    VALUES (:id, :tenantId, :productionId, :ingredientId,
                            :lotId, :quantity, :unitId, :unitCost,
                            :totalCost, :movementId, :costComplete)
                    """)
                    .param("id", crypto.uuid())
                    .param("tenantId", tenantId)
                    .param("productionId", productionId)
                    .param("ingredientId", consumption.ingredientId())
                    .param("lotId", consumption.lotId())
                    .param("quantity", consumption.quantity())
                    .param("unitId", consumption.unitId())
                    .param("unitCost", consumption.unitCost())
                    .param("totalCost", total)
                    .param("movementId", consumption.movementId())
                    .param("costComplete", consumption.costComplete())
                    .update();
        }
        for (Map.Entry<UUID, BigDecimal> usageEntry : usage.entrySet()) {
            List<ConsumptionRow> ingredientRows = consumptionRows.stream()
                    .filter(consumptionRow -> consumptionRow.ingredientId().equals(usageEntry.getKey()))
                    .toList();
            BigDecimal actualQuantity = ingredientRows.stream()
                    .map(ConsumptionRow::quantity)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            boolean costComplete = !ingredientRows.isEmpty()
                    && ingredientRows.stream().allMatch(ConsumptionRow::costComplete);
            UUID lotId = ingredientRows.size() == 1
                    ? ingredientRows.get(0).lotId()
                    : null;
            BigDecimal costSnapshot = ingredientRows.size() == 1
                    ? ingredientRows.get(0).unitCost()
                    : null;
            jdbc.sql("""
                    UPDATE producciones_ingredientes_snapshot
                    SET cantidad_real = :quantity,
                        costo_snapshot = :costSnapshot,
                        lote_id = :lotId,
                        costo_completo = :costComplete
                    WHERE tenant_id = :tenantId
                      AND produccion_id = :productionId
                      AND ingrediente_id = :ingredientId
                    """)
                    .param("quantity", actualQuantity)
                    .param("costSnapshot", costSnapshot)
                    .param("lotId", lotId)
                    .param("costComplete", costComplete)
                    .param("tenantId", tenantId)
                    .param("productionId", productionId)
                    .param("ingredientId", usageEntry.getKey())
                    .update();
        }

        Instant now = Instant.now();
        jdbc.sql("""
                UPDATE producciones
                SET cantidad_real = :quantityReal,
                    estado = 'COMPLETADA',
                    finalizada_at = :now,
                    version = version + 1,
                    updated_at = :now
                WHERE tenant_id = :tenantId AND id = :productionId
                """)
                .param("quantityReal", request.quantityReal())
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .update();
        for (ProductionBatchRequest batch : request.batches()) {
            jdbc.sql("""
                    UPDATE producciones_tandas
                    SET cantidad_real = :quantityReal,
                        estado = 'COMPLETADA'
                    WHERE tenant_id = :tenantId AND produccion_id = :productionId
                      AND numero_tanda = :batchNumber
                    """)
                    .param("quantityReal", batch.quantityReal())
                    .param("tenantId", tenantId)
                    .param("productionId", productionId)
                    .param("batchNumber", batch.batchNumber())
                    .update();
        }

        CostSnapshot cost = productionCost(tenantId, productionId);
        UUID lotId = crypto.uuid();
        UUID productId = productionProductId(tenantId, productionId);
        UUID baseUnitId = unitIdForCode("unidad");
        jdbc.sql("""
                INSERT INTO lotes_productos
                    (id, tenant_id, producto_id, produccion_id, fecha_produccion,
                     cantidad_inicial, unidad_base_id, costo_total, costo_unitario,
                     costo_completo, estado, created_at)
                VALUES (:id, :tenantId, :productId, :productionId, :now,
                        :quantity, :unitId, :costTotal, :costUnit,
                        :costComplete, 'DISPONIBLE', :now)
                """)
                .param("id", lotId)
                .param("tenantId", tenantId)
                .param("productId", productId)
                .param("productionId", productionId)
                .param("now", Timestamp.from(now))
                .param("quantity", request.quantityReal())
                .param("unitId", baseUnitId)
                .param("costTotal", cost.total())
                .param("costUnit", cost.unit())
                .param("costComplete", cost.complete())
                .update();
        jdbc.sql("""
                INSERT INTO movimientos_productos
                    (id, tenant_id, producto_id, presentacion_id, lote_producto_id,
                     unidad_producto_id, tipo, cantidad_delta, referencia_tipo,
                     referencia_id, occurred_at, motivo, correlation_id)
                VALUES (:id, :tenantId, :productId, NULL, :lotId,
                        NULL, 'PRODUCCION', :quantity, 'PRODUCCION',
                        :productionId, :now, 'Production completion',
                        :productionId)
                """)
                .param("id", crypto.uuid())
                .param("tenantId", tenantId)
                .param("productId", productId)
                .param("lotId", lotId)
                .param("quantity", request.quantityReal())
                .param("productionId", productionId)
                .param("now", Timestamp.from(now))
                .update();
        inventorySupport.audit(
                tenantId, actorId, "PRODUCTION_COMPLETED", "PRODUCTION",
                productionId, productionId,
                Map.of("state", "INICIADA"),
                Map.of("state", "COMPLETADA", "quantityReal", request.quantityReal(),
                        "costComplete", cost.complete()),
                null);
        ProductionView production = getProductionView(tenantId, productionId);
        FinishedLotView lot = getFinishedLotView(tenantId, lotId);
        return new ProductionCompletionView(production, List.of(lot), cost.complete());
    }

    @Transactional
    public ProductionCancellationView cancelProduction(
            UUID productionId,
            ProductionCancelRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/production/" + productionId + "/cancel",
                idempotencyKey,
                request,
                ProductionCancellationView.class,
                () -> cancelProductionOnce(productionId, request));
    }

    private ProductionCancellationView cancelProductionOnce(
            UUID productionId,
            ProductionCancelRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        ProductionRow row = productionRowForUpdate(tenantId, productionId);
        if (row.version() != request.version()) {
            throw conflict("VERSION_CONFLICT", "Production version does not match");
        }
        if ("INICIADA".equals(row.state())) {
            throw conflict(
                    "CANCEL_STARTED_PRODUCTION_NOT_APPROVED",
                    "Cancellation after start is not approved; production remains unchanged");
        }
        if ("COMPLETADA".equals(row.state())
                || "CANCELADA".equals(row.state())
                || "CANCELADA_CONSUMO_PARCIAL".equals(row.state())
                || "CORREGIDA_PARCIALMENTE".equals(row.state())) {
            throw conflict("INVALID_STATE_TRANSITION", "Production cannot be cancelled");
        }
        boolean released = "CONFIRMADA".equals(row.state());
        if (released) {
            reservations.release(productionId, request.reason());
        }
        Instant now = Instant.now();
        jdbc.sql("""
                UPDATE producciones
                SET estado = 'CANCELADA',
                    cancelada_at = :now,
                    version = version + 1,
                    updated_at = :now
                WHERE tenant_id = :tenantId AND id = :productionId
                """)
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .update();
        jdbc.sql("""
                UPDATE producciones_tandas
                SET estado = 'CANCELADA'
                WHERE tenant_id = :tenantId AND produccion_id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .update();
        inventorySupport.audit(
                tenantId, actorId, "PRODUCTION_CANCELLED", "PRODUCTION",
                productionId, productionId,
                Map.of("state", row.state()),
                Map.of("state", "CANCELADA", "reservationReleased", released),
                request.reason());
        return new ProductionCancellationView(
                productionId, "CANCELADA", released, request.reason());
    }

    @Transactional
    public ProductionCorrectionView correctProduction(
            UUID productionId,
            ProductionCorrectionRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/production/" + productionId + "/corrections",
                idempotencyKey,
                request,
                ProductionCorrectionView.class,
                () -> correctProductionOnce(productionId, request));
    }

    private ProductionCorrectionView correctProductionOnce(
            UUID productionId,
            ProductionCorrectionRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        ProductionRow row = productionRowForUpdate(tenantId, productionId);
        if (row.version() != request.version()) {
            throw conflict("VERSION_CONFLICT", "Production version does not match");
        }
        if (!"COMPLETADA".equals(row.state())) {
            throw conflict("INVALID_STATE_TRANSITION", "Only completed production can be corrected");
        }
        Integer beforeQuantity = row.quantityReal();
        if (beforeQuantity == null) {
            throw conflict("INVALID_STATE_TRANSITION", "Production has no real quantity");
        }
        UUID lotId = jdbc.sql("""
                SELECT id FROM lotes_productos
                WHERE tenant_id = :tenantId AND produccion_id = :productionId
                LIMIT 1
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query(UUID.class)
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Finished lot"));
        LotAvailable lot = finishedLotAvailable(tenantId, lotId);
        int available = lot.available();
        int delta = request.quantityReal() - beforeQuantity;
        if (delta < 0 && Math.abs(delta) > available) {
            throw inventoryConflict(
                    "CORRECTION_EXCEEDS_AVAILABLE",
                    "Correction exceeds available finished units");
        }
        Instant now = Instant.now();
        UUID correctionId = crypto.uuid();
        jdbc.sql("""
                INSERT INTO producciones_correcciones
                    (id, tenant_id, produccion_id, tipo, motivo,
                     before_json, after_json, solicitada_por, autorizada_por,
                     correlation_id, estado, created_at)
                VALUES (:id, :tenantId, :productionId, 'CANTIDAD_REAL', :reason,
                        CAST(:beforeJson AS jsonb), CAST(:afterJson AS jsonb),
                        :actorId, :authorizedId, :correlationId, 'APLICADA', :now)
                """)
                .param("id", correctionId)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .param("reason", request.reason())
                .param("beforeJson", json(Map.of("quantityReal", beforeQuantity)))
                .param("afterJson", json(Map.of("quantityReal", request.quantityReal())))
                .param("actorId", actorId)
                .param("authorizedId", request.authorizationId())
                .param("correlationId", productionId)
                .param("now", Timestamp.from(now))
                .update();
        jdbc.sql("""
                UPDATE producciones
                SET cantidad_real = :quantityReal,
                    estado = 'CORREGIDA_PARCIALMENTE',
                    version = version + 1,
                    updated_at = :now
                WHERE tenant_id = :tenantId AND id = :productionId
                """)
                .param("quantityReal", request.quantityReal())
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .update();
        if (delta != 0) {
            UUID movementId = crypto.uuid();
            jdbc.sql("""
                    INSERT INTO movimientos_productos
                        (id, tenant_id, producto_id, presentacion_id, lote_producto_id,
                         unidad_producto_id, tipo, cantidad_delta, referencia_tipo,
                         referencia_id, occurred_at, motivo, correlation_id)
                    VALUES (:id, :tenantId, :productId, NULL, :lotId,
                            NULL, 'CORRECCION', :delta, 'PRODUCCION_CORRECCION',
                            :correctionId, :now, :reason, :productionId)
                    """)
                    .param("id", movementId)
                    .param("tenantId", tenantId)
                    .param("productId", lot.productId())
                    .param("lotId", lotId)
                    .param("delta", delta)
                    .param("correctionId", correctionId)
                    .param("now", Timestamp.from(now))
                    .param("reason", request.reason())
                    .param("productionId", productionId)
                    .update();
        }
        updateFinishedLotState(tenantId, lotId);
        inventorySupport.audit(
                tenantId, actorId, "PRODUCTION_CORRECTED", "PRODUCTION",
                productionId, productionId,
                Map.of("quantityReal", beforeQuantity),
                Map.of("quantityReal", request.quantityReal()),
                request.reason());
        return new ProductionCorrectionView(
                correctionId,
                productionId,
                "APLICADA",
                String.valueOf(beforeQuantity),
                String.valueOf(request.quantityReal()),
                now);
    }

    @Transactional
    public ProductDiscardView discardProductLot(
            UUID lotId,
            ProductDiscardRequest request,
            String idempotencyKey) {
        inventorySupport.requireOwner(true);
        return inventorySupport.idempotent(
                "/api/v1/product-lots/" + lotId + "/discards",
                idempotencyKey,
                request,
                ProductDiscardView.class,
                () -> discardProductLotOnce(lotId, request));
    }

    private ProductDiscardView discardProductLotOnce(
            UUID lotId,
            ProductDiscardRequest request) {
        UUID tenantId = inventorySupport.tenantId();
        UUID actorId = inventorySupport.actorId();
        LotAvailable lot = jdbc.sql("""
                SELECT l.id, l.producto_id, l.cantidad_inicial
                FROM lotes_productos l
                WHERE l.tenant_id = :tenantId AND l.id = :lotId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query((rs, rowNum) -> new LotAvailable(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getInt("cantidad_inicial"),
                        0))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Finished lot"));
        LotAvailable availableLot = finishedLotAvailable(tenantId, lotId);
        if (request.quantity() > availableLot.available()) {
            throw inventoryConflict(
                    "INSUFFICIENT_STOCK",
                    "Discard quantity exceeds available finished units");
        }
        Instant now = Instant.now();
        jdbc.sql("""
                INSERT INTO movimientos_productos
                    (id, tenant_id, producto_id, presentacion_id, lote_producto_id,
                     unidad_producto_id, tipo, cantidad_delta, referencia_tipo,
                     referencia_id, occurred_at, motivo, correlation_id)
                VALUES (:id, :tenantId, :productId, NULL, :lotId,
                        NULL, 'DESCARTE', :quantity, 'PRODUCT_DISCARD',
                        :discardId, :now, :reason, :discardId)
                """)
                .param("id", crypto.uuid())
                .param("tenantId", tenantId)
                .param("productId", lot.productId())
                .param("lotId", lotId)
                .param("quantity", -request.quantity())
                .param("discardId", crypto.uuid())
                .param("now", Timestamp.from(now))
                .param("reason", request.reason())
                .update();
        updateFinishedLotState(tenantId, lotId);
        LotAvailable after = finishedLotAvailable(tenantId, lotId);
        String state = after.available() == 0
                ? "AGOTADO"
                : after.available() < lot.initialQuantity() ? "PARCIAL" : "DISPONIBLE";
        inventorySupport.audit(
                tenantId, actorId, "PRODUCT_LOT_DISCARDED", "FINISHED_LOT",
                lotId, lotId, null,
                Map.of("discardedQuantity", request.quantity(),
                        "availableQuantity", after.available()),
                request.reason());
        return new ProductDiscardView(
                lotId, request.quantity(), after.available(), state, now);
    }

    private void validateRecipeVersion(RecipeVersionCreateRequest request) {
        if (request == null
                || request.yield() == null
                || request.yield() <= 0
                || request.lines() == null
                || request.lines().isEmpty()) {
            throw validation("Recipe version requires yield and ingredient lines");
        }
        Map<Integer, Boolean> orderSeen = new HashMap<>();
        for (RecipeLineRequest line : request.lines()) {
            if (line.ingredientId() == null
                    || line.unitId() == null
                    || line.quantity() == null
                    || line.order() == null) {
                throw validation("Recipe line is incomplete");
            }
            BigDecimal quantity;
            try {
                quantity = new BigDecimal(line.quantity());
            } catch (NumberFormatException exception) {
                throw validation("Recipe line quantity is invalid");
            }
            if (quantity.signum() <= 0) {
                throw validation("Recipe line quantity must be positive");
            }
            units.requireQuantity(quantity, line.unitId());
            if (orderSeen.put(line.order(), Boolean.TRUE) != null) {
                throw validation("Recipe line order must be unique");
            }
            UUID tenantId = inventorySupport.tenantId();
            if (jdbc.sql("""
                    SELECT count(*) FROM ingredientes
                    WHERE tenant_id = :tenantId
                      AND id = :ingredientId
                      AND activo = TRUE
                    """)
                    .param("tenantId", tenantId)
                    .param("ingredientId", line.ingredientId())
                    .query(Long.class)
                    .single() == 0) {
                throw notFound("Ingredient");
            }
        }
    }

    private void requireProduct(UUID tenantId, UUID productId) {
        if (jdbc.sql("""
                SELECT count(*) FROM productos
                WHERE tenant_id = :tenantId AND id = :productId
                """)
                .param("tenantId", tenantId)
                .param("productId", productId)
                .query(Long.class)
                .single() == 0) {
            throw notFound("Product");
        }
    }

    private void insertRecipeVersion(
            UUID tenantId,
            UUID actorId,
            UUID recipeId,
            UUID versionId,
            int number,
            RecipeVersionCreateRequest request,
            Instant now) {
        jdbc.sql("""
                INSERT INTO recetas_versiones
                    (id, tenant_id, receta_id, numero_version, rendimiento,
                     notas, creada_at, creada_por, estado)
                VALUES (:id, :tenantId, :recipeId, :number, :yield,
                        :notes, :now, :actorId, 'VIGENTE')
                """)
                .param("id", versionId)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .param("number", number)
                .param("yield", request.yield())
                .param("notes", request.notes())
                .param("now", Timestamp.from(now))
                .param("actorId", actorId)
                .update();
        for (RecipeLineRequest line : request.lines()) {
            jdbc.sql("""
                    INSERT INTO recetas_versiones_detalle
                        (id, tenant_id, receta_version_id, ingrediente_id,
                         cantidad, unidad_id, es_opcional, orden)
                    VALUES (:id, :tenantId, :versionId, :ingredientId,
                            :quantity, :unitId, :optional, :order)
                    """)
                    .param("id", crypto.uuid())
                    .param("tenantId", tenantId)
                    .param("versionId", versionId)
                    .param("ingredientId", line.ingredientId())
                    .param("quantity", new BigDecimal(line.quantity())
                            .setScale(QUANTITY_SCALE, RoundingMode.HALF_UP))
                    .param("unitId", line.unitId())
                    .param("optional", line.optional())
                    .param("order", line.order())
                    .update();
        }
    }

    private RecipeVersionCreateRequest copyVersionRequest(
            UUID tenantId,
            UUID versionId) {
        RecipeVersionSource source = jdbc.sql("""
                SELECT rendimiento, notas
                FROM recetas_versiones
                WHERE tenant_id = :tenantId AND id = :versionId
                """)
                .param("tenantId", tenantId)
                .param("versionId", versionId)
                .query((rs, rowNum) -> new RecipeVersionSource(
                        rs.getInt("rendimiento"),
                        rs.getString("notas")))
                .single();
        List<RecipeLineRequest> lines = jdbc.sql("""
                SELECT ingrediente_id, cantidad, unidad_id, es_opcional, orden
                FROM recetas_versiones_detalle
                WHERE tenant_id = :tenantId AND receta_version_id = :versionId
                ORDER BY orden
                """)
                .param("tenantId", tenantId)
                .param("versionId", versionId)
                .query((rs, rowNum) -> new RecipeLineRequest(
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getBigDecimal("cantidad").toPlainString(),
                        rs.getObject("unidad_id", UUID.class),
                        rs.getBoolean("es_opcional"),
                        rs.getInt("orden")))
                .list();
        return new RecipeVersionCreateRequest(source.yield(), source.notes(), lines);
    }

    private List<RecipeVersionView> recipeVersions(
            UUID tenantId,
            UUID recipeId) {
        List<UUID> ids = jdbc.sql("""
                SELECT id
                FROM recetas_versiones
                WHERE tenant_id = :tenantId AND receta_id = :recipeId
                ORDER BY numero_version
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .query(UUID.class)
                .list();
        List<RecipeVersionView> result = new ArrayList<>();
        for (UUID id : ids) {
            result.add(recipeVersionView(tenantId, id));
        }
        return result;
    }

    private RecipeVersionView recipeVersionView(
            UUID tenantId,
            UUID versionId) {
        RecipeVersionSource source = jdbc.sql("""
                SELECT id, numero_version, rendimiento, notas,
                       estado, creada_at
                FROM recetas_versiones
                WHERE tenant_id = :tenantId AND id = :versionId
                """)
                .param("tenantId", tenantId)
                .param("versionId", versionId)
                .query((rs, rowNum) -> new RecipeVersionSource(
                        rs.getObject("id", UUID.class),
                        rs.getInt("numero_version"),
                        rs.getInt("rendimiento"),
                        rs.getString("notas"),
                        rs.getString("estado"),
                        rs.getTimestamp("creada_at").toInstant()))
                .single();
        List<RecipeLineView> lines = jdbc.sql("""
                SELECT d.id, d.ingrediente_id, i.nombre, d.cantidad,
                       d.unidad_id, u.codigo, d.es_opcional, d.orden
                FROM recetas_versiones_detalle d
                JOIN ingredientes i
                  ON i.tenant_id = d.tenant_id AND i.id = d.ingrediente_id
                JOIN unidades_medida u ON u.id = d.unidad_id
                WHERE d.tenant_id = :tenantId
                  AND d.receta_version_id = :versionId
                ORDER BY d.orden
                """)
                .param("tenantId", tenantId)
                .param("versionId", versionId)
                .query((rs, rowNum) -> new RecipeLineView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getString("nombre"),
                        rs.getBigDecimal("cantidad").toPlainString(),
                        rs.getObject("unidad_id", UUID.class),
                        rs.getString("codigo"),
                        rs.getBoolean("es_opcional"),
                        rs.getInt("orden")))
                .list();
        return new RecipeVersionView(
                source.id(),
                source.number(),
                source.yield(),
                source.notes(),
                source.state(),
                source.createdAt(),
                lines);
    }

    private RecipeView getRecipeView(UUID tenantId, UUID recipeId) {
        return jdbc.sql("""
                SELECT id, producto_id, nombre, rendimiento_referencia,
                       estado, version_actual, created_at, updated_at
                FROM recetas
                WHERE tenant_id = :tenantId AND id = :recipeId
                """)
                .param("tenantId", tenantId)
                .param("recipeId", recipeId)
                .query((rs, rowNum) -> new RecipeView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("rendimiento_referencia"),
                        rs.getString("estado"),
                        rs.getInt("version_actual"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()))
                .single();
    }

    private MoldView getMoldView(UUID tenantId, UUID moldId) {
        return jdbc.sql("""
                SELECT m.id, m.nombre, m.capacidad, m.unidad_capacidad_id,
                       u.codigo, m.cantidad_fisica, m.activo, m.version
                FROM moldes m
                JOIN unidades_medida u ON u.id = m.unidad_capacidad_id
                WHERE m.tenant_id = :tenantId AND m.id = :moldId
                """)
                .param("tenantId", tenantId)
                .param("moldId", moldId)
                .query((rs, rowNum) -> new MoldView(
                        rs.getObject("id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("capacidad"),
                        rs.getObject("unidad_capacidad_id", UUID.class),
                        rs.getString("codigo"),
                        rs.getInt("cantidad_fisica"),
                        rs.getBoolean("activo"),
                        rs.getLong("version")))
                .single();
    }

    private CalculatedPlan calculatePlan(
            UUID tenantId,
            UUID recipeVersionId,
            int targetQuantity) {
        RecipeVersionIdentity version = jdbc.sql("""
                SELECT rv.id, rv.receta_id, rv.rendimiento
                FROM recetas_versiones rv
                WHERE rv.tenant_id = :tenantId AND rv.id = :versionId
                """)
                .param("tenantId", tenantId)
                .param("versionId", recipeVersionId)
                .query((rs, rowNum) -> new RecipeVersionIdentity(
                        rs.getObject("id", UUID.class),
                        rs.getObject("receta_id", UUID.class),
                        rs.getInt("rendimiento")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Recipe version"));

        List<MoldCandidate> candidates = jdbc.sql("""
                SELECT m.id, m.nombre, rm.capacidad_efectiva,
                       m.cantidad_fisica
                FROM recetas_moldes rm
                JOIN moldes m
                  ON m.tenant_id = rm.tenant_id AND m.id = rm.molde_id
                WHERE rm.tenant_id = :tenantId
                  AND rm.receta_id = :recipeId
                  AND m.activo = TRUE
                ORDER BY rm.capacidad_efectiva * m.cantidad_fisica DESC, m.id
                """)
                .param("tenantId", tenantId)
                .param("recipeId", version.recipeId())
                .query((rs, rowNum) -> new MoldCandidate(
                        rs.getObject("id", UUID.class),
                        rs.getString("nombre"),
                        rs.getInt("capacidad_efectiva"),
                        rs.getInt("cantidad_fisica")))
                .list();

        MoldSelection selection = selectMolds(targetQuantity, candidates);
        List<PlanMoldView> planMolds = new ArrayList<>();
        for (MoldCandidate candidate : selection.candidates()) {
            planMolds.add(new PlanMoldView(
                    candidate.id(),
                    candidate.name(),
                    candidate.effectiveCapacity() * candidate.physicalQuantity(),
                    candidate.effectiveCapacity(),
                    candidate.physicalQuantity()));
        }

        Map<UUID, BigDecimal> requirements = new LinkedHashMap<>();
        List<PlanSupplyView> supply = new ArrayList<>();
        List<RecipeLineVersion> lines = jdbc.sql("""
                SELECT d.ingrediente_id, d.cantidad, d.unidad_id,
                       d.es_opcional, i.nombre, i.unidad_inventario_id
                FROM recetas_versiones_detalle d
                JOIN ingredientes i
                  ON i.tenant_id = d.tenant_id AND i.id = d.ingrediente_id
                WHERE d.tenant_id = :tenantId
                  AND d.receta_version_id = :versionId
                ORDER BY d.orden
                """)
                .param("tenantId", tenantId)
                .param("versionId", recipeVersionId)
                .query((rs, rowNum) -> new RecipeLineVersion(
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getBigDecimal("cantidad"),
                        rs.getObject("unidad_id", UUID.class),
                        rs.getObject("unidad_inventario_id", UUID.class),
                        rs.getBoolean("es_opcional"),
                        rs.getString("nombre")))
                .list();
        for (RecipeLineVersion line : lines) {
            BigDecimal perYield = line.quantity()
                    .multiply(BigDecimal.valueOf(targetQuantity))
                    .divide(BigDecimal.valueOf(version.yield()), QUANTITY_SCALE,
                            RoundingMode.HALF_UP);
            BigDecimal baseQuantity = units.convert(
                    perYield, line.lineUnitId(), line.baseUnitId());
            requirements.merge(
                    line.ingredientId(),
                    baseQuantity,
                    BigDecimal::add);
        }
        for (Map.Entry<UUID, BigDecimal> entry : requirements.entrySet()) {
            UUID ingredientId = entry.getKey();
            RecipeLineVersion line = lines.stream()
                    .filter(item -> item.ingredientId().equals(ingredientId))
                    .findFirst()
                    .orElseThrow(() -> notFound("Recipe ingredient"));
            BigDecimal available = inventorySupport.availableBalance(
                    tenantId, ingredientId);
            UnitView baseUnit = units.requireUnit(line.baseUnitId());
            supply.add(new PlanSupplyView(
                    ingredientId,
                    line.ingredientName(),
                    entry.getValue().setScale(QUANTITY_SCALE, RoundingMode.HALF_UP).toPlainString(),
                    baseUnit.id(),
                    baseUnit.code(),
                    line.optional(),
                    available.setScale(QUANTITY_SCALE, RoundingMode.HALF_UP).toPlainString(),
                    available.compareTo(entry.getValue()) >= 0));
        }

        boolean sufficient = supply.stream().allMatch(PlanSupplyView::sufficient);
        UUID planId = crypto.uuid();
        String canonical = json(Map.of(
                "recipeVersionId", recipeVersionId.toString(),
                "quantity", targetQuantity,
                "rounds", selection.rounds(),
                "surplus", selection.surplus(),
                "molds", planMolds.stream().map(PlanMoldView::moldId).map(UUID::toString).toList(),
                "supply", supply.stream()
                        .map(item -> item.ingredientId().toString() + "=" + item.requiredQuantity())
                        .toList(),
                "available", supply.stream()
                        .map(item -> item.ingredientId().toString() + "=" + item.availableQuantity())
                        .toList()));
        String planHash = crypto.hex(crypto.sha256(canonical));
        ProductionPlanView view = new ProductionPlanView(
                planId,
                recipeVersionId,
                targetQuantity,
                selection.rounds(),
                selection.surplus(),
                planMolds,
                supply,
                planHash,
                Instant.now().plus(Duration.ofMinutes(15)),
                sufficient);
        return new CalculatedPlan(view, requirements);
    }

    private MoldSelection selectMolds(
            int targetQuantity,
            List<MoldCandidate> candidates) {
        if (candidates.isEmpty()) {
            return new MoldSelection(List.of(), 0, 0);
        }
        MoldSelection best = null;
        int limit = Math.min(candidates.size(), 20);
        for (int mask = 1; mask < (1 << limit); mask++) {
            List<MoldCandidate> selected = new ArrayList<>();
            int simultaneous = 0;
            for (int index = 0; index < limit; index++) {
                if ((mask & (1 << index)) != 0) {
                    MoldCandidate candidate = candidates.get(index);
                    selected.add(candidate);
                    simultaneous += candidate.effectiveCapacity()
                            * candidate.physicalQuantity();
                }
            }
            if (simultaneous <= 0) {
                continue;
            }
            int rounds = (targetQuantity + simultaneous - 1) / simultaneous;
            int surplus = rounds * simultaneous - targetQuantity;
            MoldSelection candidateSelection =
                    new MoldSelection(selected, rounds, surplus);
            if (best == null
                    || candidateSelection.rounds() < best.rounds()
                    || (candidateSelection.rounds() == best.rounds()
                    && candidateSelection.surplus() < best.surplus())
                    || (candidateSelection.rounds() == best.rounds()
                    && candidateSelection.surplus() == best.surplus()
                    && candidateSelection.candidates().size() < best.candidates().size())) {
                best = candidateSelection;
            }
        }
        if (best == null) {
            throw validation("No compatible mold is available");
        }
        return best;
    }

    private void insertProductionBatches(
            UUID tenantId,
            UUID productionId,
            int quantity,
            List<PlanMoldView> molds) {
        if (molds.isEmpty()) {
            throw validation("No compatible mold is associated with the recipe");
        }
        int remaining = quantity;
        int batchNumber = 1;
        while (remaining > 0) {
            for (PlanMoldView mold : molds) {
                if (remaining <= 0) {
                    break;
                }
                int planned = Math.min(
                        mold.effectiveCapacity() * mold.physicalQuantity(),
                        remaining);
                jdbc.sql("""
                        INSERT INTO producciones_tandas
                            (id, tenant_id, produccion_id, molde_id, numero_tanda,
                             cantidad_planificada, estado)
                        VALUES (:id, :tenantId, :productionId, :moldId, :batchNumber,
                                :planned, 'PLANIFICADA')
                        """)
                        .param("id", crypto.uuid())
                        .param("tenantId", tenantId)
                        .param("productionId", productionId)
                        .param("moldId", mold.moldId())
                        .param("batchNumber", batchNumber)
                        .param("planned", planned)
                        .update();
                remaining -= planned;
            }
            batchNumber++;
        }
    }

    private void insertProductionIngredientSnapshots(
            UUID tenantId,
            UUID productionId,
            Map<UUID, BigDecimal> requirements) {
        for (Map.Entry<UUID, BigDecimal> requirement : requirements.entrySet()) {
            IngredientSnapshotSnapshot snapshot = jdbc.sql("""
                    SELECT i.nombre, i.unidad_inventario_id, u.codigo
                    FROM ingredientes i
                    JOIN unidades_medida u ON u.id = i.unidad_inventario_id
                    WHERE i.tenant_id = :tenantId AND i.id = :ingredientId
                    """)
                    .param("tenantId", tenantId)
                    .param("ingredientId", requirement.getKey())
                    .query((rs, rowNum) -> new IngredientSnapshotSnapshot(
                            rs.getString("nombre"),
                            rs.getObject("unidad_inventario_id", UUID.class),
                            rs.getString("codigo")))
                    .single();
            jdbc.sql("""
                    INSERT INTO producciones_ingredientes_snapshot
                        (id, tenant_id, produccion_id, ingrediente_id,
                         nombre_snapshot, cantidad_planificada, unidad_snapshot,
                         lote_id, costo_completo)
                    VALUES (:id, :tenantId, :productionId, :ingredientId,
                            :name, :quantity, :unitCode, NULL, FALSE)
                    """)
                    .param("id", crypto.uuid())
                    .param("tenantId", tenantId)
                    .param("productionId", productionId)
                    .param("ingredientId", requirement.getKey())
                    .param("name", snapshot.name())
                    .param("quantity", requirement.getValue())
                    .param("unitCode", snapshot.unitCode())
                    .update();
        }
    }

    private ProductionRow productionRowForUpdate(
            UUID tenantId,
            UUID productionId) {
        return jdbc.sql("""
                SELECT id, receta_id, receta_version_id, cantidad_solicitada,
                       cantidad_real, estado, creada_por, version
                FROM producciones
                WHERE tenant_id = :tenantId AND id = :productionId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query((rs, rowNum) -> new ProductionRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("receta_id", UUID.class),
                        rs.getObject("receta_version_id", UUID.class),
                        rs.getInt("cantidad_solicitada"),
                        rs.getObject("cantidad_real", Integer.class),
                        rs.getString("estado"),
                        rs.getObject("creada_por", UUID.class),
                        rs.getLong("version")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Production"));
    }

    private ProductionView getProductionView(
            UUID tenantId,
            UUID productionId) {
        ProductionRowData row = jdbc.sql("""
                SELECT id, numero, receta_id, receta_version_id,
                       cantidad_solicitada, cantidad_real, estado,
                       costo_total, costo_completo, created_at,
                       iniciada_at, finalizada_at, cancelada_at, version
                FROM producciones
                WHERE tenant_id = :tenantId AND id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query((rs, rowNum) -> new ProductionRowData(
                        rs.getObject("id", UUID.class),
                        rs.getString("numero"),
                        rs.getObject("receta_id", UUID.class),
                        rs.getObject("receta_version_id", UUID.class),
                        rs.getInt("cantidad_solicitada"),
                        rs.getObject("cantidad_real", Integer.class),
                        rs.getString("estado"),
                        rs.getBigDecimal("costo_total"),
                        rs.getBoolean("costo_completo"),
                        rs.getTimestamp("created_at").toInstant(),
                        instant(rs.getTimestamp("iniciada_at")),
                        instant(rs.getTimestamp("finalizada_at")),
                        instant(rs.getTimestamp("cancelada_at")),
                        rs.getLong("version")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Production"));
        ProductionReservationView reservation = getProductionReservationView(
                tenantId, productionId);
        Integer maxBatch = jdbc.sql("""
                SELECT COALESCE(MAX(numero_tanda), 0)
                FROM producciones_tandas
                WHERE tenant_id = :tenantId AND produccion_id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query(Integer.class)
                .single();
        Integer plannedTotal = jdbc.sql("""
                SELECT COALESCE(SUM(cantidad_planificada), 0)
                FROM producciones_tandas
                WHERE tenant_id = :tenantId AND produccion_id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query(Integer.class)
                .single();
        int surplus = Math.max(0,
                plannedTotal - row.quantityRequested());
        return new ProductionView(
                row.id(),
                row.number(),
                row.recipeId(),
                row.recipeVersionId(),
                row.quantityRequested(),
                row.quantityReal(),
                row.state(),
                maxBatch,
                surplus,
                row.costComplete(),
                moneyOrNull(row.costTotal()),
                row.createdAt(),
                row.startedAt(),
                row.completedAt(),
                row.cancelledAt(),
                row.version(),
                reservation);
    }

    private ProductionReservationView getProductionReservationView(
            UUID tenantId,
            UUID productionId) {
        ReservationRow reservation = jdbc.sql("""
                SELECT id, estado, version
                FROM reservas_insumos
                WHERE tenant_id = :tenantId
                  AND operacion_tipo = 'PRODUCCION'
                  AND operacion_id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query((rs, rowNum) -> new ReservationRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("estado"),
                        rs.getLong("version")))
                .list()
                .stream()
                .findFirst()
                .orElse(null);
        if (reservation == null) {
            return null;
        }
        List<ProductionReservationLineView> lines = jdbc.sql("""
                SELECT d.ingrediente_id, d.lote_id,
                       d.cantidad_reservada, d.unidad_id
                FROM reservas_insumos_detalle d
                WHERE d.tenant_id = :tenantId
                  AND d.reserva_id = :reservationId
                ORDER BY d.ingrediente_id, d.lote_id
                """)
                .param("tenantId", tenantId)
                .param("reservationId", reservation.id())
                .query((rs, rowNum) -> new ProductionReservationLineView(
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getObject("lote_id", UUID.class),
                        rs.getBigDecimal("cantidad_reservada").toPlainString(),
                        rs.getObject("unidad_id", UUID.class)))
                .list();
        return new ProductionReservationView(
                reservation.id(), reservation.state(),
                reservation.version(), lines);
    }

    private CostSnapshot productionCost(
            UUID tenantId,
            UUID productionId) {
        List<ConsumptionCostLine> costs = jdbc.sql("""
                SELECT ABS(cantidad_delta) AS quantity,
                       costo_unitario_snapshot AS unit_cost
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId
                  AND referencia_tipo = 'PRODUCCION'
                  AND referencia_id = :productionId
                  AND tipo = 'CONSUMO'
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query((rs, rowNum) -> new ConsumptionCostLine(
                        rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("unit_cost")))
                .list();
        BigDecimal total = BigDecimal.ZERO;
        boolean complete = !costs.isEmpty();
        for (ConsumptionCostLine cost : costs) {
            if (cost.unitCost() == null) {
                complete = false;
                continue;
            }
            total = total.add(cost.quantity().multiply(cost.unitCost()));
        }
        if (!complete) {
            jdbc.sql("""
                    UPDATE producciones
                    SET costo_total = NULL, costo_completo = FALSE
                    WHERE tenant_id = :tenantId AND id = :productionId
                    """)
                    .param("tenantId", tenantId)
                    .param("productionId", productionId)
                    .update();
            return new CostSnapshot(false, null, null);
        }
        total = total.setScale(2, RoundingMode.HALF_UP);
        Integer quantityReal = jdbc.sql("""
                SELECT cantidad_real
                FROM producciones
                WHERE tenant_id = :tenantId AND id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query(Integer.class)
                .single();
        BigDecimal unit = quantityReal == null || quantityReal == 0
                ? null
                : total.divide(BigDecimal.valueOf(quantityReal), COST_SCALE,
                        RoundingMode.HALF_UP);
        jdbc.sql("""
                UPDATE producciones
                SET costo_total = :total, costo_completo = TRUE
                WHERE tenant_id = :tenantId AND id = :productionId
                """)
                .param("total", total)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .update();
        return new CostSnapshot(true, total, unit);
    }

    private UUID productionProductId(UUID tenantId, UUID productionId) {
        return jdbc.sql("""
                SELECT r.producto_id
                FROM producciones p
                JOIN recetas r
                  ON r.tenant_id = p.tenant_id AND r.id = p.receta_id
                WHERE p.tenant_id = :tenantId AND p.id = :productionId
                """)
                .param("tenantId", tenantId)
                .param("productionId", productionId)
                .query(UUID.class)
                .single();
    }

    private UUID unitIdForCode(String code) {
        return jdbc.sql("""
                SELECT id FROM unidades_medida
                WHERE codigo = :code
                """)
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    private UnitView ingredientBaseUnit(UUID tenantId, UUID ingredientId) {
        UUID unitId = jdbc.sql("""
                SELECT unidad_inventario_id
                FROM ingredientes
                WHERE tenant_id = :tenantId AND id = :ingredientId
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query(UUID.class)
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Ingredient"));
        return units.requireUnit(unitId);
    }

    private LotAvailable finishedLotAvailable(
            UUID tenantId,
            UUID lotId) {
        LotAvailable base = jdbc.sql("""
                SELECT id, producto_id, cantidad_inicial
                FROM lotes_productos
                WHERE tenant_id = :tenantId AND id = :lotId
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query((rs, rowNum) -> new LotAvailable(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getInt("cantidad_inicial"),
                        0))
                .single();
        int delta = jdbc.sql("""
                SELECT COALESCE(SUM(cantidad_delta), 0)
                FROM movimientos_productos
                WHERE tenant_id = :tenantId
                  AND lote_producto_id = :lotId
                  AND tipo <> 'PRODUCCION'
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query(Integer.class)
                .single();
        int available = base.initialQuantity() + delta;
        if (available < 0) {
            throw inventoryConflict(
                    "INVALID_LOT_BALANCE",
                    "Finished lot balance is invalid");
        }
        return new LotAvailable(
                base.id(), base.productId(), base.initialQuantity(), available);
    }

    private void updateFinishedLotState(
            UUID tenantId,
            UUID lotId) {
        LotAvailable lot = finishedLotAvailable(tenantId, lotId);
        String state = lot.available() == 0
                ? "AGOTADO"
                : lot.available() < lot.initialQuantity()
                        ? "PARCIAL"
                        : "DISPONIBLE";
        jdbc.sql("""
                UPDATE lotes_productos
                SET estado = :state
                WHERE tenant_id = :tenantId AND id = :lotId
                """)
                .param("state", state)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .update();
    }

    private FinishedLotView getFinishedLotView(
            UUID tenantId,
            UUID lotId) {
        LotRow lot = jdbc.sql("""
                SELECT id, producto_id, produccion_id, fecha_produccion,
                       cantidad_inicial, costo_total, costo_unitario,
                       costo_completo, estado
                FROM lotes_productos
                WHERE tenant_id = :tenantId AND id = :lotId
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query((rs, rowNum) -> new LotRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("producto_id", UUID.class),
                        rs.getObject("produccion_id", UUID.class),
                        rs.getTimestamp("fecha_produccion").toInstant(),
                        rs.getInt("cantidad_inicial"),
                        rs.getBigDecimal("costo_total"),
                        rs.getBigDecimal("costo_unitario"),
                        rs.getBoolean("costo_completo"),
                        rs.getString("estado")))
                .single();
        LotAvailable available = finishedLotAvailable(tenantId, lotId);
        return new FinishedLotView(
                lot.id(),
                lot.productId(),
                lot.productionId(),
                lot.producedAt(),
                lot.initialQuantity(),
                available.available(),
                moneyOrNull(lot.costTotal()),
                costOrNull(lot.costUnit()),
                lot.costComplete(),
                lot.state());
    }

    private PageSpec pageSpec(
            int page,
            int size,
            String sort,
            Map<String, String> allowed) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(MAX_PAGE_SIZE, size));
        String[] parts = sort == null ? new String[]{"name", "asc"} : sort.split(",");
        String key = parts[0].trim();
        String direction = parts.length > 1
                && "desc".equalsIgnoreCase(parts[1].trim()) ? "DESC" : "ASC";
        String column = allowed.getOrDefault(key, allowed.values().iterator().next());
        return new PageSpec(safePage, safeSize, column, direction);
    }

    private <T> InventoryDtos.PageResponse<T> page(
            List<T> items,
            PageSpec spec,
            long total) {
        int totalPages = (int) ((total + spec.size() - 1) / spec.size());
        return new InventoryDtos.PageResponse<>(
                items,
                spec.page(),
                spec.size(),
                total,
                totalPages,
                spec.column() + "," + spec.direction().toLowerCase());
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException exception) {
            throw validation("Unable to build production snapshot");
        }
    }

    private Instant instant(java.sql.Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private String moneyOrNull(BigDecimal value) {
        return value == null
                ? null
                : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String costOrNull(BigDecimal value) {
        return value == null
                ? null
                : value.setScale(COST_SCALE, RoundingMode.HALF_UP).toPlainString();
    }

    private static ProductionException notFound(String resource) {
        return new ProductionException(
                HttpStatus.NOT_FOUND,
                "TENANT_RESOURCE_NOT_FOUND",
                resource + " was not found");
    }

    private static ProductionException validation(String message) {
        return new ProductionException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                message);
    }

    private static ProductionException conflict(String code, String message) {
        return new ProductionException(HttpStatus.CONFLICT, code, message);
    }

    private static ProductionException inventoryConflict(String code, String message) {
        return new ProductionException(HttpStatus.CONFLICT, code, message);
    }

    private record PageSpec(
            int page,
            int size,
            String column,
            String direction) {
        int offset() {
            return page * size;
        }
    }

    private record RecipeVersionRow(UUID id, int currentVersion) {
    }

    private record RecipeSource(
            UUID id,
            UUID productId,
            int referenceYield,
            int currentVersion) {
    }

    private record RecipeVersionSource(
            UUID id,
            int number,
            int yield,
            String notes,
            String state,
            Instant createdAt) {

        private RecipeVersionSource(int yield, String notes) {
            this(null, 0, yield, notes, null, null);
        }
    }

    private record MoldRow(UUID id, String name, boolean active) {
    }

    private record RecipeIdentity(UUID recipeId) {
    }

    private record RecipeVersionIdentity(
            UUID id,
            UUID recipeId,
            int yield) {
    }

    private record MoldCandidate(
            UUID id,
            String name,
            int effectiveCapacity,
            int physicalQuantity) {
    }

    private record MoldSelection(
            List<MoldCandidate> candidates,
            int rounds,
            int surplus) {
    }

    private record RecipeLineVersion(
            UUID ingredientId,
            BigDecimal quantity,
            UUID lineUnitId,
            UUID baseUnitId,
            boolean optional,
            String ingredientName) {
    }

    private record CalculatedPlan(
            ProductionPlanView view,
            Map<UUID, BigDecimal> requirements) {
    }

    private record IngredientSnapshotSnapshot(
            String name,
            UUID unitId,
            String unitCode) {
    }

    private record ProductionRow(
            UUID id,
            UUID recipeId,
            UUID recipeVersionId,
            int quantityRequested,
            Integer quantityReal,
            String state,
            UUID createdBy,
            long version) {
    }

    private record ProductionRowData(
            UUID id,
            String number,
            UUID recipeId,
            UUID recipeVersionId,
            int quantityRequested,
            Integer quantityReal,
            String state,
            BigDecimal costTotal,
            boolean costComplete,
            Instant createdAt,
            Instant startedAt,
            Instant completedAt,
            Instant cancelledAt,
            long version) {
    }

    private record ReservationRow(
            UUID id,
            String state,
            long version) {
    }

    private record CostSnapshot(
            boolean complete,
            BigDecimal total,
            BigDecimal unit) {
    }

    private record ConsumptionCostLine(
            BigDecimal quantity,
            BigDecimal unitCost) {
    }

    private record LotAvailable(
            UUID id,
            UUID productId,
            int initialQuantity,
            int available) {
    }

    private record LotRow(
            UUID id,
            UUID productId,
            UUID productionId,
            Instant producedAt,
            int initialQuantity,
            BigDecimal costTotal,
            BigDecimal costUnit,
            boolean costComplete,
            String state) {
    }

    private record RecipeMoldsResult(
            List<RecipeMoldView> items) {
    }
}
