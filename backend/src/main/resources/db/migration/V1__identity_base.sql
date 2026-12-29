CREATE TABLE usuarios (
    id UUID PRIMARY KEY,
    nombres VARCHAR(120) NOT NULL,
    apellidos VARCHAR(120) NOT NULL,
    dni VARCHAR(20),
    email VARCHAR(320) NOT NULL,
    email_normalized VARCHAR(320) NOT NULL UNIQUE,
    celular VARCHAR(30),
    password_hash VARCHAR(255) NOT NULL,
    estado VARCHAR(24) NOT NULL DEFAULT 'PENDIENTE_VERIFICACION',
    email_verificado_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT usuarios_estado_check CHECK (estado IN ('PENDIENTE_VERIFICACION', 'ACTIVO', 'BLOQUEADO', 'ELIMINACION_PENDIENTE', 'DESACTIVADO'))
);

CREATE TABLE configuracion_2fa (
    user_id UUID PRIMARY KEY REFERENCES usuarios(id) ON DELETE RESTRICT,
    habilitado BOOLEAN NOT NULL DEFAULT FALSE,
    canal VARCHAR(16),
    secreto_cifrado BYTEA,
    habilitado_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT configuracion_2fa_canal_check CHECK (canal IS NULL OR canal = 'EMAIL')
);

CREATE TABLE negocios (
    id UUID PRIMARY KEY,
    propietario_usuario_id UUID NOT NULL REFERENCES usuarios(id) ON DELETE RESTRICT,
    nombre_comercial VARCHAR(160) NOT NULL,
    logo_file_id UUID,
    color_principal CHAR(7),
    estado VARCHAR(32) NOT NULL DEFAULT 'ACTIVO',
    zona_horaria VARCHAR(64) NOT NULL DEFAULT 'America/Lima',
    moneda CHAR(3) NOT NULL DEFAULT 'PEN',
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT negocios_propietario_unique UNIQUE (id, propietario_usuario_id),
    CONSTRAINT negocios_estado_check CHECK (estado IN ('ACTIVO', 'PAUSADO', 'ELIMINACION_PENDIENTE', 'SUSPENDIDO')),
    CONSTRAINT negocios_moneda_check CHECK (moneda = 'PEN')
);

CREATE TABLE miembros_negocio (
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    usuario_id UUID NOT NULL REFERENCES usuarios(id) ON DELETE RESTRICT,
    rol VARCHAR(24) NOT NULL DEFAULT 'PROPIETARIO',
    estado VARCHAR(20) NOT NULL DEFAULT 'ACTIVO',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, usuario_id),
    CONSTRAINT miembros_negocio_rol_check CHECK (rol = 'PROPIETARIO'),
    CONSTRAINT miembros_negocio_estado_check CHECK (estado = 'ACTIVO')
);

CREATE TABLE dispositivos (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    usuario_id UUID NOT NULL,
    identificador_hash BYTEA NOT NULL,
    tipo VARCHAR(24) NOT NULL DEFAULT 'WEB_SESSION',
    nombre VARCHAR(120),
    ubicacion_aproximada VARCHAR(120),
    confiable_hasta TIMESTAMPTZ,
    ultimo_acceso_at TIMESTAMPTZ,
    revocado_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT dispositivos_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT dispositivos_miembro_fk FOREIGN KEY (tenant_id, usuario_id)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT dispositivos_identificador_unique UNIQUE (tenant_id, usuario_id, identificador_hash)
);

CREATE TABLE verificaciones_cuenta (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES usuarios(id) ON DELETE RESTRICT,
    tenant_id UUID REFERENCES negocios(id) ON DELETE RESTRICT,
    proposito VARCHAR(20) NOT NULL,
    canal VARCHAR(12) NOT NULL DEFAULT 'EMAIL',
    destino_hash BYTEA NOT NULL,
    codigo_hash VARCHAR(100) NOT NULL,
    session_to_revoke_id UUID,
    device_label VARCHAR(120),
    expira_at TIMESTAMPTZ NOT NULL,
    usado_at TIMESTAMPTZ,
    intentos SMALLINT NOT NULL DEFAULT 0,
    estado VARCHAR(16) NOT NULL DEFAULT 'PENDIENTE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT verificaciones_proposito_check CHECK (proposito IN ('EMAIL_VERIFY', 'LOGIN_2FA', 'ENROLL_2FA', 'DISABLE_2FA')),
    CONSTRAINT verificaciones_canal_check CHECK (canal = 'EMAIL'),
    CONSTRAINT verificaciones_estado_check CHECK (estado IN ('PENDIENTE', 'USADA', 'EXPIRADA', 'REVOCADA', 'BLOQUEADA')),
    CONSTRAINT verificaciones_intentos_check CHECK (intentos BETWEEN 0 AND 5)
);

