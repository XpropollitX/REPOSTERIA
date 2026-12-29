package com.reposteria.backend.inventory;

import com.reposteria.backend.identity.IdentityCrypto;
import com.reposteria.backend.inventory.InventoryDtos.IngredientLotView;
import com.reposteria.backend.inventory.InventoryDtos.MovementView;
import com.reposteria.backend.inventory.InventoryDtos.UnitAmountView;
import com.reposteria.backend.inventory.InventoryDtos.UnitView;
import com.reposteria.backend.security.TenantContext;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class InventorySupport {

    private final JdbcClient jdbc;
    private final TenantContext tenantContext;
    private final IdentityCrypto crypto;
    private final ObjectMapper objectMapper;

    public InventorySupport(
            JdbcClient jdbc,
            TenantContext tenantContext,
            IdentityCrypto crypto,
            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.tenantContext = tenantContext;
        this.crypto = crypto;
        this.objectMapper = objectMapper;
    }

    public UUID tenantId() {
        return tenantContext.tenantId();
    }

    public UUID actorId() {
        return tenantContext.userId();
    }

    public void requireOwner(boolean mutation) {
        UUID tenantId = tenantId();
        UUID actorId = actorId();
        String status = jdbc.sql("""
                SELECT n.estado
                FROM negocios n
                JOIN miembros_negocio m
                  ON m.tenant_id = n.id
                 AND m.usuario_id = :actorId
                WHERE n.id = :tenantId
                  AND m.estado = 'ACTIVO'
                  AND m.rol = 'PROPIETARIO'
                """)
                .param("tenantId", tenantId)
                .param("actorId", actorId)
                .query(String.class)
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> new InventoryException(
                        HttpStatus.NOT_FOUND,
                        "TENANT_RESOURCE_NOT_FOUND",
                        "Business resource was not found"));
        if (mutation && !"ACTIVO".equals(status)) {
            String code = "PAUSADO".equals(status) ? "BUSINESS_PAUSED" : "BUSINESS_NOT_ACTIVE";
            throw new InventoryException(
                    HttpStatus.FORBIDDEN,
                    code,
                    "New inventory operations are not available for this business");
        }
    }

    public void lockIngredient(UUID tenantId, UUID ingredientId) {
        int found = jdbc.sql("""
                SELECT id
                FROM ingredientes
                WHERE tenant_id = :tenantId AND id = :ingredientId
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query(UUID.class)
                .list()
                .size();
        if (found == 0) {
            throw notFound("Ingredient was not found");
        }
    }

    public BigDecimal physicalBalance(UUID tenantId, UUID ingredientId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(cantidad_delta), 0)
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId AND ingrediente_id = :ingredientId
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query(BigDecimal.class)
                .single();
    }

    public BigDecimal physicalBalanceByLot(UUID tenantId, UUID lotId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(cantidad_delta), 0)
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId AND lote_id = :lotId
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query(BigDecimal.class)
                .single();
    }

    public BigDecimal reservedBalance(UUID tenantId, UUID ingredientId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(
                    CASE
                        WHEN e.tipo = 'RESERVAR' THEN e.cantidad
                        ELSE -e.cantidad
                    END), 0)
                FROM eventos_reserva_insumos e
                JOIN reservas_insumos r
                  ON r.tenant_id = e.tenant_id AND r.id = e.reserva_id
                JOIN reservas_insumos_detalle d
                  ON d.tenant_id = e.tenant_id AND d.id = e.reserva_detalle_id
                WHERE e.tenant_id = :tenantId
                  AND d.ingrediente_id = :ingredientId
                  AND r.estado = 'ACTIVA'
                """)
                .param("tenantId", tenantId)
                .param("ingredientId", ingredientId)
                .query(BigDecimal.class)
                .single();
    }

    public BigDecimal reservedBalanceByLot(UUID tenantId, UUID lotId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(
                    CASE
                        WHEN e.tipo = 'RESERVAR' THEN e.cantidad
                        ELSE -e.cantidad
                    END), 0)
                FROM eventos_reserva_insumos e
                JOIN reservas_insumos r
                  ON r.tenant_id = e.tenant_id AND r.id = e.reserva_id
                JOIN reservas_insumos_detalle d
                  ON d.tenant_id = e.tenant_id AND d.id = e.reserva_detalle_id
                WHERE e.tenant_id = :tenantId
                  AND d.lote_id = :lotId
                  AND r.estado = 'ACTIVA'
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query(BigDecimal.class)
                .single();
    }

    public BigDecimal availableBalance(UUID tenantId, UUID ingredientId) {
        return physicalBalance(tenantId, ingredientId).subtract(reservedBalance(tenantId, ingredientId));
    }

    public BigDecimal availableBalanceByLot(UUID tenantId, UUID lotId) {
        return physicalBalanceByLot(tenantId, lotId).subtract(reservedBalanceByLot(tenantId, lotId));
    }

    public IngredientLotView lotView(UUID tenantId, UUID lotId, UnitConversionService units) {
        return jdbc.sql("""
                SELECT l.id, l.tipo_origen, l.fecha_ingreso, l.cantidad_inicial,
                       l.costo_unitario, l.costo_desconocido, l.referencia,
                       l.unidad_compra_id, l.cantidad_compra,
                       i.unidad_inventario_id
                FROM lotes_ingredientes l
                JOIN ingredientes i
                  ON i.tenant_id = l.tenant_id AND i.id = l.ingrediente_id
                WHERE l.tenant_id = :tenantId AND l.id = :lotId
                """)
                .param("tenantId", tenantId)
                .param("lotId", lotId)
                .query((rs, rowNum) -> {
                    UUID inventoryUnitId = rs.getObject("unidad_inventario_id", UUID.class);
                    UUID purchaseUnitId = rs.getObject("unidad_compra_id", UUID.class);
                    BigDecimal purchaseQuantity = rs.getBigDecimal("cantidad_compra");
                    return new IngredientLotView(
                            rs.getObject("id", UUID.class),
                            rs.getString("tipo_origen"),
                            rs.getTimestamp("fecha_ingreso").toInstant(),
                            purchaseUnitId == null ? null : new UnitAmountView(
                                    decimal(purchaseQuantity), units.requireUnit(purchaseUnitId)),
                            decimal(rs.getBigDecimal("cantidad_inicial")),
                            decimal(physicalBalanceByLot(tenantId, lotId)),
                            decimal(reservedBalanceByLot(tenantId, lotId)),
                            decimal(availableBalanceByLot(tenantId, lotId)),
                            units.requireUnit(inventoryUnitId),
                            decimalOrNull(rs.getBigDecimal("costo_unitario")),
                            rs.getBoolean("costo_desconocido"),
                            rs.getString("referencia"));
                })
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Ingredient lot was not found"));
    }

    public MovementView movementView(UUID tenantId, UUID movementId, UnitConversionService units) {
        return jdbc.sql("""
                SELECT id, ingrediente_id, lote_id, tipo, cantidad_delta, unidad_id,
                       costo_unitario_snapshot, referencia_tipo, referencia_id,
                       ocurrido_at, motivo
                FROM movimientos_ingredientes
                WHERE tenant_id = :tenantId AND id = :movementId
                """)
                .param("tenantId", tenantId)
                .param("movementId", movementId)
                .query((rs, rowNum) -> new MovementView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ingrediente_id", UUID.class),
                        rs.getObject("lote_id", UUID.class),
                        rs.getString("tipo"),
                        decimal(rs.getBigDecimal("cantidad_delta")),
                        units.requireUnit(rs.getObject("unidad_id", UUID.class)),
                        decimalOrNull(rs.getBigDecimal("costo_unitario_snapshot")),
                        rs.getString("referencia_tipo"),
                        rs.getObject("referencia_id", UUID.class),
                        rs.getTimestamp("ocurrido_at").toInstant(),
                        rs.getString("motivo")))
                .list()
                .stream()
                .findFirst()
                .orElseThrow(() -> notFound("Inventory movement was not found"));
    }

    public void audit(
            UUID tenantId,
            UUID actorId,
            String action,
            String resourceType,
            UUID resourceId,
            UUID correlationId,
            Object before,
            Object after,
            String reason) {
        jdbc.sql("""
                INSERT INTO registros_auditoria_negocio
                    (id, tenant_id, actor_id, accion, recurso_tipo, recurso_id,
                     correlation_id, datos_antes, datos_despues, motivo)
                VALUES (:id, :tenantId, :actorId, :action, :resourceType, :resourceId,
                        :correlationId, CAST(:beforeJson AS jsonb), CAST(:afterJson AS jsonb), :reason)
                """)
                .param("id", crypto.uuid())
                .param("tenantId", tenantId)
                .param("actorId", actorId)
                .param("action", action)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .param("correlationId", correlationId)
                .param("beforeJson", json(before))
                .param("afterJson", json(after))
                .param("reason", reason)
                .update();
    }

    public <T> T idempotent(
            String path,
            String key,
            Object request,
            Class<T> responseType,
            Supplier<T> operation) {
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new InventoryException(
                    HttpStatus.BAD_REQUEST,
                    "IDEMPOTENCY_KEY_REQUIRED",
                    "Idempotency-Key is required");
        }
        UUID tenantId = tenantId();
        UUID actorId = actorId();
        byte[] keyHash = crypto.sha256(key);
        byte[] payloadHash = crypto.sha256(json(request));
        int inserted = jdbc.sql("""
                INSERT INTO claves_idempotencia_negocio
                    (id, tenant_id, usuario_id, metodo, ruta, key_hash, payload_hash, expires_at)
                VALUES (:id, :tenantId, :actorId, 'POST', :path, :keyHash, :payloadHash, :expiresAt)
                ON CONFLICT (tenant_id, usuario_id, metodo, ruta, key_hash) DO NOTHING
                """)
                .param("id", crypto.uuid())
                .param("tenantId", tenantId)
                .param("actorId", actorId)
                .param("path", path)
                .param("keyHash", keyHash)
                .param("payloadHash", payloadHash)
                .param("expiresAt", Timestamp.from(Instant.now().plus(Duration.ofDays(30))))
                .update();

        IdempotencyRow existing = jdbc.sql("""
                SELECT payload_hash, response_json::text AS response_json, expires_at
                FROM claves_idempotencia_negocio
                WHERE tenant_id = :tenantId AND usuario_id = :actorId
                  AND metodo = 'POST' AND ruta = :path AND key_hash = :keyHash
                FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("actorId", actorId)
                .param("path", path)
                .param("keyHash", keyHash)
                .query((rs, rowNum) -> new IdempotencyRow(
                        rs.getBytes("payload_hash"),
                        rs.getString("response_json"),
                        rs.getTimestamp("expires_at").toInstant()))
                .single();

        if (!MessageDigest.isEqual(payloadHash, existing.payloadHash())) {
            throw new InventoryException(
                    HttpStatus.CONFLICT,
                    "IDEMPOTENCY_CONFLICT",
                    "Idempotency-Key was used with a different request");
        }
        if (inserted == 0) {
            if (existing.responseJson() == null) {
                if (!existing.expiresAt().isAfter(Instant.now())) {
                    throw new InventoryException(
                            HttpStatus.CONFLICT,
                            "IDEMPOTENCY_RESULT_EXPIRED",
                            "The stored result has expired; the operation was not re-executed");
                }
                throw new InventoryException(
                        HttpStatus.CONFLICT,
                        "IDEMPOTENCY_IN_PROGRESS",
                        "The operation with this Idempotency-Key is still in progress");
            }
            return readJson(existing.responseJson(), responseType);
        }

        T response = operation.get();
        jdbc.sql("""
                UPDATE claves_idempotencia_negocio
                SET response_status = 201, response_json = CAST(:responseJson AS jsonb)
                WHERE tenant_id = :tenantId AND usuario_id = :actorId
                  AND metodo = 'POST' AND ruta = :path AND key_hash = :keyHash
                """)
                .param("responseJson", json(response))
                .param("tenantId", tenantId)
                .param("actorId", actorId)
                .param("path", path)
                .param("keyHash", keyHash)
                .update();
        return response;
    }

    public static String decimal(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    public static String money(BigDecimal value) {
        return value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    public static String normalizeName(String value) {
        return Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
    }

    public static InventoryException notFound(String message) {
        return new InventoryException(
                HttpStatus.NOT_FOUND, "TENANT_RESOURCE_NOT_FOUND", message);
    }

    public static BigDecimal decimalRequired(String value, String field) {
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException exception) {
            throw new InventoryException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    field + " must be a decimal value");
        }
    }

    public static String decimalOrNull(BigDecimal value) {
        return value == null ? null : decimal(value);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not serialize inventory operation data", exception);
        }
    }

    private <T> T readJson(String value, Class<T> responseType) {
        try {
            return objectMapper.readValue(value, responseType);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not restore idempotent inventory response", exception);
        }
    }

    private record IdempotencyRow(byte[] payloadHash, String responseJson, Instant expiresAt) {
    }
}
