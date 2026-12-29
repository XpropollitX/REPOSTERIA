package com.reposteria.backend.inventory;

import com.reposteria.backend.identity.IdentityCrypto;
import com.reposteria.backend.inventory.InventoryDtos.PageResponse;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCorrectionLineRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCorrectionLineView;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCorrectionRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCorrectionView;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseCreateRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseDetailView;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseLineRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseLineView;
import com.reposteria.backend.inventory.InventoryDtos.PurchasePaymentRequest;
import com.reposteria.backend.inventory.InventoryDtos.PurchaseView;
import com.reposteria.backend.inventory.InventoryDtos.IngredientLotView;
import com.reposteria.backend.inventory.InventoryDtos.UnitView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import static com.reposteria.backend.inventory.InventorySupport.decimal;
import static com.reposteria.backend.inventory.InventorySupport.decimalRequired;
import static com.reposteria.backend.inventory.InventorySupport.money;
import static com.reposteria.backend.inventory.InventorySupport.notFound;

@Service
public class PurchaseService {

    private final JdbcClient jdbc;
    private final InventorySupport support;
    private final UnitConversionService units;
    private final IdentityCrypto crypto;
    private final ObjectMapper objectMapper;

    public PurchaseService(
            JdbcClient jdbc,
            InventorySupport support,
            UnitConversionService units,
            IdentityCrypto crypto,
            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.support = support;
        this.units = units;
        this.crypto = crypto;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public PageResponse<PurchaseView> listPurchases(
            Instant from,
            Instant to,
            String number,
            int page,
            int size,
            String sort) {
        support.requireOwner(false);
        Page pageSpec = page(page, size, sort, Map.of(
                "purchasedAt", "fecha_compra",
                "number", "numero",
                "total", "total"));
        if (from != null && to != null && from.isAfter(to)) {
            throw validation("The from date must not be after the to date");
        }
        UUID tenantId = support.tenantId();
        String filter = """
                tenant_id = :tenantId
                AND (CAST(:from AS timestamptz) IS NULL OR fecha_compra >= :from)
                AND (CAST(:to AS timestamptz) IS NULL OR fecha_compra <= :to)
                AND (CAST(:number AS text) IS NULL OR numero = :number)
                """;
        long totalCount = jdbc.sql("SELECT count(*) FROM compras WHERE " + filter)
                .param("tenantId", tenantId)
                .param("from", from == null ? null : Timestamp.from(from))
                .param("to", to == null ? null : Timestamp.from(to))
                .param("number", number == null || number.isBlank() ? null : number.trim())
                .query(Long.class)
                .single();
        List<PurchaseView> items = jdbc.sql("""
                SELECT id, numero, fecha_compra, proveedor_nombre_snapshot, subtotal, total,
                       moneda, pagada_at, metodo_pago, referencia_pago, observacion
                FROM compras
                WHERE %s
                ORDER BY %s %s, id
                LIMIT :limit OFFSET :offset
                """.formatted(filter, pageSpec.sortColumn(), pageSpec.direction()))
                .param("tenantId", tenantId)
                .param("from", from == null ? null : Timestamp.from(from))
                .param("to", to == null ? null : Timestamp.from(to))
                .param("number", number == null || number.isBlank() ? null : number.trim())
                .param("limit", pageSpec.size())
                .param("offset", pageSpec.offset())
                .query((rs, rowNum) -> purchaseView(rs))
                .list();
        return new PageResponse<>(
                items,
                pageSpec.number(),
                pageSpec.size(),
                totalCount,
                totalCount == 0 ? 0 : (int) ((totalCount + pageSpec.size() - 1) / pageSpec.size()),
                pageSpec.sortField() + "," + pageSpec.direction().toLowerCase(Locale.ROOT));
    }

    @Transactional
    public PurchaseDetailView createPurchase(PurchaseCreateRequest request, String idempotencyKey) {
        support.requireOwner(true);
        return support.idempotent(
                "/api/v1/purchases",
                idempotencyKey,
                request,
                PurchaseDetailView.class,
                () -> createPurchaseOnce(request));
    }

    private PurchaseDetailView createPurchaseOnce(PurchaseCreateRequest request) {
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        validatePayment(request.payment());

        List<PreparedLine> lines = prepareLines(request.lines());
        lines.stream()
                .map(PreparedLine::ingredientId)
                .distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .forEach(ingredientId -> support.lockIngredient(tenantId, ingredientId));
        for (PreparedLine line : lines) {
            requireActiveIngredient(tenantId, line.ingredientId());
            UUID currentBaseUnit = ingredientBaseUnit(tenantId, line.ingredientId());
            if (!currentBaseUnit.equals(line.baseUnitId())) {
                throw new InventoryException(
                        HttpStatus.CONFLICT, "INGREDIENT_UNIT_CHANGED", "Ingredient unit changed during purchase");
            }
        }

        BigDecimal subtotal = lines.stream()
                .map(PreparedLine::totalPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.UNNECESSARY);
        if (subtotal.signum() <= 0) {
            throw validation("Purchase total must be greater than zero");
        }
        UUID purchaseId = crypto.uuid();
        String number = purchaseId.toString().replace("-", "").toUpperCase(Locale.ROOT);
        Instant paidAt = Instant.now();
        jdbc.sql("""
                INSERT INTO compras
                    (id, tenant_id, numero, fecha_compra, proveedor_nombre_snapshot,
                     subtotal, total, estado, observacion, pagada_at, metodo_pago,
                     referencia_pago, creado_por)
                VALUES (:id, :tenantId, :number, :purchasedAt, :supplier,
                        :subtotal, :total, 'REGISTRADA', :note, :paidAt, :method,
                        :paymentReference, :actorId)
                """)
                .param("id", purchaseId)
                .param("tenantId", tenantId)
                .param("number", number)
                .param("purchasedAt", Timestamp.from(request.purchasedAt()))
                .param("supplier", nullableTrim(request.supplierNameSnapshot()))
                .param("subtotal", subtotal)
                .param("total", subtotal)
                .param("note", nullableTrim(request.note()))
                .param("paidAt", Timestamp.from(paidAt))
                .param("method", request.payment().method())
                .param("paymentReference", nullableTrim(request.payment().reference()))
                .param("actorId", actorId)
                .update();

        List<UUID> lotIds = new ArrayList<>();
        for (PreparedLine line : lines) {
            UUID lineId = crypto.uuid();
            UUID lotId = crypto.uuid();
            UUID movementId = crypto.uuid();
            jdbc.sql("""
                    INSERT INTO lotes_ingredientes
                        (id, tenant_id, ingrediente_id, tipo_origen, fecha_ingreso,
                         cantidad_inicial, costo_unitario, costo_desconocido, referencia,
                         unidad_compra_id, cantidad_compra)
                    VALUES (:id, :tenantId, :ingredientId, 'COMPRA', :purchasedAt,
                            :quantityBase, :baseUnitCost, FALSE, :reference,
                            :purchaseUnitId, :purchasedQuantity)
                    """)
                    .param("id", lotId)
                    .param("tenantId", tenantId)
                    .param("ingredientId", line.ingredientId())
                    .param("purchasedAt", Timestamp.from(request.purchasedAt()))
                    .param("quantityBase", line.quantityBase())
                    .param("baseUnitCost", line.baseUnitCost())
                    .param("reference", "Compra " + number)
                    .param("purchaseUnitId", line.purchaseUnitId())
                    .param("purchasedQuantity", line.quantity())
                    .update();
            jdbc.sql("""
                    INSERT INTO compras_detalle
                        (id, tenant_id, compra_id, ingrediente_id, cantidad,
                         unidad_compra_id, cantidad_base, unidad_base_id, precio_unitario,
                         precio_total, costo_unitario_base, lote_id)
                    VALUES (:id, :tenantId, :purchaseId, :ingredientId, :quantity,
                            :purchaseUnitId, :quantityBase, :baseUnitId, :unitPrice,
                            :totalPrice, :baseUnitCost, :lotId)
                    """)
                    .param("id", lineId)
                    .param("tenantId", tenantId)
                    .param("purchaseId", purchaseId)
                    .param("ingredientId", line.ingredientId())
                    .param("quantity", line.quantity())
                    .param("purchaseUnitId", line.purchaseUnitId())
                    .param("quantityBase", line.quantityBase())
                    .param("baseUnitId", line.baseUnitId())
                    .param("unitPrice", line.unitPrice())
                    .param("totalPrice", line.totalPrice())
                    .param("baseUnitCost", line.baseUnitCost())
                    .param("lotId", lotId)
                    .update();
            jdbc.sql("""
                    UPDATE lotes_ingredientes
                    SET compra_detalle_id = :lineId
                    WHERE tenant_id = :tenantId AND id = :lotId AND compra_detalle_id IS NULL
                    """)
                    .param("lineId", lineId)
                    .param("tenantId", tenantId)
                    .param("lotId", lotId)
                    .update();
            jdbc.sql("""
                    INSERT INTO movimientos_ingredientes
                        (id, tenant_id, ingrediente_id, lote_id, tipo, cantidad_delta, unidad_id,
                         costo_unitario_snapshot, referencia_tipo, referencia_id, ocurrido_at,
                         motivo, origen, correlation_id, creado_por)
                    VALUES (:id, :tenantId, :ingredientId, :lotId, 'COMPRA', :quantity,
                            :baseUnitId, :unitCost, 'COMPRA_DETALLE', :lineId, :purchasedAt,
                            :reason, 'MANUAL', :purchaseId, :actorId)
                    """)
                    .param("id", movementId)
                    .param("tenantId", tenantId)
                    .param("ingredientId", line.ingredientId())
                    .param("lotId", lotId)
                    .param("quantity", line.quantityBase())
                    .param("baseUnitId", line.baseUnitId())
                    .param("unitCost", line.baseUnitCost())
                    .param("lineId", lineId)
                    .param("purchasedAt", Timestamp.from(request.purchasedAt()))
                    .param("reason", "Compra " + number)
                    .param("purchaseId", purchaseId)
                    .param("actorId", actorId)
                    .update();
            jdbc.sql("""
                    INSERT INTO historial_precios_compra
                        (id, tenant_id, ingrediente_id, compra_detalle_id, precio_unitario,
                         unidad_id, fecha_vigencia)
                    VALUES (:id, :tenantId, :ingredientId, :lineId, :unitPrice,
                            :purchaseUnitId, :purchasedAt)
                    """)
                    .param("id", crypto.uuid())
                    .param("tenantId", tenantId)
                    .param("ingredientId", line.ingredientId())
                    .param("lineId", lineId)
                    .param("unitPrice", line.unitPrice())
                    .param("purchaseUnitId", line.purchaseUnitId())
                    .param("purchasedAt", Timestamp.from(request.purchasedAt()))
                    .update();
            lotIds.add(lotId);
        }

        PurchaseDetailView result = getPurchase(tenantId, purchaseId);
        support.audit(
                tenantId, actorId, "PURCHASE_CREATED", "PURCHASE",
                purchaseId, purchaseId, null, result.purchase(), null);
        return result;
    }

    @Transactional(readOnly = true)
    public PurchaseDetailView getPurchase(UUID purchaseId) {
        support.requireOwner(false);
        return getPurchase(support.tenantId(), purchaseId);
    }

    @Transactional
    public PurchaseCorrectionView correctPurchase(
            UUID purchaseId,
            PurchaseCorrectionRequest request,
            String idempotencyKey) {
        support.requireOwner(true);
        return support.idempotent(
                "/api/v1/purchases/" + purchaseId + "/corrections",
                idempotencyKey,
                request,
                PurchaseCorrectionView.class,
                () -> correctPurchaseOnce(purchaseId, request));
    }

    private PurchaseCorrectionView correctPurchaseOnce(
            UUID purchaseId,
            PurchaseCorrectionRequest request) {
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        if (request.authorizationId() != null) {
            throw new InventoryException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "AUTHORIZATION_UNAVAILABLE",
                    "Authorization tokens are not available for manual purchase corrections");
        }
        List<UUID> purchaseRows = jdbc.sql("""
                SELECT id FROM compras
                WHERE tenant_id = :tenantId AND id = :purchaseId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("purchaseId", purchaseId)
                .query(UUID.class)
                .list();
        if (purchaseRows.isEmpty()) {
            throw notFound("Purchase was not found");
        }

        Set<UUID> lineIds = new HashSet<>();
        List<CorrectionWork> work = new ArrayList<>();
        for (PurchaseCorrectionLineRequest lineRequest : request.lines()) {
            if (!lineIds.add(lineRequest.purchaseLineId())) {
                throw validation("A purchase line can appear only once in a correction");
            }
            BigDecimal enteredDelta = decimalRequired(lineRequest.quantityDelta(), "quantityDelta");
            if (enteredDelta.signum() == 0) {
                throw validation("quantityDelta cannot be zero");
            }
            CorrectionWork line = loadCorrectionWork(tenantId, purchaseId, lineRequest.purchaseLineId());
            BigDecimal baseDelta = units.convert(
                    enteredDelta, line.purchaseUnitId(), line.baseUnitId());
            if (baseDelta.signum() == 0) {
                throw validation("quantityDelta is below the supported base-unit precision");
            }
            work.add(line.withDelta(enteredDelta, baseDelta, null, null));
        }
        work.sort(Comparator.comparing((CorrectionWork line) -> line.ingredientId().toString())
                .thenComparing(line -> line.lineId().toString()));
        work.stream()
                .map(CorrectionWork::ingredientId)
                .distinct()
                .forEach(ingredientId -> support.lockIngredient(tenantId, ingredientId));
        for (int index = 0; index < work.size(); index++) {
            CorrectionWork line = work.get(index);
            lockLot(tenantId, line.ingredientId(), line.lotId());
            BigDecimal physical = support.physicalBalanceByLot(tenantId, line.lotId());
            BigDecimal reserved = support.reservedBalanceByLot(tenantId, line.lotId());
            BigDecimal available = physical.subtract(reserved);
            if (line.baseDelta().signum() < 0
                    && line.baseDelta().abs().compareTo(available) > 0) {
                throw new InventoryException(
                        HttpStatus.CONFLICT,
                        "CORRECTION_EXCEEDS_REMAINING_STOCK",
                        "Purchase correction exceeds unreserved stock remaining in the original lot");
            }
            work.set(index, line.withBalances(physical, reserved));
        }

        UUID correctionId = crypto.uuid();
        Instant now = Instant.now();
        List<PurchaseCorrectionLineView> correctedLines = work.stream()
                .map(line -> new PurchaseCorrectionLineView(
                        line.lineId(), decimal(line.enteredDelta()), decimal(line.baseDelta())))
                .toList();
        List<UUID> movementIds = new ArrayList<>();
        List<Map<String, Object>> beforeLines = new ArrayList<>();
        List<Map<String, Object>> afterLines = new ArrayList<>();
        for (CorrectionWork line : work) {
            beforeLines.add(Map.of(
                    "purchaseLineId", line.lineId(),
                    "physicalLotQuantity", decimal(line.physicalBefore()),
                    "reservedLotQuantity", decimal(line.reservedBefore())));
            afterLines.add(Map.of(
                    "purchaseLineId", line.lineId(),
                    "quantityDelta", decimal(line.enteredDelta()),
                    "baseQuantityDelta", decimal(line.baseDelta())));
        }
        CorrectionSnapshot after = new CorrectionSnapshot(correctedLines, movementIds);

        for (CorrectionWork line : work) {
            UUID movementId = crypto.uuid();
            jdbc.sql("""
                    INSERT INTO movimientos_ingredientes
                        (id, tenant_id, ingrediente_id, lote_id, tipo, cantidad_delta, unidad_id,
                         costo_unitario_snapshot, referencia_tipo, referencia_id, ocurrido_at,
                         motivo, origen, correlation_id, creado_por)
                    VALUES (:id, :tenantId, :ingredientId, :lotId, 'CORRECCION_COMPRA',
                            :delta, :baseUnitId, :unitCost, 'CORRECCION_COMPRA', :correctionId,
                            :occurredAt, :reason, 'MANUAL', :correlationId, :actorId)
                    """)
                    .param("id", movementId)
                    .param("tenantId", tenantId)
                    .param("ingredientId", line.ingredientId())
                    .param("lotId", line.lotId())
                    .param("delta", line.baseDelta())
                    .param("baseUnitId", line.baseUnitId())
                    .param("unitCost", line.baseUnitCost())
                    .param("correctionId", correctionId)
                    .param("occurredAt", Timestamp.from(now))
                    .param("reason", request.reason().trim())
                    .param("correlationId", correctionId)
                    .param("actorId", actorId)
                    .update();
            movementIds.add(movementId);
        }

        after = new CorrectionSnapshot(correctedLines, movementIds);
        jdbc.sql("""
                INSERT INTO correcciones_compras
                    (id, tenant_id, compra_id, motivo, before_json, after_json,
                     solicitada_por, correlation_id)
                VALUES (:id, :tenantId, :purchaseId, :reason, CAST(:beforeJson AS jsonb),
                        CAST(:afterJson AS jsonb), :actorId, :correlationId)
                """)
                .param("id", correctionId)
                .param("tenantId", tenantId)
                .param("purchaseId", purchaseId)
                .param("reason", request.reason().trim())
                .param("beforeJson", json(new CorrectionBeforeSnapshot(beforeLines)))
                .param("afterJson", json(after))
                .param("actorId", actorId)
                .param("correlationId", correctionId)
                .update();
        PurchaseCorrectionView result = new PurchaseCorrectionView(
                correctionId,
                purchaseId,
                request.reason().trim(),
                now,
                correctedLines,
                movementIds);
        support.audit(
                tenantId, actorId, "PURCHASE_CORRECTED", "PURCHASE",
                purchaseId, correctionId,
                new CorrectionBeforeSnapshot(beforeLines),
                after,
                request.reason().trim());
        return result;
    }

    private List<PreparedLine> prepareLines(List<PurchaseLineRequest> requests) {
        List<PreparedLine> lines = new ArrayList<>();
        for (PurchaseLineRequest request : requests) {
            BigDecimal quantity = decimalRequired(request.quantity(), "quantity");
            BigDecimal unitPrice = decimalRequired(request.unitPrice(), "unitPrice");
            BigDecimal totalPrice = decimalRequired(request.totalPrice(), "totalPrice");
            if (quantity.signum() <= 0 || unitPrice.signum() <= 0 || totalPrice.signum() <= 0) {
                throw validation("Purchase line quantity and prices must be greater than zero");
            }
            units.requireQuantity(quantity, request.purchaseUnitId());
            BigDecimal expectedTotal = quantity.multiply(unitPrice).setScale(2, RoundingMode.HALF_UP);
            if (expectedTotal.compareTo(totalPrice) != 0) {
                throw validation("totalPrice must equal quantity multiplied by unitPrice rounded to two decimals");
            }
            IngredientUnit ingredient = ingredientUnit(support.tenantId(), request.ingredientId());
            BigDecimal quantityBase = units.convert(
                    quantity, request.purchaseUnitId(), ingredient.baseUnitId());
            BigDecimal baseUnitCost = totalPrice.divide(quantityBase, 6, RoundingMode.HALF_UP);
            lines.add(new PreparedLine(
                    request.ingredientId(),
                    quantity,
                    request.purchaseUnitId(),
                    quantityBase,
                    ingredient.baseUnitId(),
                    unitPrice.setScale(6, RoundingMode.HALF_UP),
                    totalPrice.setScale(2, RoundingMode.UNNECESSARY),
                    baseUnitCost));
        }
        return lines;
    }

    private PurchaseDetailView getPurchase(UUID tenantId, UUID purchaseId) {
        PurchaseView purchase = jdbc.sql("""
                SELECT id, numero, fecha_compra, proveedor_nombre_snapshot, subtotal, total,
                       moneda, pagada_at, metodo_pago, referencia_pago, observacion
                FROM compras
                WHERE tenant_id = :tenantId AND id = :purchaseId
                """)
                .param("tenantId", tenantId)
                .param("purchaseId", purchaseId)
                .query((rs, rowNum) -> purchaseView(rs))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Purchase was not found"));
        List<PurchaseLineView> lines = jdbc.sql("""
                SELECT d.id, d.ingrediente_id, i.nombre AS ingrediente_nombre,
                       d.cantidad, d.unidad_compra_id, d.cantidad_base, d.unidad_base_id,
                       d.precio_unitario, d.precio_total, d.costo_unitario_base, d.lote_id
                FROM compras_detalle d
                JOIN ingredientes i
                  ON i.tenant_id = d.tenant_id AND i.id = d.ingrediente_id
                WHERE d.tenant_id = :tenantId AND d.compra_id = :purchaseId
                ORDER BY d.id
                """)
                .param("tenantId", tenantId)
                .param("purchaseId", purchaseId)
                .query((rs, rowNum) -> new PurchaseLineView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getString("ingrediente_nombre"),
                        decimal(rs.getBigDecimal("cantidad")),
                        units.requireUnit(rs.getObject("unidad_compra_id", UUID.class)),
                        decimal(rs.getBigDecimal("cantidad_base")),
                        units.requireUnit(rs.getObject("unidad_base_id", UUID.class)),
                        decimal(rs.getBigDecimal("precio_unitario")),
                        money(rs.getBigDecimal("precio_total")),
                        decimal(rs.getBigDecimal("costo_unitario_base")),
                        rs.getObject("lote_id", UUID.class)))
                .list();
        List<IngredientLotView> lots = lines.stream()
                .map(line -> support.lotView(tenantId, line.lotId(), units))
                .toList();
        List<PurchaseCorrectionView> corrections = listCorrections(tenantId, purchaseId);
        return new PurchaseDetailView(purchase, lines, lots, corrections);
    }

    private List<PurchaseCorrectionView> listCorrections(UUID tenantId, UUID purchaseId) {
        return jdbc.sql("""
                SELECT id, compra_id, motivo, created_at, after_json::text AS after_json
                FROM correcciones_compras
                WHERE tenant_id = :tenantId AND compra_id = :purchaseId
                ORDER BY created_at, id
                """)
                .param("tenantId", tenantId)
                .param("purchaseId", purchaseId)
                .query((rs, rowNum) -> {
                    CorrectionSnapshot snapshot = readJson(
                            rs.getString("after_json"), CorrectionSnapshot.class);
                    return new PurchaseCorrectionView(
                            rs.getObject("id", UUID.class),
                            rs.getObject("compra_id", UUID.class),
                            rs.getString("motivo"),
                            rs.getTimestamp("created_at").toInstant(),
                            snapshot.lines(),
                            snapshot.movementIds());
                })
                .list();
    }

    private PurchaseView purchaseView(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PurchaseView(
                rs.getObject("id", UUID.class),
                rs.getString("numero"),
                rs.getTimestamp("fecha_compra").toInstant(),
                rs.getString("proveedor_nombre_snapshot"),
                money(rs.getBigDecimal("subtotal")),
                money(rs.getBigDecimal("total")),
                "PEN",
                rs.getTimestamp("pagada_at").toInstant(),
                rs.getString("metodo_pago"),
                rs.getString("referencia_pago"),
                rs.getString("observacion"));
    }

    private CorrectionWork loadCorrectionWork(
            UUID tenantId,
            UUID purchaseId,
            UUID purchaseLineId) {
        return jdbc.sql("""
                SELECT d.id, d.ingrediente_id, d.unidad_compra_id, d.unidad_base_id,
                       d.lote_id, d.costo_unitario_base, l.costo_unitario, l.costo_desconocido
                FROM compras_detalle d
                JOIN lotes_ingredientes l
                  ON l.tenant_id = d.tenant_id AND l.id = d.lote_id
                WHERE d.tenant_id = :tenantId AND d.compra_id = :purchaseId AND d.id = :lineId
                """)
                .param("tenantId", tenantId)
                .param("purchaseId", purchaseId)
                .param("lineId", purchaseLineId)
                .query((rs, rowNum) -> new CorrectionWork(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getObject("unidad_compra_id", UUID.class),
                        rs.getObject("unidad_base_id", UUID.class),
                        rs.getObject("lote_id", UUID.class),
                        rs.getBigDecimal("costo_unitario_base"),
                        rs.getBigDecimal("costo_unitario"),
                        rs.getBoolean("costo_desconocido"),
                        null,
                        null,
                        null,
                        null))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Purchase line was not found"));
    }

    private IngredientUnit ingredientUnit(UUID tenantId, UUID ingredientId) {
        return jdbc.sql("""
                SELECT unidad_inventario_id, activo
                FROM ingredientes
                WHERE tenant_id = :tenantId AND id = :ingredientId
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

    private UUID ingredientBaseUnit(UUID tenantId, UUID ingredientId) {
        return ingredientUnit(tenantId, ingredientId).baseUnitId();
    }

    private void requireActiveIngredient(UUID tenantId, UUID ingredientId) {
        ingredientUnit(tenantId, ingredientId);
    }

    private void lockLot(UUID tenantId, UUID ingredientId, UUID lotId) {
        List<UUID> ids = jdbc.sql("""
                SELECT id FROM lotes_ingredientes
                WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId AND id = :lotId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .param("lotId", lotId)
                .query(UUID.class)
                .list();
        if (ids.isEmpty()) {
            throw notFound("Purchase lot was not found");
        }
    }

    private void validatePayment(PurchasePaymentRequest payment) {
        if (!List.of("EFECTIVO", "YAPE").contains(payment.method())) {
            throw validation("Purchase payment method must be EFECTIVO or YAPE");
        }
        if ("EFECTIVO".equals(payment.method()) && payment.reference() != null
                && !payment.reference().isBlank()) {
            throw validation("Cash payments cannot include an external reference");
        }
    }

    private Page page(int page, int size, String sort, Map<String, String> allowedSorts) {
        if (page < 0 || !List.of(10, 25, 50, 100).contains(size)) {
            throw validation("Invalid page or size");
        }
        String requestedSort = sort == null || sort.isBlank() ? "purchasedAt" : sort;
        String[] parts = requestedSort.split(",", -1);
        String field = parts[0].trim();
        String direction = parts.length > 1 ? parts[1].trim().toLowerCase(Locale.ROOT) : "desc";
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

    private String nullableTrim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not serialize purchase correction", exception);
        }
    }

    private <T> T readJson(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not read purchase correction history", exception);
        }
    }

    private static InventoryException validation(String message) {
        return new InventoryException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    private record PreparedLine(
            UUID ingredientId,
            BigDecimal quantity,
            UUID purchaseUnitId,
            BigDecimal quantityBase,
            UUID baseUnitId,
            BigDecimal unitPrice,
            BigDecimal totalPrice,
            BigDecimal baseUnitCost) {
    }

    private record IngredientUnit(UUID baseUnitId, boolean active) {
    }

    private record CorrectionWork(
            UUID lineId,
            UUID ingredientId,
            UUID purchaseUnitId,
            UUID baseUnitId,
            UUID lotId,
            BigDecimal baseUnitCost,
            BigDecimal lotUnitCost,
            boolean costUnknown,
            BigDecimal enteredDelta,
            BigDecimal baseDelta,
            BigDecimal physicalBefore,
            BigDecimal reservedBefore) {

        private CorrectionWork withDelta(
                BigDecimal enteredDelta,
                BigDecimal baseDelta,
                BigDecimal physicalBefore,
                BigDecimal reservedBefore) {
            return new CorrectionWork(
                    lineId,
                    ingredientId,
                    purchaseUnitId,
                    baseUnitId,
                    lotId,
                    baseUnitCost,
                    lotUnitCost,
                    costUnknown,
                    enteredDelta,
                    baseDelta,
                    physicalBefore,
                    reservedBefore);
        }

        private CorrectionWork withBalances(
                BigDecimal physicalBefore,
                BigDecimal reservedBefore) {
            return new CorrectionWork(
                    lineId,
                    ingredientId,
                    purchaseUnitId,
                    baseUnitId,
                    lotId,
                    baseUnitCost,
                    lotUnitCost,
                    costUnknown,
                    enteredDelta,
                    baseDelta,
                    physicalBefore,
                    reservedBefore);
        }
    }

    private record CorrectionSnapshot(
            List<PurchaseCorrectionLineView> lines,
            List<UUID> movementIds) {
    }

    private record CorrectionBeforeSnapshot(List<Map<String, Object>> lines) {
    }

    private record Page(
            int number,
            int size,
            long offset,
            String sortField,
            String sortColumn,
            String direction) {
    }
}