CREATE INDEX verificaciones_usuario_proposito_fecha_idx ON verificaciones_cuenta(user_id, proposito, created_at DESC);
CREATE INDEX verificaciones_expiracion_idx ON verificaciones_cuenta(expira_at) WHERE estado = 'PENDIENTE';
ALTER TABLE verificaciones_cuenta
    ADD CONSTRAINT verificaciones_miembro_fk
    FOREIGN KEY (tenant_id, user_id)
    REFERENCES miembros_negocio(tenant_id, usuario_id)
    ON DELETE RESTRICT;

CREATE TABLE sesiones_usuario (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES negocios(id) ON DELETE RESTRICT,
    usuario_id UUID NOT NULL REFERENCES usuarios(id) ON DELETE RESTRICT,
    dispositivo_id UUID NOT NULL,
    token_hash BYTEA NOT NULL UNIQUE,
    device_label VARCHAR(120) NOT NULL,
    creada_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ultima_actividad_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expira_at TIMESTAMPTZ NOT NULL,
    revocada_at TIMESTAMPTZ,
    motivo_revocacion VARCHAR(32),
    estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA',
    CONSTRAINT sesiones_estado_check CHECK (estado IN ('ACTIVA', 'REVOCADA', 'EXPIRADA')),
    CONSTRAINT sesiones_expiracion_check CHECK (expira_at > creada_at),
    CONSTRAINT sesiones_tenant_id_unique UNIQUE (tenant_id, id),
    CONSTRAINT sesiones_miembro_fk FOREIGN KEY (tenant_id, usuario_id)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT sesiones_dispositivo_fk FOREIGN KEY (tenant_id, dispositivo_id)
        REFERENCES dispositivos(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX sesiones_usuario_vigentes_idx ON sesiones_usuario(tenant_id, usuario_id, expira_at) WHERE estado = 'ACTIVA';

ALTER TABLE verificaciones_cuenta
    ADD CONSTRAINT verificaciones_sesion_revoke_fk
    FOREIGN KEY (tenant_id, session_to_revoke_id)
    REFERENCES sesiones_usuario(tenant_id, id)
    ON DELETE RESTRICT;

CREATE TABLE tokens_restauracion_password (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES usuarios(id) ON DELETE RESTRICT,
    token_hash BYTEA NOT NULL UNIQUE,
    creado_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expira_at TIMESTAMPTZ NOT NULL,
    usado_at TIMESTAMPTZ,
    revocado_at TIMESTAMPTZ,
    correlation_id UUID NOT NULL,
    CONSTRAINT tokens_reset_expiracion_check CHECK (expira_at > creado_at)
);

CREATE INDEX tokens_reset_usuario_expiracion_idx ON tokens_restauracion_password(user_id, expira_at);

CREATE TABLE intentos_acceso (
    id UUID PRIMARY KEY,
    identificador_hash BYTEA NOT NULL,
    usuario_id UUID REFERENCES usuarios(id) ON DELETE RESTRICT,
    ocurrido_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    resultado VARCHAR(20) NOT NULL,
    ip_hash BYTEA,
    dispositivo_hash BYTEA,
    CONSTRAINT intentos_acceso_resultado_check CHECK (resultado IN ('LOGIN_FAILED', 'LOGIN_SUCCEEDED', 'RECOVERY_REQUEST', 'VERIFICATION_RESEND', 'REGISTER_ATTEMPT'))
);

CREATE INDEX intentos_acceso_identificador_fecha_idx ON intentos_acceso(identificador_hash, ocurrido_at DESC);
CREATE INDEX intentos_acceso_usuario_fecha_idx ON intentos_acceso(usuario_id, ocurrido_at DESC);

CREATE TABLE outbox_notificaciones (
    id UUID PRIMARY KEY,
    tenant_id UUID REFERENCES negocios(id) ON DELETE RESTRICT,
    user_id UUID NOT NULL REFERENCES usuarios(id) ON DELETE RESTRICT,
    tipo VARCHAR(24) NOT NULL,
    payload_cifrado BYTEA NOT NULL,
    nonce BYTEA NOT NULL,
    estado VARCHAR(16) NOT NULL DEFAULT 'PENDIENTE',
    intentos SMALLINT NOT NULL DEFAULT 0,
    proximo_intento_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expira_at TIMESTAMPTZ NOT NULL,
    enviado_at TIMESTAMPTZ,
    codigo_error VARCHAR(80),
    correlation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT outbox_estado_check CHECK (estado IN ('PENDIENTE', 'ENVIADO', 'EXPIRADO', 'FALLIDO')),
    CONSTRAINT outbox_intentos_check CHECK (intentos BETWEEN 0 AND 5)
);

CREATE INDEX outbox_pendiente_idx ON outbox_notificaciones(estado, proximo_intento_at) WHERE estado = 'PENDIENTE';
ALTER TABLE outbox_notificaciones
    ADD CONSTRAINT outbox_miembro_fk
    FOREIGN KEY (tenant_id, user_id)
    REFERENCES miembros_negocio(tenant_id, usuario_id)
    ON DELETE RESTRICT;

CREATE TABLE registros_auditoria_identidad (
    id UUID PRIMARY KEY,
    tenant_id UUID REFERENCES negocios(id) ON DELETE RESTRICT,
    user_id UUID REFERENCES usuarios(id) ON DELETE RESTRICT,
    accion VARCHAR(80) NOT NULL,
    resultado VARCHAR(24) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    correlation_id UUID NOT NULL,
    datos_antes JSONB,
    datos_despues JSONB,
    motivo VARCHAR(200)
);

CREATE INDEX auditoria_identidad_tenant_fecha_idx ON registros_auditoria_identidad(tenant_id, occurred_at DESC);
ALTER TABLE registros_auditoria_identidad
    ADD CONSTRAINT auditoria_identidad_miembro_fk
    FOREIGN KEY (tenant_id, user_id)
    REFERENCES miembros_negocio(tenant_id, usuario_id)
    ON DELETE RESTRICT;

CREATE TABLE claves_idempotencia_registro (
    id UUID PRIMARY KEY,
    scope_hash BYTEA NOT NULL,
    key_hash BYTEA NOT NULL,
    payload_hash BYTEA NOT NULL,
    response_json JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT registro_idempotencia_scope_key_unique UNIQUE(scope_hash, key_hash)
);

CREATE INDEX registro_idempotencia_expiracion_idx ON claves_idempotencia_registro(expires_at);

CREATE TABLE claves_idempotencia_negocio (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    usuario_id UUID NOT NULL,
    metodo VARCHAR(8) NOT NULL,
    ruta VARCHAR(200) NOT NULL,
    key_hash BYTEA NOT NULL,
    payload_hash BYTEA NOT NULL,
    response_status SMALLINT,
    response_json JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT claves_idempotencia_negocio_scope_key_unique
        UNIQUE (tenant_id, usuario_id, metodo, ruta, key_hash),
    CONSTRAINT claves_idempotencia_negocio_member_fk FOREIGN KEY (tenant_id, usuario_id)
        REFERENCES miembros_negocio(tenant_id, usuario_id) ON DELETE RESTRICT,
    CONSTRAINT claves_idempotencia_negocio_expiry_check CHECK (expires_at > created_at),
    CONSTRAINT claves_idempotencia_negocio_response_check
        CHECK ((response_status IS NULL) = (response_json IS NULL))
);

CREATE INDEX claves_idempotencia_negocio_expiracion_idx ON claves_idempotencia_negocio(expires_at);
