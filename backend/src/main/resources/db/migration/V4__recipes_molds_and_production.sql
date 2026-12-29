CREATE TABLE productos (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    categoria_id UUID,
    nombre VARCHAR(100) NOT NULL,
    nombre_normalizado VARCHAR(100) NOT NULL,
    descripcion TEXT,
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    foto_principal_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT productos_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT productos_nombre_unique UNIQUE (tenant_id, nombre_normalizado)
);

CREATE TABLE presentaciones (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    producto_id UUID NOT NULL,
    nombre VARCHAR(100) NOT NULL,
    nombre_normalizado VARCHAR(100) NOT NULL,
    unidad_venta_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    cantidad_unidad_base INTEGER NOT NULL,
    precio_venta NUMERIC(14, 2) NOT NULL,
    activa BOOLEAN NOT NULL DEFAULT TRUE,
    fraccionable BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT presentaciones_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT presentaciones_producto_fk FOREIGN KEY (tenant_id, producto_id)
        REFERENCES productos(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT presentaciones_nombre_unique UNIQUE (tenant_id, producto_id, nombre_normalizado),
    CONSTRAINT presentaciones_cantidad_check CHECK (cantidad_unidad_base > 0),
    CONSTRAINT presentaciones_precio_check CHECK (precio_venta >= 0)
);

CREATE TABLE recetas (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    producto_id UUID NOT NULL,
    nombre VARCHAR(160) NOT NULL,
    rendimiento_referencia INTEGER NOT NULL,
    estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA',
    version_actual INTEGER NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT recetas_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT recetas_producto_fk FOREIGN KEY (tenant_id, producto_id)
        REFERENCES productos(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_estado_check CHECK (estado IN ('ACTIVA', 'INACTIVA')),
    CONSTRAINT recetas_rendimiento_check CHECK (rendimiento_referencia > 0),
    CONSTRAINT recetas_producto_nombre_unique UNIQUE (tenant_id, producto_id, nombre)
);

CREATE INDEX recetas_producto_estado_idx
    ON recetas (tenant_id, producto_id, estado);

CREATE TABLE recetas_versiones (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    receta_id UUID NOT NULL,
    numero_version INTEGER NOT NULL,
    rendimiento INTEGER NOT NULL,
    notas TEXT,
    creada_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    creada_por UUID NOT NULL,
    estado VARCHAR(16) NOT NULL DEFAULT 'VIGENTE',
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT recetas_versiones_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT recetas_versiones_receta_fk FOREIGN KEY (tenant_id, receta_id)
        REFERENCES recetas(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_versiones_actor_fk FOREIGN KEY (tenant_id, creada_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT recetas_versiones_numero_unique UNIQUE (tenant_id, receta_id, numero_version),
    CONSTRAINT recetas_versiones_rendimiento_check CHECK (rendimiento > 0),
    CONSTRAINT recetas_versiones_estado_check CHECK (estado IN ('VIGENTE', 'OBSOLETA'))
);

CREATE TABLE recetas_versiones_detalle (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    receta_version_id UUID NOT NULL,
    ingrediente_id UUID NOT NULL,
    cantidad NUMERIC(14, 3) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    es_opcional BOOLEAN NOT NULL DEFAULT FALSE,
    orden SMALLINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT recetas_detalle_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT recetas_detalle_version_fk FOREIGN KEY (tenant_id, receta_version_id)
        REFERENCES recetas_versiones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_detalle_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_detalle_cantidad_check CHECK (cantidad > 0),
    CONSTRAINT recetas_detalle_orden_unique UNIQUE (tenant_id, receta_version_id, orden)
);

CREATE TABLE recetas_presentaciones (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    receta_id UUID NOT NULL,
    presentacion_id UUID NOT NULL,
    rendimiento_por_presentacion INTEGER NOT NULL,
    activa BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT recetas_presentaciones_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT recetas_presentaciones_receta_fk FOREIGN KEY (tenant_id, receta_id)
        REFERENCES recetas(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_presentaciones_presentacion_fk FOREIGN KEY (tenant_id, presentacion_id)
        REFERENCES presentaciones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_presentaciones_unique UNIQUE (tenant_id, receta_id, presentacion_id),
    CONSTRAINT recetas_presentaciones_rendimiento_check CHECK (rendimiento_por_presentacion > 0)
);

CREATE TABLE moldes (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    nombre VARCHAR(100) NOT NULL,
    capacidad INTEGER NOT NULL,
    unidad_capacidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    cantidad_fisica INTEGER NOT NULL,
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT moldes_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT moldes_nombre_unique UNIQUE (tenant_id, nombre),
    CONSTRAINT moldes_capacidad_check CHECK (capacidad > 0),
    CONSTRAINT moldes_cantidad_check CHECK (cantidad_fisica > 0)
);

CREATE TABLE recetas_moldes (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    receta_id UUID NOT NULL,
    molde_id UUID NOT NULL,
    capacidad_efectiva INTEGER NOT NULL,
    notas VARCHAR(500),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT recetas_moldes_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT recetas_moldes_receta_fk FOREIGN KEY (tenant_id, receta_id)
        REFERENCES recetas(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_moldes_molde_fk FOREIGN KEY (tenant_id, molde_id)
        REFERENCES moldes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT recetas_moldes_unique UNIQUE (tenant_id, receta_id, molde_id),
    CONSTRAINT recetas_moldes_capacidad_check CHECK (capacidad_efectiva > 0)
);

CREATE TABLE producciones (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    numero VARCHAR(32) NOT NULL,
    receta_id UUID NOT NULL,
    receta_version_id UUID NOT NULL,
    pedido_especial_id UUID,
    cantidad_solicitada INTEGER NOT NULL,
    cantidad_real INTEGER,
    estado VARCHAR(20) NOT NULL,
    plan_snapshot JSONB NOT NULL,
    snapshot_hash BYTEA NOT NULL,
    costo_total NUMERIC(14, 2),
    costo_completo BOOLEAN NOT NULL DEFAULT FALSE,
    iniciada_at TIMESTAMPTZ,
    finalizada_at TIMESTAMPTZ,
    cancelada_at TIMESTAMPTZ,
    creada_por UUID NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT producciones_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT producciones_numero_unique UNIQUE (tenant_id, numero),
    CONSTRAINT producciones_receta_fk FOREIGN KEY (tenant_id, receta_id)
        REFERENCES recetas(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_version_fk FOREIGN KEY (tenant_id, receta_version_id)
        REFERENCES recetas_versiones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_actor_fk FOREIGN KEY (tenant_id, creada_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT producciones_estado_check CHECK (
        estado IN ('PLANIFICADA', 'CONFIRMADA', 'INICIADA', 'COMPLETADA', 'CANCELADA',
                   'CANCELADA_CONSUMO_PARCIAL', 'CORREGIDA_PARCIALMENTE')
    ),
    CONSTRAINT producciones_cantidad_check CHECK (cantidad_solicitada > 0),
    CONSTRAINT producciones_cantidad_real_check CHECK (cantidad_real IS NULL OR cantidad_real >= 0)
);

CREATE INDEX producciones_estado_fecha_idx
    ON producciones (tenant_id, estado, created_at);

CREATE TABLE producciones_tandas (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    produccion_id UUID NOT NULL,
    molde_id UUID NOT NULL,
    numero_tanda INTEGER NOT NULL,
    cantidad_planificada INTEGER NOT NULL,
    cantidad_real INTEGER,
    estado VARCHAR(16) NOT NULL DEFAULT 'PLANIFICADA',
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT producciones_tandas_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT producciones_tandas_produccion_fk FOREIGN KEY (tenant_id, produccion_id)
        REFERENCES producciones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_tandas_molde_fk FOREIGN KEY (tenant_id, molde_id)
        REFERENCES moldes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_tandas_numero_unique UNIQUE (tenant_id, produccion_id, numero_tanda),
    CONSTRAINT producciones_tandas_cantidad_check CHECK (cantidad_planificada > 0),
    CONSTRAINT producciones_tandas_real_check CHECK (cantidad_real IS NULL OR cantidad_real >= 0),
    CONSTRAINT producciones_tandas_estado_check CHECK (
        estado IN ('PLANIFICADA', 'INICIADA', 'COMPLETADA', 'CANCELADA')
    )
);

CREATE TABLE producciones_consumos (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    produccion_id UUID NOT NULL,
    ingrediente_id UUID NOT NULL,
    lote_ingrediente_id UUID NOT NULL,
    cantidad NUMERIC(14, 3) NOT NULL,
    unidad_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    costo_unitario_snapshot NUMERIC(14, 6),
    costo_total_snapshot NUMERIC(14, 2),
    movimiento_id UUID NOT NULL,
    costo_completo BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT producciones_consumos_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT producciones_consumos_produccion_fk FOREIGN KEY (tenant_id, produccion_id)
        REFERENCES producciones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_consumos_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_consumos_lote_fk FOREIGN KEY (tenant_id, lote_ingrediente_id)
        REFERENCES lotes_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_consumos_movimiento_fk FOREIGN KEY (tenant_id, movimiento_id)
        REFERENCES movimientos_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_consumos_cantidad_check CHECK (cantidad > 0),
    CONSTRAINT producciones_consumos_movimiento_unique UNIQUE (tenant_id, movimiento_id)
);

CREATE TABLE producciones_ingredientes_snapshot (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    produccion_id UUID NOT NULL,
    ingrediente_id UUID,
    nombre_snapshot VARCHAR(160) NOT NULL,
    cantidad_planificada NUMERIC(14, 3) NOT NULL,
    cantidad_real NUMERIC(14, 3),
    unidad_snapshot VARCHAR(80) NOT NULL,
    costo_snapshot NUMERIC(14, 6),
    lote_id UUID,
    costo_completo BOOLEAN NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT producciones_snapshot_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT producciones_snapshot_produccion_fk FOREIGN KEY (tenant_id, produccion_id)
        REFERENCES producciones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_snapshot_ingrediente_fk FOREIGN KEY (tenant_id, ingrediente_id)
        REFERENCES ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_snapshot_lote_fk FOREIGN KEY (tenant_id, lote_id)
        REFERENCES lotes_ingredientes(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_snapshot_cantidad_check CHECK (cantidad_planificada > 0),
    CONSTRAINT producciones_snapshot_real_check CHECK (cantidad_real IS NULL OR cantidad_real >= 0)
);

CREATE TABLE producciones_correcciones (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    produccion_id UUID NOT NULL,
    tipo VARCHAR(24) NOT NULL,
    motivo VARCHAR(500) NOT NULL,
    before_json JSONB NOT NULL,
    after_json JSONB NOT NULL,
    solicitada_por UUID NOT NULL,
    autorizada_por UUID,
    correlation_id UUID NOT NULL,
    estado VARCHAR(16) NOT NULL DEFAULT 'APLICADA',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT producciones_correcciones_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT producciones_correcciones_produccion_fk FOREIGN KEY (tenant_id, produccion_id)
        REFERENCES producciones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT producciones_correcciones_actor_fk FOREIGN KEY (tenant_id, solicitada_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT producciones_correcciones_authorizer_fk FOREIGN KEY (tenant_id, autorizada_por)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT producciones_correcciones_correlation_unique UNIQUE (tenant_id, correlation_id),
    CONSTRAINT producciones_correcciones_estado_check CHECK (estado IN ('APLICADA', 'RECHAZADA'))
);

CREATE TABLE lotes_productos (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    producto_id UUID NOT NULL,
    produccion_id UUID NOT NULL,
    fecha_produccion TIMESTAMPTZ NOT NULL,
    cantidad_inicial INTEGER NOT NULL,
    unidad_base_id UUID NOT NULL REFERENCES unidades_medida(id) ON DELETE RESTRICT,
    costo_total NUMERIC(14, 2),
    costo_unitario NUMERIC(14, 6),
    costo_completo BOOLEAN NOT NULL,
    estado VARCHAR(16) NOT NULL DEFAULT 'DISPONIBLE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT lotes_productos_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT lotes_productos_producto_fk FOREIGN KEY (tenant_id, producto_id)
        REFERENCES productos(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT lotes_productos_produccion_fk FOREIGN KEY (tenant_id, produccion_id)
        REFERENCES producciones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT lotes_productos_cantidad_check CHECK (cantidad_inicial > 0),
    CONSTRAINT lotes_productos_estado_check CHECK (
        estado IN ('DISPONIBLE', 'PARCIAL', 'AGOTADO')
    )
);

CREATE INDEX lotes_productos_fifo_idx
    ON lotes_productos (tenant_id, producto_id, fecha_produccion, id);

CREATE TABLE movimientos_productos (
    id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    producto_id UUID NOT NULL,
    presentacion_id UUID,
    lote_producto_id UUID NOT NULL,
    unidad_producto_id UUID,
    tipo VARCHAR(28) NOT NULL,
    cantidad_delta INTEGER NOT NULL,
    referencia_tipo VARCHAR(32) NOT NULL,
    referencia_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    motivo VARCHAR(500),
    correlation_id UUID,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT movimientos_productos_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT movimientos_productos_producto_fk FOREIGN KEY (tenant_id, producto_id)
        REFERENCES productos(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT movimientos_productos_presentacion_fk FOREIGN KEY (tenant_id, presentacion_id)
        REFERENCES presentaciones(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT movimientos_productos_lote_fk FOREIGN KEY (tenant_id, lote_producto_id)
        REFERENCES lotes_productos(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT movimientos_productos_cantidad_check CHECK (cantidad_delta <> 0),
    CONSTRAINT movimientos_productos_tipo_check CHECK (
        tipo IN ('PRODUCCION', 'DESCARTE', 'CORRECCION', 'VENTA', 'DEVOLUCION')
    )
);
