CREATE TABLE unidades_medida (
    id UUID PRIMARY KEY,
    codigo VARCHAR(24) NOT NULL UNIQUE,
    nombre VARCHAR(80) NOT NULL,
    dimension VARCHAR(24) NOT NULL,
    es_discreta BOOLEAN NOT NULL,
    precision SMALLINT NOT NULL,
    activa BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT unidades_precision_check CHECK (precision BETWEEN 0 AND 9)
);

INSERT INTO unidades_medida (id, codigo, nombre, dimension, es_discreta, precision) VALUES
    ('00000000-0000-4000-8000-000000000001', 'g', 'gramo', 'MASA', FALSE, 3),
    ('00000000-0000-4000-8000-000000000002', 'kg', 'kilogramo', 'MASA', FALSE, 3),
    ('00000000-0000-4000-8000-000000000003', 'ml', 'mililitro', 'VOLUMEN', FALSE, 3),
    ('00000000-0000-4000-8000-000000000004', 'l', 'litro', 'VOLUMEN', FALSE, 3),
    ('00000000-0000-4000-8000-000000000005', 'unidad', 'unidad', 'UNIDAD', TRUE, 0);

CREATE TABLE conversiones_unidad (
    id UUID PRIMARY KEY,
    unidad_origen_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    unidad_destino_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    factor NUMERIC(18, 9) NOT NULL,
    dimension VARCHAR(24) NOT NULL,
    activa BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT conversiones_unidad_factor_check CHECK (factor > 0),
    CONSTRAINT conversiones_unidad_distintas_check CHECK (unidad_origen_id <> unidad_destino_id),
    CONSTRAINT conversiones_unidad_par_unique UNIQUE (unidad_origen_id, unidad_destino_id)
);

INSERT INTO conversiones_unidad
    (id, unidad_origen_id, unidad_destino_id, factor, dimension)
VALUES
    ('00000000-0000-4000-8000-000000000011', '00000000-0000-4000-8000-000000000001',
     '00000000-0000-4000-8000-000000000002', 0.001, 'MASA'),
    ('00000000-0000-4000-8000-000000000012', '00000000-0000-4000-8000-000000000002',
     '00000000-0000-4000-8000-000000000001', 1000, 'MASA'),
    ('00000000-0000-4000-8000-000000000013', '00000000-0000-4000-8000-000000000003',
     '00000000-0000-4000-8000-000000000004', 0.001, 'VOLUMEN'),
    ('00000000-0000-4000-8000-000000000014', '00000000-0000-4000-8000-000000000004',
     '00000000-0000-4000-8000-000000000003', 1000, 'VOLUMEN');

CREATE TABLE categorias_ingredientes (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    nombre VARCHAR(100) NOT NULL,
    nombre_normalizado VARCHAR(100) NOT NULL,
    activa BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT categorias_ingredientes_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT categorias_ingredientes_nombre_unique UNIQUE (tenant_id, nombre_normalizado)
);

CREATE INDEX categorias_ingredientes_lista_idx
    ON categorias_ingredientes (tenant_id, activa, nombre_normalizado);

CREATE TABLE ingredientes (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    categoria_id UUID,
    nombre VARCHAR(160) NOT NULL,
    nombre_normalizado VARCHAR(160) NOT NULL,
    unidad_inventario_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    stock_minimo NUMERIC(14, 3) NOT NULL DEFAULT 0,
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ingredientes_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT ingredientes_categoria_fk FOREIGN KEY (tenant_id, categoria_id)
        REFERENCES categorias_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ingredientes_stock_minimo_check CHECK (stock_minimo >= 0)
);

CREATE INDEX ingredientes_lista_idx
    ON ingredientes (tenant_id, activo, nombre_normalizado);
CREATE INDEX ingredientes_categoria_idx
    ON ingredientes (tenant_id, categoria_id, activo);

CREATE TABLE lotes_ingredientes (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    ingrediente_id UUID NOT NULL,
    compra_detalle_id UUID,
    tipo_origen VARCHAR(24) NOT NULL,
    fecha_ingreso TIMESTAMPTZ NOT NULL,
    cantidad_inicial NUMERIC(14, 3) NOT NULL,
    costo_unitario NUMERIC(14, 6),
    costo_desconocido BOOLEAN NOT NULL DEFAULT FALSE,
    referencia VARCHAR(160),
    unidad_compra_id UUID REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    cantidad_compra NUMERIC(14, 3),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT lotes_ingredientes_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT lotes_ingredientes_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT lotes_ingredientes_tipo_check
        CHECK (tipo_origen IN ('INICIAL', 'COMPRA', 'AJUSTE', 'CORRECCION')),
    CONSTRAINT lotes_ingredientes_cantidad_check CHECK (cantidad_inicial > 0),
    CONSTRAINT lotes_ingredientes_costo_check CHECK (
        (costo_desconocido AND costo_unitario IS NULL)
        OR (NOT costo_desconocido AND costo_unitario IS NOT NULL AND costo_unitario >= 0)
    ),
    CONSTRAINT lotes_ingredientes_unidad_compra_check CHECK (
        (unidad_compra_id IS NULL AND cantidad_compra IS NULL)
        OR (unidad_compra_id IS NOT NULL AND cantidad_compra IS NOT NULL AND cantidad_compra > 0)
    )
);

