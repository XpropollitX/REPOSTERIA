package com.reposteria.backend.inventory;

import com.reposteria.backend.identity.IdentityCrypto;
import com.reposteria.backend.inventory.InventoryDtos.UnitView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.reposteria.backend.inventory.InventorySupport.decimal;
import static com.reposteria.backend.inventory.InventorySupport.notFound;

@Service
public class InventoryReservationService {

    private static final int QUANTITY_SCALE = 3;

    private final JdbcClient jdbc;
    private final InventorySupport support;
    private final UnitConversionService units;
    private final IdentityCrypto crypto;

    public InventoryReservationService(
            JdbcClient jdbc,
            InventorySupport support,
            UnitConversionService units,
            IdentityCrypto crypto) {
        this.jdbc = jdbc;
        this.support = support;
        this.units = units;
        this.crypto = crypto;
    }

    @Transactional
    public ReservationView reserve(UUID operationId, Map<UUID, BigDecimal> requirements) {
        support.requireOwner(true);
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        if (operationId == null || requirements == null || requirements.isEmpty()) {
            throw validation("Reservation operation and ingredient requirements are required");
        }
        List<Map.Entry<UUID, BigDecimal>> normalized = normalizeRequirements(requirements);
        normalized.stream()
                .map(Map.Entry::getKey)
                .sorted(Comparator.comparing(UUID::toString))
                .forEach(ingredientId -> support.lockIngredient(tenantId, ingredientId));

        ExistingReservation existing = findReservation(tenantId, operationId, true);
        if (existing != null) {
            if (!"ACTIVA".equals(existing.state())) {
                throw stateConflict("Reservation is already finished");
            }
            if (!requirementsMatch(tenantId, existing.id(), normalized)) {
                throw stateConflict("Reservation already exists with a different plan");
            }
            return reservationView(tenantId, existing.id());
        }

        List<PlannedReservationLine> plan = new ArrayList<>();
        for (Map.Entry<UUID, BigDecimal> requirement : normalized) {
            UUID ingredientId = requirement.getKey();
            UnitView baseUnit = ingredientBaseUnit(tenantId, ingredientId);
            units.requireQuantity(requirement.getValue(), baseUnit.id());
            List<UUID> lotIds = jdbc.sql("""
                    SELECT id
                    FROM lotes_ingredientes
                    WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId
                    ORDER BY fecha_ingreso, id
                    FOR UPDATE
                    """)
                    .param("tenantId", tenantId)
                    .param("ingredientId", ingredientId)
                    .query(UUID.class)
                    .list();
            BigDecimal remaining = requirement.getValue();
            for (UUID lotId : lotIds) {
                BigDecimal available = support.availableBalanceByLot(tenantId, lotId);
                if (available.signum() <= 0) {
                    continue;
                }
                BigDecimal allocated = available.min(remaining);
                plan.add(new PlannedReservationLine(
                        ingredientId, lotId, allocated, baseUnit.id()));
                remaining = remaining.subtract(allocated);
                if (remaining.signum() == 0) {
                    break;
                }
            }
            if (remaining.signum() > 0) {
                throw new InventoryException(
                        HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Available ingredient stock is insufficient");
            }
        }

        UUID reservationId = crypto.uuid();
        Instant now = Instant.now();
        jdbc.sql("""
                INSERT INTO reservas_insumos
                    (id, tenant_id, operacion_tipo, operacion_id, estado)
                VALUES (:id, :tenantId, 'PRODUCCION', :operationId, 'ACTIVA')
                """)
                .param("id", reservationId)
                .param("tenantId", tenantId)
                .param("operationId", operationId)
                .update();
        for (PlannedReservationLine line : plan) {
            UUID detailId = crypto.uuid();
            jdbc.sql("""
                    INSERT INTO reservas_insumos_detalle
                        (id, tenant_id, reserva_id, ingrediente_id, lote_id,
                         cantidad_reservada, unidad_id)
                    VALUES (:id, :tenantId, :reservationId, :ingredientId, :lotId,
                            :quantity, :unitId)
                    """)
                    .param("id", detailId)
                    .param("tenantId", tenantId)
                    .param("reservationId", reservationId)
                    .param("ingredientId", line.ingredientId())
                    .param("lotId", line.lotId())
                    .param("quantity", line.quantity())
                    .param("unitId", line.unitId())
                    .update();
            insertReservationEvent(
                    tenantId, actorId, reservationId, detailId, "RESERVAR",
                    line.quantity(), line.unitId(), "Reservation created", now);
        }
        support.audit(
                tenantId, actorId, "INGREDIENTS_RESERVED", "INVENTORY_RESERVATION",
                reservationId, operationId, null, plan, null);
        return reservationView(tenantId, reservationId);
    }

    @Transactional
    public ReservationView consume(UUID operationId, Map<UUID, BigDecimal> actualUsage) {
        support.requireOwner(true);
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        ExistingReservation reservationHint = findReservation(tenantId, operationId, false);
        if (reservationHint == null) {
            throw notFound("Inventory reservation was not found");
        }
        List<UUID> ingredientIds = jdbc.sql("""
                SELECT DISTINCT ingrediente_id
                FROM reservas_insumos_detalle
                WHERE tenant_id = :tenantId AND reserva_id = :reservationId
                ORDER BY ingrediente_id
                """)
                .param("tenantId", tenantId)
                .param("reservationId", reservationHint.id())
                .query(UUID.class)
                .list();
        ingredientIds.forEach(ingredientId -> support.lockIngredient(tenantId, ingredientId));
        ExistingReservation reservation = requireActiveReservation(tenantId, operationId);
        List<ReservationDetail> details = lockReservationDetails(tenantId, reservation.id());
        details.stream()
                .map(ReservationDetail::lotId)
                .distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .forEach(lotId -> lockLot(tenantId, lotId));
        Map<UUID, BigDecimal> usage = normalizeUsage(actualUsage);
        Map<UUID, BigDecimal> reservedByIngredient = new HashMap<>();
        for (ReservationDetail detail : details) {
            reservedByIngredient.merge(detail.ingredientId(), detail.remainingQuantity(), BigDecimal::add);
        }
        for (Map.Entry<UUID, BigDecimal> entry : usage.entrySet()) {
            BigDecimal reserved = reservedByIngredient.getOrDefault(entry.getKey(), BigDecimal.ZERO);
            if (entry.getValue().compareTo(reserved) > 0) {
                throw new InventoryException(
                        HttpStatus.CONFLICT,
                        "CONSUMPTION_EXCEEDS_RESERVATION",
                        "Actual usage exceeds the active reservation");
            }
            UnitView unit = ingredientBaseUnit(tenantId, entry.getKey());
            units.requireQuantity(entry.getValue(), unit.id());
        }

        Instant now = Instant.now();
        List<UUID> movementIds = new ArrayList<>();
        Map<UUID, BigDecimal> usageRemaining = new HashMap<>(usage);
        for (ReservationDetail detail : details) {
            BigDecimal remainingUse = usageRemaining.getOrDefault(detail.ingredientId(), BigDecimal.ZERO);
            BigDecimal consumed = detail.remainingQuantity().min(remainingUse);
            if (consumed.signum() > 0) {
                UUID movementId = crypto.uuid();
                UUID actor = actorId;
                jdbc.sql("""
                        INSERT INTO movimientos_ingredientes
                            (id, tenant_id, ingrediente_id, lote_id, tipo, cantidad_delta, unidad_id,
                             costo_unitario_snapshot, referencia_tipo, referencia_id, ocurrido_at,
                             motivo, origen, correlation_id, creado_por)
                        SELECT :id, d.tenant_id, d.ingrediente_id, d.lote_id, 'CONSUMO', :delta,
                               d.unidad_id, l.costo_unitario, 'PRODUCCION', :operationId, :occurredAt,
                               'Consumo de reserva', 'SISTEMA', :operationId, :actorId
                        FROM reservas_insumos_detalle d
                        JOIN lotes_ingredientes l
                          ON l.tenant_id = d.tenant_id AND l.id = d.lote_id
                        WHERE d.tenant_id = :tenantId AND d.id = :detailId
                        """)
                        .param("id", movementId)
                        .param("delta", consumed.negate())
                        .param("operationId", operationId)
                        .param("occurredAt", Timestamp.from(now))
                        .param("actorId", actor)
                        .param("tenantId", tenantId)
                        .param("detailId", detail.id())
                        .update();
                insertReservationEvent(
                        tenantId, actorId, reservation.id(), detail.id(), "CONSUMIR",
                        consumed, detail.unitId(), null, now);
                movementIds.add(movementId);
                usageRemaining.put(detail.ingredientId(), remainingUse.subtract(consumed));
            }
            BigDecimal released = detail.remainingQuantity().subtract(consumed);
            if (released.signum() > 0) {
                insertReservationEvent(
                        tenantId, actorId, reservation.id(), detail.id(), "LIBERAR",
                        released, detail.unitId(), "Unused reservation released after completion", now);
            }
        }
        jdbc.sql("""
                UPDATE reservas_insumos
                SET estado = 'CONSUMIDA', consumida_at = :now, version = version + 1
                WHERE tenant_id = :tenantId AND id = :reservationId AND estado = 'ACTIVA'
                """)
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("reservationId", reservation.id())
                .update();
        support.audit(
                tenantId, actorId, "INGREDIENTS_CONSUMED", "INVENTORY_RESERVATION",
                reservation.id(), operationId, null, movementIds, null);
        return reservationView(tenantId, reservation.id());
    }

    @Transactional
    public ReservationView release(UUID operationId, String reason) {
        support.requireOwner(true);
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        ExistingReservation reservation = requireActiveReservation(tenantId, operationId);
        List<ReservationDetail> details = lockReservationDetails(tenantId, reservation.id());
        Instant now = Instant.now();
        for (ReservationDetail detail : details) {
            if (detail.remainingQuantity().signum() > 0) {
                insertReservationEvent(
                        tenantId, actorId, reservation.id(), detail.id(), "LIBERAR",
                        detail.remainingQuantity(), detail.unitId(), reason, now);
            }
        }
        jdbc.sql("""
                UPDATE reservas_insumos
                SET estado = 'LIBERADA', liberada_at = :now, version = version + 1
                WHERE tenant_id = :tenantId AND id = :reservationId AND estado = 'ACTIVA'
                """)
                .param("now", Timestamp.from(now))
                .param("tenantId", tenantId)
                .param("reservationId", reservation.id())
                .update();
        support.audit(
                tenantId, actorId, "INGREDIENT_RESERVATION_RELEASED", "INVENTORY_RESERVATION",
                reservation.id(), operationId, null, Map.of("state", "LIBERADA"), reason);
        return reservationView(tenantId, reservation.id());
    }

    @Transactional
    public List<UUID> reverseConsumption(
            UUID operationId,
            UUID lotId,
            BigDecimal quantity,
            String reason) {
        support.requireOwner(true);
        UUID tenantId = support.tenantId();
        UUID actorId = support.actorId();
        if (quantity == null || quantity.signum() <= 0 || reason == null || reason.isBlank()) {
            throw validation("A positive quantity and reason are required");
        }
        ConsumptionLot lot = jdbc.sql("""
                SELECT m.ingrediente_id, m.unidad_id
                FROM movimientos_ingredientes m
                WHERE m.tenant_id = :tenantId
                  AND m.lote_id = :lotId
                  AND m.referencia_tipo = 'PRODUCCION'
                  AND m.referencia_id = :operationId
                  AND m.tipo = 'CONSUMO'
                ORDER BY m.ocurrido_at, m.id
                LIMIT 1
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .param("operationId", operationId)
                .query((rs, rowNum) -> new ConsumptionLot(
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getObject("unidad_id", UUID.class)))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Consumed lot was not found for this operation"));
        support.lockIngredient(tenantId, lot.ingredientId());
        List<ConsumptionMovement> consumptions = jdbc.sql("""
                SELECT id, cantidad_delta, costo_unitario_snapshot
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId
                  AND lote_id = :lotId
                  AND referencia_tipo = 'PRODUCCION'
                  AND referencia_id = :operationId
                  AND tipo = 'CONSUMO'
                ORDER BY ocurrido_at, id
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .param("operationId", operationId)
                .query((rs, rowNum) -> new ConsumptionMovement(
                        rs.getObject("id", UUID.class),
                        rs.getBigDecimal("cantidad_delta").abs(),
                        rs.getBigDecimal("costo_unitario_snapshot")))
                .list();
        BigDecimal remaining = quantityScale(quantity);
        units.requireQuantity(remaining, lot.unitId());
        List<UUID> reversals = new ArrayList<>();
        Instant now = Instant.now();
        for (ConsumptionMovement consumption : consumptions) {
            BigDecimal alreadyReversed = jdbc.sql("""
                    SELECT COALESCE(SUM(cantidad_delta), 0)
                    FROM movimientos_ingredientes
                    WHERE tenant_id = :tenantId AND tipo = 'REVERSA_CONSUMO'
                      AND referencia_tipo = 'CONSUMO' AND referencia_id = :movementId
                    """)
                    .param("tenantId", tenantId)
                    .param("movementId", consumption.id())
                    .query(BigDecimal.class)
                    .single();
            BigDecimal reversible = consumption.quantity().subtract(alreadyReversed);
            if (reversible.signum() <= 0) {
                continue;
            }
            BigDecimal amount = reversible.min(remaining);
            UUID reversalId = crypto.uuid();
            jdbc.sql("""
                    INSERT INTO movimientos_ingredientes
                        (id, tenant_id, ingrediente_id, lote_id, tipo, cantidad_delta, unidad_id,
                         costo_unitario_snapshot, referencia_tipo, referencia_id, ocurrido_at,
                         motivo, origen, correlation_id, creado_por)
                    VALUES (:id, :tenantId, :ingredientId, :lotId, 'REVERSA_CONSUMO',
                            :quantity, :unitId, :unitCost, 'CONSUMO', :originalMovementId,
                            :occurredAt, :reason, 'MANUAL', :operationId, :actorId)
                    """)
                    .param("id", reversalId)
                    .param("tenantId", tenantId)
                    .param("ingredientId", lot.ingredientId())
                    .param("lotId", lotId)
                    .param("quantity", amount)
                    .param("unitId", lot.unitId())
                    .param("unitCost", consumption.unitCost())
                    .param("originalMovementId", consumption.id())
                    .param("occurredAt", Timestamp.from(now))
                    .param("reason", reason.trim())
                    .param("operationId", operationId)
                    .param("actorId", actorId)
                    .update();
            reversals.add(reversalId);
            remaining = remaining.subtract(amount);
            if (remaining.signum() == 0) {
                break;
            }
        }
        if (remaining.signum() > 0) {
            throw new InventoryException(
                    HttpStatus.CONFLICT,
                    "REVERSAL_EXCEEDS_CONSUMPTION",
                    "Reversal exceeds the quantity consumed from the original lot");
        }
        support.audit(
                tenantId, actorId, "CONSUMPTION_REVERSED", "INVENTORY_LOT",
                lotId, operationId, null, Map.of("movementIds", reversals), reason.trim());
        return reversals;
    }

    private ExistingReservation requireActiveReservation(UUID tenantId, UUID operationId) {
        ExistingReservation reservation = findReservation(tenantId, operationId, true);
        if (reservation == null) {
            throw notFound("Inventory reservation was not found");
        }
        if (!"ACTIVA".equals(reservation.state())) {
            throw stateConflict("Reservation is already finished");
        }
        return reservation;
    }

    private ExistingReservation findReservation(UUID tenantId, UUID operationId, boolean lock) {
        String sql = """
                SELECT id, estado FROM reservas_insumos
                WHERE tenant_id = :tenantId AND operacion_tipo = 'PRODUCCION' AND operacion_id = :operationId
                """ + (lock ? " FOR UPDATE" : "");
        return jdbc.sql(sql)
                .param("tenantId", tenantId)
                .param("operationId", operationId)
                .query((rs, rowNum) -> new ExistingReservation(
                        rs.getObject("id", UUID.class),
                        rs.getString("estado")))
                .list()
                .stream()
                .findFirst()
                .orElse(null);
    }

    private List<ReservationDetail> lockReservationDetails(UUID tenantId, UUID reservationId) {
        List<ReservationDetail> details = jdbc.sql("""
                SELECT d.id, d.ingrediente_id, d.lote_id, d.cantidad_reservada, d.unidad_id,
                       COALESCE((SELECT SUM(CASE WHEN e.tipo = 'RESERVAR' THEN e.cantidad
                                                 ELSE -e.cantidad END)
                                 FROM eventos_reserva_insumos e
                                 WHERE e.tenant_id = d.tenant_id AND e.reserva_detalle_id = d.id), 0)
                           AS remaining_quantity
                FROM reservas_insumos_detalle d
                JOIN lotes_ingredientes l
                  ON l.tenant_id = d.tenant_id AND l.id = d.lote_id
                WHERE d.tenant_id = :tenantId AND d.reserva_id = :reservationId
                ORDER BY d.ingrediente_id, l.fecha_ingreso, l.id
                FOR UPDATE OF d
                """)
                .param("tenantId", tenantId)
                .param("reservationId", reservationId)
                .query((rs, rowNum) -> new ReservationDetail(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getObject("lote_id", UUID.class),
                        rs.getBigDecimal("cantidad_reservada"),
                        rs.getObject("unidad_id", UUID.class),
                        rs.getBigDecimal("remaining_quantity")))
                .list();
        return details;
    }

    private void lockLot(UUID tenantId, UUID lotId) {
        List<UUID> found = jdbc.sql("""
                SELECT id FROM lotes_ingredientes
                WHERE tenant_id = :tenantId AND id = :lotId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query(UUID.class)
                .list();
        if (found.isEmpty()) {
            throw notFound("Ingredient lot was not found");
        }
    }

    private BigDecimal remainingForDetail(UUID tenantId, UUID detailId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(CASE WHEN tipo = 'RESERVAR' THEN cantidad ELSE -cantidad END), 0)
                FROM eventos_reserva_insumos
                WHERE tenant_id = :tenantId AND reserva_detalle_id = :detailId
                """)
                .param("tenantId", tenantId)
                .param("detailId", detailId)
                .query(BigDecimal.class)
                .single();
    }

    private ReservationView reservationView(UUID tenantId, UUID reservationId) {
        ExistingReservation reservation = jdbc.sql("""
                SELECT operacion_id, estado, liberada_at, consumida_at, version
                FROM reservas_insumos
                WHERE tenant_id = :tenantId AND id = :reservationId
                """)
                .param("tenantId", tenantId)
                .param("reservationId", reservationId)
                .query((rs, rowNum) -> new ExistingReservation(
                        rs.getObject("operacion_id", UUID.class),
                        rs.getString("estado"),
                        rs.getTimestamp("liberada_at") == null ? null : rs.getTimestamp("liberada_at").toInstant(),
                        rs.getTimestamp("consumida_at") == null ? null : rs.getTimestamp("consumida_at").toInstant(),
                        rs.getLong("version")))
                .single();
        List<ReservationLineView> lines = jdbc.sql("""
                SELECT d.id, d.ingrediente_id, d.lote_id, d.cantidad_reservada, d.unidad_id,
                       COALESCE((SELECT SUM(CASE WHEN e.tipo = 'RESERVAR' THEN e.cantidad
                                                 ELSE -e.cantidad END)
                                 FROM eventos_reserva_insumos e
                                 WHERE e.tenant_id = d.tenant_id AND e.reserva_detalle_id = d.id), 0)
                           AS remaining_quantity
                FROM reservas_insumos_detalle d
                JOIN lotes_ingredientes l
                  ON l.tenant_id = d.tenant_id AND l.id = d.lote_id
                WHERE d.tenant_id = :tenantId AND d.reserva_id = :reservationId
                ORDER BY d.ingrediente_id, l.fecha_ingreso, l.id
                """)
                .param("tenantId", tenantId)
                .param("reservationId", reservationId)
                .query((rs, rowNum) -> new ReservationLineView(
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getObject("lote_id", UUID.class),
                        decimal(rs.getBigDecimal("cantidad_reservada")),
                        decimal(rs.getBigDecimal("remaining_quantity")),
                        units.requireUnit(rs.getObject("unidad_id", UUID.class))))
                .list();
        return new ReservationView(
                reservationId,
                reservation.operationId(),
                reservation.state(),
                reservation.releasedAt(),
                reservation.consumedAt(),
                reservation.version(),
                lines);
    }

    private boolean requirementsMatch(
            UUID tenantId,
            UUID reservationId,
            List<Map.Entry<UUID, BigDecimal>> requirements) {
        Map<UUID, BigDecimal> expected = new HashMap<>();
        requirements.forEach(entry -> expected.put(entry.getKey(), entry.getValue()));
        Map<UUID, BigDecimal> actual = new HashMap<>();
        jdbc.sql("""
                SELECT d.ingrediente_id,
                       SUM(CASE WHEN e.tipo = 'RESERVAR' THEN e.cantidad ELSE -e.cantidad END) AS remaining
                FROM reservas_insumos_detalle d
                JOIN eventos_reserva_insumos e
                  ON e.tenant_id = d.tenant_id AND e.reserva_detalle_id = d.id
                WHERE d.tenant_id = :tenantId AND d.reserva_id = :reservationId
                GROUP BY d.ingrediente_id
                """)
                .param("tenantId", tenantId)
                .param("reservationId", reservationId)
                .query((rs, rowNum) -> Map.entry(
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getBigDecimal("remaining")))
                .list()
                .forEach(entry -> actual.put(entry.getKey(), entry.getValue()));
        return expected.equals(actual);
    }

    private List<Map.Entry<UUID, BigDecimal>> normalizeRequirements(
            Map<UUID, BigDecimal> requirements) {
        List<Map.Entry<UUID, BigDecimal>> normalized = new ArrayList<>();
        requirements.forEach((ingredientId, quantity) -> {
            if (ingredientId == null || quantity == null || quantity.signum() <= 0) {
                throw validation("Reservation quantities must be positive");
            }
            BigDecimal amount = quantityScale(quantity);
            normalized.add(Map.entry(ingredientId, amount));
        });
        normalized.sort(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)));
        return normalized;
    }

