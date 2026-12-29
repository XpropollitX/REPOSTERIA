package com.reposteria.backend.inventory;

import com.reposteria.backend.inventory.InventoryDtos.UnitView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class UnitConversionService {

    private static final int QUANTITY_SCALE = 3;
    private final JdbcClient jdbc;

    public UnitConversionService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UnitView requireUnit(UUID unitId) {
        return findUnit(unitId).orElseThrow(() -> new InventoryException(
                HttpStatus.NOT_FOUND, "UNIT_NOT_FOUND", "Measurement unit was not found"));
    }

    public List<UnitView> listUnits() {
        return jdbc.sql("""
                SELECT id, codigo, nombre, dimension, es_discreta, precision
                FROM unidades_medida
                WHERE activa = TRUE
                ORDER BY dimension, codigo
                """)
                .query((rs, rowNum) -> new UnitView(
                        rs.getObject("id", UUID.class),
                        rs.getString("codigo"),
                        rs.getString("nombre"),
                        rs.getString("dimension"),
                        rs.getBoolean("es_discreta"),
                        rs.getInt("precision")))
                .list();
    }

    public BigDecimal convert(BigDecimal quantity, UUID fromUnitId, UUID toUnitId) {
        UnitView from = requireUnit(fromUnitId);
        UnitView to = requireUnit(toUnitId);
        if (!from.dimension().equals(to.dimension())) {
            throw incompatibleUnits();
        }
        if (from.discrete() != to.discrete()) {
            throw incompatibleUnits();
        }

        BigDecimal converted;
        if (from.id().equals(to.id())) {
            converted = quantity;
        } else {
            BigDecimal factor = jdbc.sql("""
                    SELECT factor
                    FROM conversiones_unidad
                    WHERE unidad_origen_id = :fromUnitId
                      AND unidad_destino_id = :toUnitId
                      AND activa = TRUE
                      AND dimension = :dimension
                    """)
                    .param("fromUnitId", from.id())
                    .param("toUnitId", to.id())
                    .param("dimension", from.dimension())
                    .query(BigDecimal.class)
                    .list()
                    .stream()
                    .findFirst()
                    .orElseThrow(UnitConversionService::incompatibleUnits);
            converted = quantity.multiply(factor);
        }

        BigDecimal normalized = converted.setScale(QUANTITY_SCALE, RoundingMode.HALF_UP);
        if (quantity.signum() != 0 && normalized.signum() == 0) {
            throw new InventoryException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "CONVERSION_PRECISION_LOSS",
                    "The converted quantity is below the supported precision");
        }
        if (to.discrete() && normalized.stripTrailingZeros().scale() > 0) {
            throw new InventoryException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "DISCRETE_UNIT_FRACTION",
                    "Discrete units require whole-number quantities");
        }
        return normalized;
    }

    public BigDecimal convertUnitCostToBase(
            BigDecimal unitCost,
            UUID fromUnitId,
            UUID baseUnitId) {
        if (unitCost == null) {
            return null;
        }
        BigDecimal quantityFactor = convert(BigDecimal.ONE, fromUnitId, baseUnitId);
        if (quantityFactor.signum() <= 0) {
            throw incompatibleUnits();
        }
        return unitCost.divide(quantityFactor, 6, RoundingMode.HALF_UP);
    }

    public BigDecimal requireQuantity(BigDecimal quantity, UUID unitId) {
        UnitView unit = requireUnit(unitId);
        BigDecimal normalized;
        try {
            normalized = quantity.setScale(QUANTITY_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new InventoryException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Quantity supports at most three decimal places");
        }
        if (unit.discrete() && normalized.stripTrailingZeros().scale() > 0) {
            throw new InventoryException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "DISCRETE_UNIT_FRACTION",
                    "Discrete units require whole-number quantities");
        }
        return normalized;
    }

    private java.util.Optional<UnitView> findUnit(UUID unitId) {
        return jdbc.sql("""
                SELECT id, codigo, nombre, dimension, es_discreta, precision
                FROM unidades_medida
                WHERE id = :unitId AND activa = TRUE
                """)
                .param("unitId", unitId)
                .query((rs, rowNum) -> new UnitView(
                        rs.getObject("id", UUID.class),
                        rs.getString("codigo"),
                        rs.getString("nombre"),
                        rs.getString("dimension"),
                        rs.getBoolean("es_discreta"),
                        rs.getInt("precision")))
                .list()
                .stream()
                .findFirst();
    }

    private static InventoryException incompatibleUnits() {
        return new InventoryException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "INCOMPATIBLE_UNITS",
                "No approved conversion exists between these units");
    }
}