CREATE INDEX lotes_ingredientes_fifo_idx
    ON lotes_ingredientes (tenant_id, ingrediente_id, fecha_ingreso, id);

CREATE TABLE movimientos_ingredientes (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    ingrediente_id UUID NOT NULL,
    lote_id UUID NOT NULL,
    tipo VARCHAR(28) NOT NULL,
    cantidad_delta NUMERIC(14, 3) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    costo_unitario_snapshot NUMERIC(14, 6),
    referencia_tipo VARCHAR(32) NOT NULL,
    referencia_id UUID NOT NULL,
    ocurrido_at TIMESTAMPTZ NOT NULL,
    motivo VARCHAR(500),
    origen VARCHAR(20) NOT NULL,
    correlation_id UUID,
    creado_por UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT movimientos_ingredientes_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT movimientos_ingredientes_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT movimientos_ingredientes_lote_fk FOREIGN KEY (tenant_id, lote_id)
        REFERENCES lotes_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT movimientos_ingredientes_actor_fk FOREIGN KEY (tenant_id, creado_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT movimientos_ingredientes_cantidad_check CHECK (cantidad_delta <> 0),
    CONSTRAINT movimientos_ingredientes_tipo_check CHECK (
        tipo IN ('APERTURA', 'COMPRA', 'CONSUMO', 'AJUSTE_POSITIVO', 'AJUSTE_NEGATIVO',
                 'CORRECCION_COMPRA', 'REVERSA_CONSUMO')
    ),
    CONSTRAINT movimientos_ingredientes_origen_check
        CHECK (origen IN ('MANUAL', 'SISTEMA', 'IA'))
);

CREATE INDEX movimientos_ingredientes_fecha_idx
    ON movimientos_ingredientes (tenant_id, ingrediente_id, ocurrido_at, id);
CREATE INDEX movimientos_ingredientes_lote_idx
    ON movimientos_ingredientes (tenant_id, lote_id, ocurrido_at, id);
CREATE INDEX movimientos_ingredientes_referencia_idx
    ON movimientos_ingredientes (tenant_id, referencia_tipo, referencia_id);

CREATE TABLE inventarios_iniciales (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    ingrediente_id UUID NOT NULL,
    lote_id UUID NOT NULL,
    cantidad NUMERIC(14, 3) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    fecha_corte TIMESTAMPTZ NOT NULL,
    movimiento_id UUID NOT NULL,
    creado_por UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT inventarios_iniciales_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT inventarios_iniciales_lote_fk FOREIGN KEY (tenant_id, lote_id)
        REFERENCES lotes_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT inventarios_iniciales_movimiento_fk FOREIGN KEY (tenant_id, movimiento_id)
        REFERENCES movimientos_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT inventarios_iniciales_actor_fk FOREIGN KEY (tenant_id, creado_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT inventarios_iniciales_cantidad_check CHECK (cantidad > 0),
    CONSTRAINT inventarios_iniciales_movimiento_unique UNIQUE (tenant_id, movimiento_id),
    CONSTRAINT inventarios_iniciales_fecha_unique UNIQUE (tenant_id, ingrediente_id, fecha_corte)
);

CREATE TABLE ajustes_inventario (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    ingrediente_id UUID NOT NULL,
    lote_id UUID NOT NULL,
    cantidad_delta NUMERIC(14, 3) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    motivo VARCHAR(500) NOT NULL,
    movimiento_id UUID NOT NULL,
    creado_por UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ajustes_inventario_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ajustes_inventario_lote_fk FOREIGN KEY (tenant_id, lote_id)
        REFERENCES lotes_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ajustes_inventario_movimiento_fk FOREIGN KEY (tenant_id, movimiento_id)
        REFERENCES movimientos_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ajustes_inventario_actor_fk FOREIGN KEY (tenant_id, creado_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT ajustes_inventario_delta_check CHECK (cantidad_delta <> 0),
    CONSTRAINT ajustes_inventario_movimiento_unique UNIQUE (tenant_id, movimiento_id)
);

CREATE TABLE compras (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    numero VARCHAR(32) NOT NULL,
    fecha_compra TIMESTAMPTZ NOT NULL,
    proveedor_nombre_snapshot VARCHAR(160),
    subtotal NUMERIC(14, 2) NOT NULL,
    total NUMERIC(14, 2) NOT NULL,
    estado VARCHAR(20) NOT NULL DEFAULT 'REGISTRADA',
    observacion VARCHAR(500),
    moneda CHAR(3) NOT NULL DEFAULT 'PEN',
    pagada_at TIMESTAMPTZ NOT NULL,
    metodo_pago VARCHAR(16) NOT NULL,
    referencia_pago VARCHAR(120),
    creado_por UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT compras_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT compras_numero_unique UNIQUE (tenant_id, numero),
    CONSTRAINT compras_actor_fk FOREIGN KEY (tenant_id, creado_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT compras_importes_check CHECK (subtotal > 0 AND total = subtotal),
    CONSTRAINT compras_estado_check CHECK (estado = 'REGISTRADA'),
    CONSTRAINT compras_moneda_check CHECK (moneda = 'PEN'),
    CONSTRAINT compras_metodo_pago_check CHECK (metodo_pago IN ('EFECTIVO', 'YAPE'))
);

CREATE INDEX compras_fecha_idx ON compras (tenant_id, fecha_compra DESC, id);

CREATE TABLE compras_detalle (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    compra_id UUID NOT NULL,
    ingrediente_id UUID NOT NULL,
    cantidad NUMERIC(14, 3) NOT NULL,
    unidad_compra_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    cantidad_base NUMERIC(14, 3) NOT NULL,
    unidad_base_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    precio_unitario NUMERIC(14, 6) NOT NULL,
    precio_total NUMERIC(14, 2) NOT NULL,
    costo_unitario_base NUMERIC(14, 6) NOT NULL,
    lote_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT compras_detalle_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT compras_detalle_compra_fk FOREIGN KEY (tenant_id, compra_id)
        REFERENCES compras(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT compras_detalle_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT compras_detalle_lote_fk FOREIGN KEY (tenant_id, lote_id)
        REFERENCES lotes_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT compras_detalle_cantidades_check CHECK (cantidad > 0 AND cantidad_base > 0),
    CONSTRAINT compras_detalle_precios_check
        CHECK (precio_unitario >= 0 AND precio_total > 0 AND costo_unitario_base >= 0),
    CONSTRAINT compras_detalle_lote_unique UNIQUE (tenant_id, lote_id)
);

ALTER TABLE lotes_ingredientes
    ADD CONSTRAINT lotes_ingredientes_compra_detalle_fk
    FOREIGN KEY (tenant_id, compra_detalle_id)
    REFERENCES compras_detalle(tenant_id, id) ON DELETE RESTRICT;

CREATE TABLE historial_precios_compra (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    ingrediente_id UUID NOT NULL,
    compra_detalle_id UUID NOT NULL,
    precio_unitario NUMERIC(14, 6) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    fecha_vigencia TIMESTAMPTZ NOT NULL,
    registrado_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT historial_precios_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT historial_precios_detalle_fk FOREIGN KEY (tenant_id, compra_detalle_id)
        REFERENCES compras_detalle(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT historial_precios_precio_check CHECK (precio_unitario >= 0)
);

CREATE INDEX historial_precios_compra_ingrediente_fecha_idx
    ON historial_precios_compra (tenant_id, ingrediente_id, fecha_vigencia DESC);

CREATE TABLE correcciones_compras (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    compra_id UUID NOT NULL,
    motivo VARCHAR(500) NOT NULL,
    before_json JSONB NOT NULL,
    after_json JSONB NOT NULL,
    solicitada_por UUID NOT NULL,
    correlation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT correcciones_compras_compra_fk FOREIGN KEY (tenant_id, compra_id)
        REFERENCES compras(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT correcciones_compras_actor_fk FOREIGN KEY (tenant_id, solicitada_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT correcciones_compras_correlation_unique UNIQUE (tenant_id, correlation_id)
);

CREATE TABLE reservas_insumos (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    operacion_tipo VARCHAR(24) NOT NULL,
    operacion_id UUID NOT NULL,
    estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA',
    liberada_at TIMESTAMPTZ,
    consumida_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT reservas_insumos_operacion_unique UNIQUE (tenant_id, operacion_tipo, operacion_id),
    CONSTRAINT reservas_insumos_tipo_check CHECK (operacion_tipo = 'PRODUCCION'),
    CONSTRAINT reservas_insumos_estado_check CHECK (estado IN ('ACTIVA', 'LIBERADA', 'CONSUMIDA')),
    CONSTRAINT reservas_insumos_fin_check CHECK (
        (estado = 'ACTIVA' AND liberada_at IS NULL AND consumida_at IS NULL)
        OR (estado = 'LIBERADA' AND liberada_at IS NOT NULL AND consumida_at IS NULL)
        OR (estado = 'CONSUMIDA' AND liberada_at IS NULL AND consumida_at IS NOT NULL)
    )
);

CREATE INDEX reservas_insumos_activas_idx ON reservas_insumos (tenant_id, estado)
    WHERE estado = 'ACTIVA';

CREATE TABLE reservas_insumos_detalle (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    reserva_id UUID NOT NULL,
    ingrediente_id UUID NOT NULL,
    lote_id UUID NOT NULL,
    cantidad_reservada NUMERIC(14, 3) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT reservas_detalle_reserva_fk FOREIGN KEY (tenant_id, reserva_id)
        REFERENCES reservas_insumos(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT reservas_detalle_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT reservas_detalle_lote_fk FOREIGN KEY (tenant_id, lote_id)
        REFERENCES lotes_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT reservas_detalle_cantidad_check CHECK (cantidad_reservada > 0),
    CONSTRAINT reservas_detalle_unico UNIQUE (tenant_id, reserva_id, lote_id, ingrediente_id)
);

CREATE TABLE eventos_reserva_insumos (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    reserva_id UUID NOT NULL,
    reserva_detalle_id UUID NOT NULL,
    tipo VARCHAR(16) NOT NULL,
    cantidad NUMERIC(14, 3) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    motivo VARCHAR(500),
    ocurrido_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    creado_por UUID NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT eventos_reserva_detalle_fk FOREIGN KEY (tenant_id, reserva_detalle_id)
        REFERENCES reservas_insumos_detalle(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT eventos_reserva_actor_fk FOREIGN KEY (tenant_id, creado_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT eventos_reserva_tipo_check CHECK (tipo IN ('RESERVAR', 'CONSUMIR', 'LIBERAR')),
    CONSTRAINT eventos_reserva_cantidad_check CHECK (cantidad > 0)
);

CREATE INDEX eventos_reserva_consulta_idx
    ON eventos_reserva_insumos (tenant_id, reserva_id, reserva_detalle_id, ocurrido_at, id);

CREATE TABLE registros_auditoria_negocio (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    actor_id UUID NOT NULL,
    accion VARCHAR(80) NOT NULL,
    recurso_tipo VARCHAR(40) NOT NULL,
    recurso_id UUID NOT NULL,
    resultado VARCHAR(24) NOT NULL DEFAULT 'SUCCESS',
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    correlation_id UUID NOT NULL,
    datos_antes JSONB,
    datos_despues JSONB,
    motivo VARCHAR(500),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT auditoria_negocio_actor_fk FOREIGN KEY (tenant_id, actor_id)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT
);

CREATE INDEX auditoria_negocio_recurso_fecha_idx
    ON registros_auditoria_negocio (tenant_id, recurso_tipo, recurso_id, occurred_at DESC);

CREATE INDEX auditoria_negocio_tenant_fecha_idx
    ON registros_auditoria_negocio (tenant_id, occurred_at DESC);

CREATE FUNCTION impedir_cambio_ledger_negocio() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Append-only business history cannot be updated or deleted'
        USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER movimientos_ingredientes_append_only
    BEFORE UPDATE OR DELETE ON movimientos_ingredientes
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER inventarios_iniciales_append_only
    BEFORE UPDATE OR DELETE ON inventarios_iniciales
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER ajustes_inventario_append_only
    BEFORE UPDATE OR DELETE ON ajustes_inventario
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER compras_append_only
    BEFORE UPDATE OR DELETE ON compras
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER compras_detalle_append_only
    BEFORE UPDATE OR DELETE ON compras_detalle
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER historial_precios_compra_append_only
    BEFORE UPDATE OR DELETE ON historial_precios_compra
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER correcciones_compras_append_only
    BEFORE UPDATE OR DELETE ON correcciones_compras
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER eventos_reserva_insumos_append_only
    BEFORE UPDATE OR DELETE ON eventos_reserva_insumos
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
CREATE TRIGGER registros_auditoria_negocio_append_only
    BEFORE UPDATE OR DELETE ON registros_auditoria_negocio
    FOR EACH ROW EXECUTE FUNCTION impedir_cambio_ledger_negocio();