    private Map<UUID, BigDecimal> normalizeUsage(Map<UUID, BigDecimal> usage) {
        Map<UUID, BigDecimal> normalized = new HashMap<>();
        if (usage == null) {
            return normalized;
        }
        usage.forEach((ingredientId, quantity) -> {
            if (ingredientId == null || quantity == null || quantity.signum() < 0) {
                throw validation("Actual usage cannot be negative");
            }
            BigDecimal amount = quantityScale(quantity);
            if (amount.signum() > 0) {
                normalized.put(ingredientId, amount);
            }
        });
        return normalized;
    }

    private UnitView ingredientBaseUnit(UUID tenantId, UUID ingredientId) {
        return jdbc.sql("""
                SELECT unidad_inventario_id, activo
                FROM ingredientes
                WHERE tenant_id = :tenantId AND id = :ingredientId
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query((rs, rowNum) -> {
                    if (!rs.getBoolean("activo")) {
                        throw notFound("Ingredient was not found or is inactive");
                    }
                    return units.requireUnit(rs.getObject("unidad_inventario_id", UUID.class));
                })
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Ingredient was not found"));
    }

    private void insertReservationEvent(
            UUID tenantId,
            UUID actorId,
            UUID reservationId,
            UUID detailId,
            String type,
            BigDecimal quantity,
            UUID unitId,
            String reason,
            Instant now) {
        jdbc.sql("""
                INSERT INTO eventos_reserva_insumos
                    (id, tenant_id, reserva_id, reserva_detalle_id, tipo,
                     cantidad, unidad_id, motivo, ocurrido_at, creado_por)
                VALUES (:id, :tenantId, :reservationId, :detailId, :type,
                        :quantity, :unitId, :reason, :occurredAt, :actorId)
                """)
                .param("id", crypto.uuid())
                .param("tenantId", tenantId)
                .param("reservationId", reservationId)
                .param("detailId", detailId)
                .param("type", type)
                .param("quantity", quantity)
                .param("unitId", unitId)
                .param("reason", reason)
                .param("occurredAt", Timestamp.from(now))
                .param("actorId", actorId)
                .update();
    }

    private static InventoryException validation(String message) {
        return new InventoryException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    private static InventoryException stateConflict(String message) {
        return new InventoryException(HttpStatus.CONFLICT, "INVALID_STATE_TRANSITION", message);
    }

    private static BigDecimal quantityScale(BigDecimal quantity) {
        try {
            return quantity.setScale(QUANTITY_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw validation("Quantity supports at most three decimal places");
        }
    }

    public record ReservationView(
            UUID id,
            UUID operationId,
            String state,
            Instant releasedAt,
            Instant consumedAt,
            long version,
            List<ReservationLineView> lines) {
    }

    public record ReservationLineView(
            UUID ingredientId,
            UUID lotId,
            String originallyReserved,
            String remaining,
            UnitView unit) {
    }

    private record ExistingReservation(
            UUID id,
            String state,
            Instant releasedAt,
            Instant consumedAt,
            long version) {

        private ExistingReservation(UUID id, String state) {
            this(id, state, null, null, 0);
        }

        private UUID operationId() {
            return id;
        }
    }

    private record ReservationDetail(
            UUID id,
            UUID ingredientId,
            UUID lotId,
            BigDecimal reservedQuantity,
            UUID unitId,
            BigDecimal remainingQuantity) {
    }

    private record PlannedReservationLine(
            UUID ingredientId,
            UUID lotId,
            BigDecimal quantity,
            UUID unitId) {
    }

    private record ConsumptionLot(UUID ingredientId, UUID unitId) {
    }

    private record ConsumptionMovement(UUID id, BigDecimal quantity, BigDecimal unitCost) {
    }
}
