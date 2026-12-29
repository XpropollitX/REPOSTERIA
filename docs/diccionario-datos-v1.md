# Diccionario de datos PostgreSQL V1 - identidad y Etapa 4 aprobadas; dominios posteriores propuestos

## Estado y convenciones

Especificación lógica y física. **La sección 1 corresponde a Etapa 3 y la sección 2 a Etapa 4; ambas están aprobadas e implementadas en las migraciones V1–V3, con los límites y decisiones documentados en `docs/decisiones-negocio-v1.md`.** Las secciones 3 en adelante son propuestas, no DDL aprobado. La jerarquía de decisiones es `docs/decisiones-negocio-v1.md`. Identificadores y nombres se escriben en `snake_case`. Mapeo Java sugerido: `UUID -> UUID`, `NUMERIC -> BigDecimal`, `TIMESTAMPTZ -> Instant`, `DATE -> LocalDate`, `BOOLEAN -> Boolean`, `INTEGER -> Integer`, `SMALLINT -> Short`, `BIGINT -> Long`, `BYTEA -> byte[]`, `VARCHAR/TEXT/CHAR -> String`, `JSONB -> JsonNode` o DTO tipado.

Todos los instantes se guardan en UTC como `TIMESTAMPTZ`; la fecha de negocio se deriva con la zona horaria del negocio. Importes PEN `NUMERIC(14,2)`, costo unitario `NUMERIC(14,6)`, cantidad fraccionable `NUMERIC(14,3)`, unidades discretas `INTEGER`, factor de conversión `NUMERIC(18,9)`. No usar `REAL`/`DOUBLE PRECISION` para dinero/costos/cantidades.

`UUID` se genera en aplicación; `created_at` usa `now()` como default. Estados son `VARCHAR` con validación de dominio y `CHECK` solo para valores estables. Las referencias a tablas tenant-owned usan FK compuesta `(tenant_id, referenced_id) -> referenced(tenant_id,id)` y cada tabla tenant-owned declara `UNIQUE(tenant_id,id)`. Este patrón impide que una fila del tenant A apunte a una fila del tenant B.

### Perfiles de columnas comunes

Los siguientes perfiles expanden exactamente los campos indicados; cada tabla declara cuál aplica. No se repiten sus descripciones en cada fila.

| Perfil | Columnas |
|---|---|
| `GLOBAL` | `id UUID NOT NULL PK`; no `tenant_id`. |
| `TENANT` | `id UUID NOT NULL PK`; `tenant_id UUID NOT NULL FK -> negocios(id)`; `UNIQUE(tenant_id,id)`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `created_by UUID NULL FK -> usuarios(id)` cuando se registra actor. |
| `TENANT_MUTABLE` | `TENANT` + `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()` y `updated_by UUID NULL FK -> usuarios(id)`. |
| `TENANT_EVENT` | `TENANT` con `created_at` reemplazado por `occurred_at TIMESTAMPTZ NOT NULL`; solo inserción. Actor puede ser `NULL` para eventos automáticos con `origen` explícito. |
| `USER_EVENT` | `id UUID NOT NULL PK`; `user_id UUID NOT NULL FK -> usuarios(id)`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`; no tenant si todavía no existe negocio. |
| `PLATFORM` | `id UUID NOT NULL PK`; timestamps UTC según corresponda; sin `tenant_id`; acceso restringido a plataforma. |

`created_by`/`updated_by` se incluyen solo donde la operación tiene actor humano o de sistema y siempre referencian a un usuario válido cuando no son `NULL`. Para relaciones entre usuario y tenant se usa FK compuesta cuando el usuario debe ser miembro del negocio; el principal autenticado sigue siendo autoridad del tenant.

### Índices comunes y política de borrado

- Tablas `TENANT*`: índices que inician por `tenant_id` para fecha/estado/recurso en rutas de consulta; `UNIQUE(tenant_id,id)`; unicidad de negocio incluye `tenant_id`.
- FK tenant-owned a tenant-owned: FK compuesta y `ON DELETE RESTRICT`; no cascade destructivo para historial.
- Ledger, snapshots, operaciones, cobros, devoluciones, cierres, autorizaciones consumidas, auditoría e idempotencia son de solo inserción o se corrigen por nuevos eventos. `UPDATE/DELETE` se prohíbe en el repositorio de escritura normal.
- Catálogos se desactivan con `activo=false`; no soft delete de operaciones. Metadatos de archivos pueden marcar `PENDIENTE_BORRADO` y registrar resultado de borrado conforme a la retención aprobada.
- Checks monetarios no negativos donde aplique; cantidades de detalle positivas; delta de ledger distinto de cero; signos y tipo de movimiento deben ser coherentes. Saldos disponibles y deudas son proyecciones reconciliables, nunca una fuente histórica independiente.
- Se propone RLS desactivado en V1. No considerar activarlo parcialmente; ver T-01.

## 1. Identidad, negocio y sesiones

Campos listados incluyen los perfiles comunes indicados. `NULL`/default se declara por campo para todo campo específico.

En las listas compactas, cada nombre de columna va seguido de su tipo PostgreSQL/Java implícito según el mapeo inicial y de su nulabilidad/default; si no aparece `NULL` ni `DEFAULT`, es `NOT NULL` sin valor predeterminado. El texto posterior describe propósito, referencias y restricciones. Los perfiles comunes también declaran nulabilidad, default y propósito de cada columna heredada.

### `usuarios` (`GLOBAL`)

| Campo | Tipo PostgreSQL / Java | Null / default | Descripción |
|---|---|---|---|
| `nombres`, `apellidos` | `VARCHAR(120)` / String | NOT NULL | Nombre mostrado del propietario. |
| `dni` | `VARCHAR(20)` / String | NULL | Documento manual; no asumir unicidad hasta decisión legal/negocio. |
| `email` | `VARCHAR(320)` / String | NOT NULL | Dirección de contacto. |
| `email_normalized` | `VARCHAR(320)` / String | NOT NULL | Email normalizado para login. |
| `celular` | `VARCHAR(30)` / String | NULL | Teléfono opcional salvo verificación requerida por flujo aprobado. |
| `password_hash` | `VARCHAR(255)` / String | NOT NULL | Hash lento de contraseña; nunca texto plano. |
| `estado` | `VARCHAR(24)` / String | NOT NULL DEFAULT `PENDIENTE_VERIFICACION` | `PENDIENTE_VERIFICACION`, `ACTIVO`, `BLOQUEADO`, `ELIMINACION_PENDIENTE`, `DESACTIVADO`. |
| `email_verificado_at`, `celular_verificado_at` | `TIMESTAMPTZ` / Instant | NULL | Verificación de cada canal. |
| `created_at`, `updated_at` | `TIMESTAMPTZ` / Instant | NOT NULL DEFAULT `now()` | Auditoría técnica. |

La fila de `configuracion_2fa` es una por usuario y mantiene la habilitación OTP por email; no se guarda un secreto TOTP para el canal aprobado.

Constraints: PK `id`; `UNIQUE(email_normalized)` global; checks de estado. Índices para email y estado. Cambio de email auditado. Usuario no se borra físicamente mientras haya operación o auditoría asociada.

### `negocios` (`GLOBAL`; representa el tenant)

| Campo | Tipo PostgreSQL / Java | Null / default | Descripción |
|---|---|---|---|
| `propietario_usuario_id` | `UUID` / UUID | NOT NULL | Usuario propietario V1. |
| `nombre_comercial` | `VARCHAR(160)` / String | NOT NULL | Nombre de negocio. |
| `logo_file_id` | `UUID` / UUID | NULL | FK compuesta lógica al activo privado `archivos(tenant_id,id)` usando `negocios.id` como tenant; confirmar bootstrap/ciclo FK. |
| `color_principal` | `CHAR(7)` / String | NULL | Preferencia de presentación hexadecimal si se configura. |
| `estado` | `VARCHAR(32)` / String | NOT NULL DEFAULT `ACTIVO` | `ACTIVO`, `PAUSADO`, `ELIMINACION_PENDIENTE`, `SUSPENDIDO`. |
| `zona_horaria` | `VARCHAR(64)` / String | NOT NULL DEFAULT `America/Lima` | Zona IANA usada para fecha local, cierres y cuota IA. |
| `moneda` | `CHAR(3)` / String | NOT NULL DEFAULT `PEN` | V1 fija `PEN`; `CHECK(moneda='PEN')`. |
| `version` | `BIGINT` / Long | NOT NULL DEFAULT `0` | Control optimista de cambios de perfil. |
| `created_at`, `updated_at` | `TIMESTAMPTZ` / Instant | NOT NULL DEFAULT `now()` | Auditoría técnica. |

Constraints: PK `id`; FK `propietario_usuario_id -> usuarios(id)`; `UNIQUE(id,propietario_usuario_id)` y, por decisión aprobada de un negocio por cuenta, `UNIQUE(propietario_usuario_id)` (añadida por la migración V2 sin reescribir V1). El negocio/tenant se crea junto con su membresía de propietario en una transacción. Índices por estado. No se elimina físicamente mientras existan movimientos.

### `miembros_negocio` (`TENANT`)

Campos específicos: `usuario_id UUID NOT NULL`; `rol VARCHAR(24) NOT NULL DEFAULT 'PROPIETARIO'`; `estado VARCHAR(20) NOT NULL DEFAULT 'ACTIVO'`. FK `usuario_id -> usuarios(id)` y `tenant_id -> negocios(id)`; para V1 solo existe rol `PROPIETARIO`. `UNIQUE(tenant_id,usuario_id)`, índice `(tenant_id,estado)`. No se activa administración multiusuario por esta tabla.

### `configuraciones_negocio` (`TENANT_MUTABLE`)

Campos: `clave VARCHAR(100) NOT NULL`; `valor_json JSONB NOT NULL`. `UNIQUE(tenant_id,clave)`; `valor_json` validado según clave en dominio; índice `(tenant_id,clave)`. Java: `JsonNode`/DTO tipado.

### `verificaciones_cuenta` (`USER_EVENT`)

Campos: `proposito VARCHAR(20) NOT NULL` (`EMAIL_VERIFY`, `LOGIN_2FA`, `ENROLL_2FA`, `DISABLE_2FA`); `canal VARCHAR(12) NOT NULL` (`EMAIL`); `destino_hash BYTEA NOT NULL`; `codigo_hash VARCHAR(100) NOT NULL` / String (hash BCrypt); `expira_at TIMESTAMPTZ NOT NULL`; `usado_at TIMESTAMPTZ NULL`; `intentos SMALLINT NOT NULL DEFAULT 0`; `estado VARCHAR(16) NOT NULL DEFAULT 'PENDIENTE'`; `tenant_id UUID NULL`; `session_to_revoke_id UUID NULL`; `device_label VARCHAR(120) NULL`. Índices `(user_id,proposito,created_at)` y expiración; FK compuesta `(tenant_id,user_id)` a membresía cuando existe tenant; FK compuesta `(tenant_id,session_to_revoke_id)` a sesión. Check `0<=intentos<=5`. OTP expira en 5 minutos; máximo 5 solicitudes totales por usuario/canal en 15 minutos y cooldown de 60 segundos en reenvíos del mismo propósito. Emitir un challenge invalida el anterior pendiente del mismo propósito. Append-only de creación; uso/revocación se registra en auditoría, no guardar código claro. Si falla el envío, permanece pendiente en outbox y se puede reintentar dentro del límite. V1 envía solo por email SMTP. El challenge de login conserva temporalmente la sesión seleccionada para revocación y etiqueta del dispositivo hasta que el OTP se valide.

### `sesiones_usuario` (`TENANT`)

Campos: `usuario_id UUID NOT NULL`; `dispositivo_id UUID NOT NULL`; `token_hash BYTEA NOT NULL`; `device_label VARCHAR(120) NOT NULL`; `creada_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `ultima_actividad_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `expira_at TIMESTAMPTZ NOT NULL` (vencimiento absoluto a 30 días); `revocada_at TIMESTAMPTZ NULL`; `motivo_revocacion VARCHAR(32) NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA'`. Expira también tras 7 días sin actividad, calculado desde `ultima_actividad_at`. FK tenant/usuario y FK compuesta `(tenant_id,dispositivo_id)`; nunca almacenar cookie/token en claro. Índice parcial por `(tenant_id,usuario_id,expira_at)` para sesión vigente; `UNIQUE(token_hash)` y `UNIQUE(tenant_id,id)`. En login, máximo dos sesiones activas por usuario/tenant; una revocación por elección del usuario y creación nueva se confirman atómicamente.

### `dispositivos` (`TENANT_MUTABLE`)

Campos: `usuario_id UUID NOT NULL`; `identificador_hash BYTEA NOT NULL`; `tipo VARCHAR(24) NOT NULL DEFAULT 'WEB_SESSION'`; `nombre VARCHAR(120) NULL`; `ubicacion_aproximada VARCHAR(120) NULL`; `confiable_hasta TIMESTAMPTZ NULL`; `ultimo_acceso_at TIMESTAMPTZ NULL`; `revocado_at TIMESTAMPTZ NULL`. FK compuesta al miembro `(tenant_id,usuario_id)`; `UNIQUE(tenant_id,usuario_id,identificador_hash)`. Etapa 3 crea un registro por sesión emitida y deriva el hash desde un secreto aleatorio; no identifica/reconoce hardware ni guarda fingerprint.

### `configuracion_2fa` (`USER_EVENT`, una fila vigente por usuario)

Campos: `habilitado BOOLEAN NOT NULL DEFAULT false`; `canal VARCHAR(16) NULL`; `secreto_cifrado BYTEA NULL`; `habilitado_at TIMESTAMPTZ NULL`; `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()`. `UNIQUE(user_id)`; si canal `EMAIL`, no requiere secreto TOTP. Secreto solo cifrado; nunca retornado por API.

### `codigos_recuperacion_2fa` (`USER_EVENT`)

Campos: `codigo_hash BYTEA NOT NULL`; `usado_at TIMESTAMPTZ NULL`; `revocado_at TIMESTAMPTZ NULL`. `UNIQUE(user_id,codigo_hash)`; solo inserción, salvo marca de consumo auditada; un solo uso.

### `tokens_restauracion_password` (`USER_EVENT`)

Tabla aprobada durante Etapa 3 para persistir restablecimientos sin guardar el token en claro. Campos: `token_hash BYTEA NOT NULL`; `creado_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `expira_at TIMESTAMPTZ NOT NULL`; `usado_at TIMESTAMPTZ NULL`; `revocado_at TIMESTAMPTZ NULL`; `correlation_id UUID NOT NULL`. FK a `usuarios`; `UNIQUE(token_hash)`; `CHECK(expira_at>creado_at)`; índice `(user_id,expira_at)` para tokens vigentes. TTL fijo de 15 minutos; solo un uso. El reset exitoso invalida las sesiones activas del usuario en la misma transacción.

### `outbox_notificaciones` (`USER_EVENT`)

Tabla aprobada durante Etapa 3 para entrega posterior al commit sin almacenar OTP/token en claro. Campos: `tipo VARCHAR(24) NOT NULL`; `payload_cifrado BYTEA NOT NULL`; `nonce BYTEA NOT NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'PENDIENTE'`; `intentos SMALLINT NOT NULL DEFAULT 0`; `proximo_intento_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `expira_at TIMESTAMPTZ NOT NULL`; `enviado_at TIMESTAMPTZ NULL`; `codigo_error VARCHAR(80) NULL`; `correlation_id UUID NOT NULL`. FK compuesta `(tenant_id,user_id)` a membresía; índice parcial por `(estado,proximo_intento_at)` para pendientes; check `intentos BETWEEN 0 AND 5`. Cifrado AES-256-GCM; clave Base64 de 32 bytes de `OUTBOX_ENCRYPTION_KEY`; cinco intentos totales con backoff exponencial y no reintentar después de `expira_at`. Al enviar o expirar se elimina el ciphertext; logs solo contienen código de error sanitizado/correlation ID.

### `intentos_acceso` (`PLATFORM`)

Campos: `identificador_hash BYTEA NOT NULL`; `usuario_id UUID NULL`; `ocurrido_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `resultado VARCHAR(20) NOT NULL`; `ip_hash BYTEA NULL`; `dispositivo_hash BYTEA NULL`. FK usuario si se resolvió; índices `(identificador_hash,ocurrido_at)` y `(usuario_id,ocurrido_at)`. Append-only, no almacenar contraseña/IP sin protección. `REGISTER_ATTEMPT` representa solicitudes de registro; la política aprobada limita cinco por email normalizado y veinte por IP en 15 minutos, usando hashes SHA-256 y bloqueos advisory PostgreSQL.

### Registros adicionales de identidad de Etapa 3

- `registros_auditoria_identidad` (`PLATFORM`/tenant opcional): `id UUID PK`; `tenant_id UUID NULL`; `user_id UUID NULL`; `accion VARCHAR(80) NOT NULL`; `resultado VARCHAR(24) NOT NULL`; `occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `correlation_id UUID NOT NULL`; `datos_antes JSONB NULL`; `datos_despues JSONB NULL`; `motivo VARCHAR(200) NULL`. FK compuesta `(tenant_id,user_id)` a membresía cuando ambos están presentes; append-only; índices por tenant/fecha. No incluye credenciales, OTP, tokens ni payloads.
- `claves_idempotencia_registro` (`PLATFORM`): `id UUID PK`; `scope_hash BYTEA NOT NULL`; `key_hash BYTEA NOT NULL`; `payload_hash BYTEA NOT NULL` (verificador BCrypt de huella canónica, no contraseña recuperable); `response_json JSONB NULL`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `expires_at TIMESTAMPTZ NOT NULL`. `UNIQUE(scope_hash,key_hash)`. Scope de registro: email normalizado hash + método/ruta implícitos; clave se guarda como hash. Se conserva tombstone y se limpia el resultado después de 30 días; no se repite el alta.
- `claves_idempotencia_negocio` (`TENANT`): `id UUID PK`; `tenant_id UUID NOT NULL`; `usuario_id UUID NOT NULL`; `metodo VARCHAR(8) NOT NULL`; `ruta VARCHAR(200) NOT NULL`; `key_hash BYTEA NOT NULL`; `payload_hash BYTEA NOT NULL`; `response_status SMALLINT NULL`; `response_json JSONB NULL`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `expires_at TIMESTAMPTZ NOT NULL`. FK compuesta `(tenant_id,usuario_id)` a membresía; `UNIQUE(tenant_id,usuario_id,metodo,ruta,key_hash)`; `CHECK(expires_at>created_at)`; status y respuesta se conservan ambos nulos o ambos presentes. Las claves reejecutables se hashean; la respuesta se retiene 30 días y luego se limpia conservando tombstone; igual payload reproduce respuesta original, payload distinto da conflicto y el resultado vencido no se ejecuta de nuevo.

El corte implementado mapea `usuarios`, `negocios` y `configuracion_2fa` con entidades/repositorios JPA. La versión de `negocios` usa `@Version` y se bloquea con `PESSIMISTIC_WRITE` para cambios de perfil y ciclo de vida. `JdbcClient` se mantiene para operaciones transaccionales explícitas en autenticación/sesiones/desafíos, límites de intentos, outbox, auditoría e idempotencia; ambos participan en la transacción PostgreSQL.

### Consulta de DNI durante registro

No se agrega almacenamiento adicional ni una segunda copia del DNI: el registro usa los nombres/apellidos revisados por el usuario y conserva el comportamiento actual del campo `usuarios.dni` como campo manual opcional. `POST /api/v1/auth/dni/lookup` es una consulta pública de solo lectura. La combinación IP+DNI tiene un límite de 10 solicitudes por 15 minutos.

El proveedor elegido es Factiliza. Factiliza obtiene datos desde fuentes públicas y no se implementa ni describe como acceso directo a RENIEC. El backend realiza `GET https://api.factiliza.com/v1/dni/info/{dni}` con `Authorization: Bearer <token>`. El plan gratuito anunciado ofrece 100 consultas al mes y puede cambiar; se documenta como condición externa revisable.

`dni.lookup.base-url=${DNI_LOOKUP_BASE_URL:https://api.factiliza.com}` y `dni.lookup.api-key=${DNI_LOOKUP_API_KEY:}` se configuran exclusivamente en el entorno. Sin token el adaptador deshabilita la consulta. El token no se recibe desde Angular, no se guarda en el repositorio ni se registra en logs. La respuesta personal completa no se registra y el DNI no se usa para autenticación o contraseña.

### `solicitudes_eliminacion_cuenta` (`TENANT`)

Campos: `solicitada_por UUID NOT NULL`; `solicitada_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `programada_para TIMESTAMPTZ NOT NULL`; `cancelada_at TIMESTAMPTZ NULL`; `ejecutada_at TIMESTAMPTZ NULL`; `verificacion_email_at TIMESTAMPTZ NULL`; `estado VARCHAR(24) NOT NULL`. FK tenant/usuario; `UNIQUE(tenant_id)` para solicitud vigente mediante índice parcial. Retención de 30 días aprobada en Documento Maestro; reglas legales de anonimización requieren decisión.

## 2. Unidades, ingredientes, inventario y compras

### `unidades_medida` (`GLOBAL`)

Campos: `codigo VARCHAR(24) NOT NULL`; `nombre VARCHAR(80) NOT NULL`; `dimension VARCHAR(24) NOT NULL`; `es_discreta BOOLEAN NOT NULL`; `precision SMALLINT NOT NULL`; `activa BOOLEAN NOT NULL DEFAULT true`. `UNIQUE(codigo)`; checks `precision BETWEEN 0 AND 9`; catálogo global V1 limitado a `g`, `kg`, `ml`, `l` y `unidad`.

### `conversiones_unidad` (`GLOBAL`)

Campos: `unidad_origen_id UUID NOT NULL`; `unidad_destino_id UUID NOT NULL`; `factor NUMERIC(18,9) NOT NULL`; `dimension VARCHAR(24) NOT NULL`; `activa BOOLEAN NOT NULL DEFAULT true`. FKs a unidades; `CHECK(factor>0)`; `CHECK(origen<>destino)`; `UNIQUE(unidad_origen_id,unidad_destino_id)`. El catálogo V1 contiene exactamente `g`, `kg`, `ml`, `l` y `unidad`, con conversiones `g↔kg` y `ml↔l`. No convertir dimensiones incompatibles ni inferir densidades. El resultado de conversión se redondea a 3 decimales con `HALF_UP`; el costo unitario base se calcula a 6 decimales con `HALF_UP`.

### `categorias_ingredientes` (`TENANT_MUTABLE`)

Campos: `nombre VARCHAR(100) NOT NULL`; `nombre_normalizado VARCHAR(100) NOT NULL`; `activa BOOLEAN NOT NULL DEFAULT true`; `version BIGINT NOT NULL DEFAULT 0`; timestamps de creación/actualización. `UNIQUE(tenant_id,nombre_normalizado)`; índice `(tenant_id,activa,nombre_normalizado)`. Mutaciones protegidas por versión y auditadas.

### `ingredientes` (`TENANT_MUTABLE`)

Campos: `categoria_id UUID NULL`; `nombre VARCHAR(160) NOT NULL`; `nombre_normalizado VARCHAR(160) NOT NULL`; `unidad_inventario_id UUID NOT NULL`; `stock_minimo NUMERIC(14,3) NOT NULL DEFAULT 0`; `activo BOOLEAN NOT NULL DEFAULT true`; `version BIGINT NOT NULL DEFAULT 0`; timestamps de creación/actualización. FK compuesta a categoría y FK global a unidad; `CHECK(stock_minimo>=0)`; índices por tenant/categoría/activo. No hay restricción única por nombre: una coincidencia normalizada exige `confirmPossibleDuplicate` explícito en el request; los duplicados confirmados se conservan como ingredientes distintos.

### `lotes_ingredientes` (`TENANT`)

Campos: `ingrediente_id UUID NOT NULL`; `compra_detalle_id UUID NULL`; `tipo_origen VARCHAR(24) NOT NULL` (`INICIAL`, `COMPRA`, `AJUSTE`, `CORRECCION`); `fecha_ingreso TIMESTAMPTZ NOT NULL`; `cantidad_inicial NUMERIC(14,3) NOT NULL`; `costo_unitario NUMERIC(14,6) NULL`; `costo_desconocido BOOLEAN NOT NULL DEFAULT false`; `referencia VARCHAR(160) NULL`; `unidad_compra_id UUID NULL`; `cantidad_compra NUMERIC(14,3) NULL`. FK compuesta a ingrediente y detalle de compra, FK global a unidad; checks de cantidad, costo conocido/desconocido y unidad/cantidad originales; índice FIFO `(tenant_id,ingrediente_id,fecha_ingreso,id)`. El costo NULL nunca se interpreta como cero.

### `movimientos_ingredientes` (`TENANT_EVENT`)

Campos: `ingrediente_id UUID NOT NULL`; `lote_id UUID NOT NULL`; `tipo VARCHAR(28) NOT NULL`; `cantidad_delta NUMERIC(14,3) NOT NULL`; `unidad_id UUID NOT NULL`; `costo_unitario_snapshot NUMERIC(14,6) NULL`; `referencia_tipo VARCHAR(32) NOT NULL`; `referencia_id UUID NOT NULL`; `motivo VARCHAR(500) NULL`; `origen VARCHAR(20) NOT NULL`; `correlation_id UUID NULL`. FKs compuestas a ingrediente/lote y global a unidad; `CHECK(cantidad_delta<>0)`; índices `(tenant_id,ingrediente_id,occurred_at,id)`, `(tenant_id,lote_id,occurred_at,id)`, `(tenant_id,referencia_tipo,referencia_id)`. Append-only; debe existir exactamente una referencia de origen comprobable. Tipos incluyen `APERTURA`, `COMPRA`, `CONSUMO`, `AJUSTE_POSITIVO`, `AJUSTE_NEGATIVO`, `CORRECCION_COMPRA`, `REVERSA_CONSUMO`.

### `inventarios_iniciales` (`TENANT_EVENT`)

Campos: `ingrediente_id UUID NOT NULL`; `lote_id UUID NOT NULL`; `cantidad NUMERIC(14,3) NOT NULL`; `unidad_id UUID NOT NULL`; `fecha_corte TIMESTAMPTZ NOT NULL`; `movimiento_id UUID NOT NULL`. FKs compuestas/globales; `CHECK(cantidad>0)`; `UNIQUE(tenant_id,ingrediente_id,fecha_corte)`; `UNIQUE(tenant_id,movimiento_id)`. Append-only; genera un lote `INICIAL` y un movimiento.

### `ajustes_inventario` (`TENANT_EVENT`)

Campos: `ingrediente_id UUID NOT NULL`; `lote_id UUID NOT NULL`; `cantidad_delta NUMERIC(14,3) NOT NULL`; `unidad_id UUID NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `movimiento_id UUID NOT NULL`; `creado_por UUID NOT NULL`. FK tenant/global; `CHECK(delta<>0)`; `UNIQUE(tenant_id,movimiento_id)`. Append-only. Un ajuste positivo crea un lote de origen `AJUSTE`; un ajuste negativo se distribuye en movimientos FIFO entre lotes elegibles, excluyendo cantidades reservadas. La solicitud conserva un solo delta y motivo; cada lote afectado queda ligado a su movimiento.

### `compras` (`TENANT_EVENT` con correcciones de solo inserción)

Campos: `numero VARCHAR(32) NOT NULL`; `fecha_compra TIMESTAMPTZ NOT NULL`; `proveedor_nombre_snapshot VARCHAR(160) NULL`; `subtotal NUMERIC(14,2) NOT NULL`; `total NUMERIC(14,2) NOT NULL`; `estado VARCHAR(20) NOT NULL DEFAULT 'REGISTRADA'`; `observacion VARCHAR(500) NULL`; `moneda CHAR(3) NOT NULL DEFAULT 'PEN'`; `pagada_at TIMESTAMPTZ NOT NULL`; `metodo_pago VARCHAR(16) NOT NULL` (`EFECTIVO` o `YAPE`); `referencia_pago VARCHAR(120) NULL`; `creado_por UUID NOT NULL`. `UNIQUE(tenant_id,numero)`; `CHECK(subtotal>0 AND total=subtotal)`, estado `REGISTRADA`, moneda PEN. Se registra pagada en un único método; no hay descuentos, deuda a proveedor ni abonos en compras V1. La compra y sus detalles son inmutables; correcciones quedan en eventos relacionados.

### `compras_detalle` (`TENANT`)

Campos: `compra_id UUID NOT NULL`; `ingrediente_id UUID NOT NULL`; `cantidad NUMERIC(14,3) NOT NULL`; `unidad_compra_id UUID NOT NULL`; `cantidad_base NUMERIC(14,3) NOT NULL`; `unidad_base_id UUID NOT NULL`; `precio_unitario NUMERIC(14,6) NOT NULL`; `precio_total NUMERIC(14,2) NOT NULL`; `costo_unitario_base NUMERIC(14,6) NOT NULL`; `lote_id UUID NOT NULL`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`. FKs compuestas a compra/ingrediente/lote; globales a unidades; `UNIQUE(tenant_id,lote_id)`; checks de cantidades/precios. Append-only; cada línea crea exactamente un lote y conserva la cantidad, unidad y precio históricos.

### `historial_precios_compra` (`TENANT_EVENT`)

Campos: `ingrediente_id UUID NOT NULL`; `compra_detalle_id UUID NOT NULL`; `precio_unitario NUMERIC(14,6) NOT NULL`; `unidad_id UUID NOT NULL`; `fecha_vigencia TIMESTAMPTZ NOT NULL`. FKs; `CHECK(precio_unitario>=0)`; índice `(tenant_id,ingrediente_id,fecha_vigencia DESC)`. Append-only.

### `correcciones_compras` (`TENANT_EVENT`)

Campos: `compra_id UUID NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `before_json JSONB NOT NULL`; `after_json JSONB NOT NULL`; `solicitada_por UUID NOT NULL`; `correlation_id UUID NOT NULL`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`. FKs compuestas a compra y actor; `UNIQUE(tenant_id,correlation_id)`; solo inserción. Cada corrección aplica solo deltas de cantidad en la unidad original de la línea. El movimiento referencia la corrección; una reducción no puede superar el stock físico restante menos las reservas. No se modifica costo histórico consumido ni se representan reembolsos financieros del proveedor.

### Reservas de insumos: capacidad interna agregada para Etapa 4

### `reservas_insumos` (`TENANT`)

Campos: `operacion_tipo VARCHAR(24) NOT NULL` (Etapa 4 solo acepta `PRODUCCION`); `operacion_id UUID NOT NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA'`; `liberada_at TIMESTAMPTZ NULL`; `consumida_at TIMESTAMPTZ NULL`; `version BIGINT NOT NULL DEFAULT 0`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`. `UNIQUE(tenant_id,operacion_tipo,operacion_id)`; checks de tipo y transición/fechas; índice parcial `(tenant_id,estado) WHERE estado='ACTIVA'`. No hay FK a la futura tabla de producción en Etapa 4; se añadirá cuando esa tabla sea aprobada e implementada.

### `reservas_insumos_detalle` (`TENANT`)

Campos: `reserva_id UUID NOT NULL`; `ingrediente_id UUID NOT NULL`; `lote_id UUID NOT NULL`; `cantidad_reservada NUMERIC(14,3) NOT NULL`; `unidad_id UUID NOT NULL`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`. FK tenant a reserva, ingrediente y lote; `CHECK(cantidad_reservada>0)`; `UNIQUE(tenant_id,reserva_id,lote_id,ingrediente_id)`. No se editan cantidades: la historia se deriva de eventos.

### `eventos_reserva_insumos` (`TENANT_EVENT`)

Campos: `reserva_id UUID NOT NULL`; `reserva_detalle_id UUID NOT NULL`; `tipo VARCHAR(16) NOT NULL` (`RESERVAR`, `CONSUMIR`, `LIBERAR`); `cantidad NUMERIC(14,3) NOT NULL`; `unidad_id UUID NOT NULL`; `motivo VARCHAR(500) NULL`; `ocurrido_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `creado_por UUID NOT NULL`. FKs tenant/global; `CHECK(cantidad>0)`; índice por reserva/detalle/fecha/ID. Solo inserción. La suma de eventos deriva la cantidad reservada pendiente; reservar/liberar no altera el ledger físico; consumir registra el movimiento negativo en el lote reservado y libera remanentes. La reversión de consumo agrega movimiento compensatorio al lote original. El API no expone operaciones de reserva en esta etapa.

### `registros_auditoria_negocio` (`TENANT_EVENT`)

Campos: `actor_id UUID NOT NULL`; `accion VARCHAR(80) NOT NULL`; `recurso_tipo VARCHAR(40) NOT NULL`; `recurso_id UUID NOT NULL`; `resultado VARCHAR(24) NOT NULL DEFAULT 'SUCCESS'`; `occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `correlation_id UUID NOT NULL`; `datos_antes JSONB NULL`; `datos_despues JSONB NULL`; `motivo VARCHAR(500) NULL`. FK compuesta actor/tenant; append-only; índices por tenant/fecha y recurso/fecha. Registra altas y cambios de categorías/ingredientes, inventario, compras, correcciones y reservas sin credenciales ni secretos.

## 3. Productos, recetas, moldes y producción

### `categorias_productos` (`TENANT_MUTABLE`)

Campos: `nombre VARCHAR(100) NOT NULL`; `nombre_normalizado VARCHAR(100) NOT NULL`; `activa BOOLEAN NOT NULL DEFAULT true`. `UNIQUE(tenant_id,nombre_normalizado)`.

### `productos` (`TENANT_MUTABLE`)

Campos: `categoria_id UUID NULL`; `nombre VARCHAR(160) NOT NULL`; `descripcion TEXT NULL`; `activo BOOLEAN NOT NULL DEFAULT true`; `foto_principal_id UUID NULL`. FK tenant a categoría y archivo; el producto se desactiva, no se borra con historial.

### `presentaciones` (`TENANT_MUTABLE`)

Campos: `producto_id UUID NOT NULL`; `nombre VARCHAR(100) NOT NULL`; `nombre_normalizado VARCHAR(100) NOT NULL`; `unidad_venta_id UUID NOT NULL`; `cantidad_unidad_base INTEGER NOT NULL`; `precio_venta NUMERIC(14,2) NOT NULL`; `activa BOOLEAN NOT NULL DEFAULT true`; `fraccionable BOOLEAN NOT NULL DEFAULT false`. FK tenant producto, global unidad; `UNIQUE(tenant_id,producto_id,nombre_normalizado)`; `CHECK(cantidad_unidad_base>0 AND precio_venta>=0)`. Cambios no afectan snapshots existentes.

### `recetas` (`TENANT_MUTABLE`)

Campos: `producto_id UUID NOT NULL`; `nombre VARCHAR(160) NOT NULL`; `rendimiento_referencia INTEGER NOT NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA'`; `version_actual INTEGER NOT NULL`. FK tenant producto; check rendimiento>0; índice por tenant/producto/estado. Identidad estable de receta; modificaciones generan versión.

### `recetas_versiones` (`TENANT`)

Campos: `receta_id UUID NOT NULL`; `numero_version INTEGER NOT NULL`; `rendimiento INTEGER NOT NULL`; `notas TEXT NULL`; `creada_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `creada_por UUID NOT NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'VIGENTE'`. FK tenant receta y usuario; `UNIQUE(tenant_id,receta_id,numero_version)`; check version/rendimiento positivos. Inmutable después de usar en producción.

### `recetas_versiones_detalle` (`TENANT`)

Campos: `receta_version_id UUID NOT NULL`; `ingrediente_id UUID NOT NULL`; `cantidad NUMERIC(14,3) NOT NULL`; `unidad_id UUID NOT NULL`; `es_opcional BOOLEAN NOT NULL DEFAULT false`; `orden SMALLINT NOT NULL`. FK compuesta receta versión/ingrediente, global unidad; `UNIQUE(tenant_id,receta_version_id,orden)`; check cantidad>0; ingrediente opcional solo mediante decisión explícita del propietario.

### `recetas_presentaciones` (`TENANT_MUTABLE`)

Campos: `receta_id UUID NOT NULL`; `presentacion_id UUID NOT NULL`; `rendimiento_por_presentacion INTEGER NOT NULL`; `activa BOOLEAN NOT NULL DEFAULT true`. FK compuestas; `UNIQUE(tenant_id,receta_id,presentacion_id)`; check rendimiento>0.

### `moldes` (`TENANT_MUTABLE`)

Campos: `nombre VARCHAR(100) NOT NULL`; `capacidad INTEGER NOT NULL`; `unidad_capacidad_id UUID NOT NULL`; `cantidad_fisica INTEGER NOT NULL`; `activo BOOLEAN NOT NULL DEFAULT true`. FK global unidad; checks capacidad y cantidad física>0.

### `recetas_moldes` (`TENANT_MUTABLE`)

Campos: `receta_id UUID NOT NULL`; `molde_id UUID NOT NULL`; `capacidad_efectiva INTEGER NOT NULL`; `notas VARCHAR(500) NULL`. FKs compuestas; `UNIQUE(tenant_id,receta_id,molde_id)`; check capacidad>0.

### `producciones` (`TENANT`)

Campos: `numero VARCHAR(32) NOT NULL`; `receta_id UUID NOT NULL`; `receta_version_id UUID NOT NULL`; `pedido_especial_id UUID NULL`; `cantidad_solicitada INTEGER NOT NULL`; `cantidad_real INTEGER NULL`; `estado VARCHAR(20) NOT NULL`; `plan_snapshot JSONB NOT NULL`; `snapshot_hash BYTEA NOT NULL`; `costo_total NUMERIC(14,2) NULL`; `costo_completo BOOLEAN NOT NULL DEFAULT false`; `iniciada_at TIMESTAMPTZ NULL`; `finalizada_at TIMESTAMPTZ NULL`; `cancelada_at TIMESTAMPTZ NULL`; `creada_por UUID NOT NULL`; `version BIGINT NOT NULL DEFAULT 0`. FKs tenant a receta/versión/pedido; `UNIQUE(tenant_id,numero)` y `UNIQUE(tenant_id,pedido_especial_id)` cuando no NULL; check cantidades; índice `(tenant_id,estado,created_at)`. El snapshot contiene receta/version, cantidades, molde/tandas, costo, ingredientes/lotes y valores originales. Costo NULL si incompleto.

### `producciones_tandas` (`TENANT`)

Campos: `produccion_id UUID NOT NULL`; `molde_id UUID NOT NULL`; `numero_tanda INTEGER NOT NULL`; `cantidad_planificada INTEGER NOT NULL`; `cantidad_real INTEGER NULL`; `estado VARCHAR(16) NOT NULL`. FKs tenant; `UNIQUE(tenant_id,produccion_id,numero_tanda)`; checks positivos y cantidad simultánea dentro de moldes físicos.

### `producciones_consumos` (`TENANT_EVENT`)

Campos: `produccion_id UUID NOT NULL`; `ingrediente_id UUID NOT NULL`; `lote_ingrediente_id UUID NOT NULL`; `cantidad NUMERIC(14,3) NOT NULL`; `unidad_id UUID NOT NULL`; `costo_unitario_snapshot NUMERIC(14,6) NULL`; `costo_total_snapshot NUMERIC(14,2) NULL`; `movimiento_id UUID NOT NULL`; `costo_completo BOOLEAN NOT NULL`. FKs tenant/global; `UNIQUE(tenant_id,movimiento_id)`; `CHECK(cantidad>0)`. Append-only y corresponde exactamente a movimiento físico negativo.

### `producciones_ingredientes_snapshot` (`TENANT`)

Campos: `produccion_id UUID NOT NULL`; `ingrediente_id UUID NULL`; `nombre_snapshot VARCHAR(160) NOT NULL`; `cantidad_planificada NUMERIC(14,3) NOT NULL`; `cantidad_real NUMERIC(14,3) NULL`; `unidad_snapshot VARCHAR(80) NOT NULL`; `costo_snapshot NUMERIC(14,6) NULL`; `lote_id UUID NULL`; `costo_completo BOOLEAN NOT NULL`. FK tenant opcional a ingrediente/lote; líneas históricas inmutables aunque el catálogo cambie.

### `producciones_correcciones` (`TENANT_EVENT`)

Campos: `produccion_id UUID NOT NULL`; `tipo VARCHAR(24) NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `before_json JSONB NOT NULL`; `after_json JSONB NOT NULL`; `solicitada_por UUID NOT NULL`; `autorizada_por UUID NULL`; `correlation_id UUID NOT NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'APLICADA'`. FK tenant/producción/usuarios; índice por producción/fecha. Append-only; movimientos compensatorios vinculados al origen.

## 4. Producto terminado, pedidos especiales, ventas, pagos y devoluciones

### `lotes_productos` (`TENANT`)

Campos: `producto_id UUID NOT NULL`; `produccion_id UUID NOT NULL`; `fecha_produccion TIMESTAMPTZ NOT NULL`; `cantidad_inicial INTEGER NOT NULL`; `unidad_base_id UUID NOT NULL`; `costo_total NUMERIC(14,2) NULL`; `costo_unitario NUMERIC(14,6) NULL`; `costo_completo BOOLEAN NOT NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'DISPONIBLE'`. FKs tenant/global; `CHECK(cantidad_inicial>0)`; índice FIFO `(tenant_id,producto_id,fecha_produccion,id)`.

### `unidades_producto_lote` (`TENANT`)

Tabla adicional propuesta para impedir reconstruir tortas enteras a partir de porciones. Campos: `lote_producto_id UUID NOT NULL`; `codigo_unidad UUID NOT NULL`; `unidades_base_inicial INTEGER NOT NULL`; `unidades_base_disponibles INTEGER NOT NULL`; `estado VARCHAR(16) NOT NULL` (`INTACTA`, `PARCIAL`, `AGOTADA`); `version BIGINT NOT NULL DEFAULT 0`. FK tenant; `UNIQUE(tenant_id,codigo_unidad)`; check `0<=disponibles<=inicial`; una unidad completa vendida requiere una fila `INTACTA` con todo su saldo. Se crea para presentaciones fraccionables, no obliga a dividir productos discretos no fraccionables.

### `movimientos_productos` (`TENANT_EVENT`)

Campos: `producto_id UUID NOT NULL`; `presentacion_id UUID NULL`; `lote_producto_id UUID NOT NULL`; `unidad_producto_id UUID NULL`; `tipo VARCHAR(28) NOT NULL`; `cantidad_delta INTEGER NOT NULL`; `referencia_tipo VARCHAR(32) NOT NULL`; `referencia_id UUID NOT NULL`; `occurred_at TIMESTAMPTZ NOT NULL`; `motivo VARCHAR(500) NULL`; `correlation_id UUID NULL`. FKs tenant; `CHECK(cantidad_delta<>0)`; índices por producto/lote/referencia; append-only. Para presentación fraccionable, delta se expresa en unidad base y vincula origen físico.

### `productos_descartes` (`TENANT_EVENT`)

Campos: `lote_producto_id UUID NOT NULL`; `producto_id UUID NOT NULL`; `unidad_producto_id UUID NULL`; `cantidad INTEGER NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `apto BOOLEAN NOT NULL DEFAULT false`; `movimiento_id UUID NOT NULL`. FK tenant; check cantidad>0; `UNIQUE(tenant_id,movimiento_id)`; append-only. `apto` describe evaluación física, no autoriza reingreso automático.

### `clientes` (`TENANT_MUTABLE`)

Campos: `nombre_completo VARCHAR(160) NOT NULL`; `nombre_normalizado VARCHAR(160) NOT NULL`; `celular VARCHAR(30) NULL`; `celular_normalizado VARCHAR(30) NULL`; `direccion VARCHAR(500) NULL`; `registrado_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `activo BOOLEAN NOT NULL DEFAULT true`. Sin unique por nombre o celular; índice de búsqueda por tenant y nombre/celular normalizado; advertencia de posibles coincidencias, usuario decide duplicado.

### `pedidos_especiales` (`TENANT`)

Entidad adicional requerida por B-12/B-15. Campos: `numero VARCHAR(32) NOT NULL`; `cliente_id UUID NOT NULL`; `cliente_nombre_snapshot VARCHAR(160) NOT NULL`; `cliente_celular_snapshot VARCHAR(30) NULL`; `producto_id UUID NOT NULL`; `presentacion_id UUID NOT NULL`; `cantidad INTEGER NOT NULL`; `fecha_entrega_objetivo TIMESTAMPTZ NOT NULL`; `estado VARCHAR(24) NOT NULL`; `precio_unitario_snapshot NUMERIC(14,2) NOT NULL`; `descuento_snapshot NUMERIC(14,2) NOT NULL DEFAULT 0`; `total_snapshot NUMERIC(14,2) NOT NULL`; `cancelado_at TIMESTAMPTZ NULL`; `motivo_cancelacion VARCHAR(500) NULL`; `version BIGINT NOT NULL DEFAULT 0`. FKs tenant; `UNIQUE(tenant_id,numero)`; check cantidad>0/importes. Producción y venta se vinculan al pedido mediante sus respectivas FK `pedido_especial_id`, evitando FK cíclicas. Puede crearse sin ingredientes suficientes. Deuda de decisión: si el adelanto se registra como pago ligado a un pedido antes de venta, véase T-14.

### `cancelaciones_pedidos_especiales` (`TENANT_EVENT`)

Campos: `pedido_especial_id UUID NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `estado_produccion_snapshot VARCHAR(24) NOT NULL`; `decision_reembolso VARCHAR(16) NOT NULL`; `importe_reembolso NUMERIC(14,2) NOT NULL DEFAULT 0`; `metodo_reembolso VARCHAR(12) NULL`; `solicitada_por UUID NOT NULL`; `autorizada_por UUID NULL`; `reembolso_id UUID NULL`; `before_json JSONB NOT NULL`; `after_json JSONB NOT NULL`; `correlation_id UUID NOT NULL`. FKs compuestas tenant; `UNIQUE(tenant_id,correlation_id)`; `CHECK(importe_reembolso>=0)`; solo inserción. Antes de iniciar producción se registra el reembolso completo del adelanto. Después de iniciar, monto y medio requieren decisión explícita pendiente. El movimiento de inventario se vincula mediante la referencia de compensación, sin alterar eventos previos.

### `ventas` (`TENANT`)

Campos: `numero VARCHAR(32) NOT NULL`; `cliente_id UUID NOT NULL`; `cliente_nombre_snapshot VARCHAR(160) NOT NULL`; `cliente_celular_snapshot VARCHAR(30) NULL`; `fecha_hora TIMESTAMPTZ NOT NULL`; `estado VARCHAR(20) NOT NULL`; `subtotal NUMERIC(14,2) NOT NULL`; `descuento_total NUMERIC(14,2) NOT NULL DEFAULT 0`; `total NUMERIC(14,2) NOT NULL`; `total_pagado_cache NUMERIC(14,2) NOT NULL DEFAULT 0`; `saldo_cache NUMERIC(14,2) NOT NULL DEFAULT 0`; `pedido_especial_id UUID NULL`; `creada_por UUID NOT NULL`; `anulada_at TIMESTAMPTZ NULL`; `version BIGINT NOT NULL DEFAULT 0`. FK tenant a cliente/pedido; `UNIQUE(tenant_id,numero)` y `UNIQUE(tenant_id,pedido_especial_id)` cuando no NULL; índices por fecha, estado, cliente. Caches reconciliables a pagos, asignaciones y reembolsos. No se reescribe al devolver; eventos registran cambios; snapshots de cliente no cambian con el catálogo.

### `ventas_detalle` (`TENANT`)

Campos: `venta_id UUID NOT NULL`; `producto_id UUID NOT NULL`; `presentacion_id UUID NOT NULL`; `nombre_snapshot VARCHAR(160) NOT NULL`; `presentacion_snapshot VARCHAR(100) NOT NULL`; `unidad_base_snapshot VARCHAR(80) NOT NULL`; `cantidad INTEGER NOT NULL`; `precio_unitario_snapshot NUMERIC(14,2) NOT NULL`; `descuento_tipo VARCHAR(16) NOT NULL`; `descuento_valor NUMERIC(14,2) NOT NULL`; `descuento_importe NUMERIC(14,2) NOT NULL`; `descuento_general_asignado NUMERIC(14,2) NOT NULL DEFAULT 0`; `subtotal NUMERIC(14,2) NOT NULL`; `total_linea NUMERIC(14,2) NOT NULL`; `unidades_base INTEGER NOT NULL`; `es_pedido_entero BOOLEAN NOT NULL DEFAULT false`. FKs tenant; checks quantity>0/importes>=0/total line; índices por venta/producto.

### `ventas_detalle_lotes` (`TENANT`)

Campos: `venta_detalle_id UUID NOT NULL`; `lote_producto_id UUID NOT NULL`; `unidad_producto_id UUID NULL`; `cantidad_base INTEGER NOT NULL`; `costo_unitario_snapshot NUMERIC(14,6) NULL`; `costo_total_snapshot NUMERIC(14,2) NULL`; `costo_completo BOOLEAN NOT NULL`. FKs tenant; `CHECK(cantidad_base>0)`; índice por lote; solo inserción, salvo que una devolución compensatoria añade un registro relacionado. La venta entera exige una unidad intacta de un solo lote; las porciones pueden tomar lotes FIFO diferentes y conservan cada origen.

### `pagos` (`TENANT_EVENT`)

Campos: `cliente_id UUID NOT NULL`; `fecha_hora TIMESTAMPTZ NOT NULL`; `metodo VARCHAR(12) NOT NULL`; `importe NUMERIC(14,2) NOT NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'RECIBIDO'`; `referencia_externa VARCHAR(120) NULL`; `registrado_por UUID NOT NULL`; `correlation_id UUID NOT NULL`. FK tenant/usuario; `CHECK(metodo IN ('EFECTIVO','YAPE') AND importe>0)`; índice por tenant/cliente/fecha. Solo inserción; las correcciones usan registro separado. No conservar datos de tarjetas de pago.

### `asignaciones_pagos` (`TENANT_EVENT`)

Campos: `pago_id UUID NOT NULL`; `venta_id UUID NULL`; `pedido_especial_id UUID NULL`; `tipo VARCHAR(12) NOT NULL` (`ASIGNAR`, `REVERTIR`); `asignacion_original_id UUID NULL`; `importe NUMERIC(14,2) NOT NULL`; `motivo VARCHAR(500) NULL`. FKs tenant, incluida autorreferencia opcional; `CHECK ((venta_id IS NOT NULL) <> (pedido_especial_id IS NOT NULL))`; check importe>0; todas las filas son append-only. Una reversión apunta a la asignación original y reduce el saldo activo sin editarla. Las asignaciones activas no superan el pago; la suma asignada a venta/pedido no supera el saldo acordado, bajo bloqueo. Al entregar, se revierte asignación al pedido y se agrega asignación a venta sin duplicar el recibo original.

### `correcciones_pagos` (`TENANT_EVENT`)

Campos: `pago_id UUID NOT NULL`; `before_json JSONB NOT NULL`; `after_json JSONB NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `solicitada_por UUID NOT NULL`; `autorizada_por UUID NULL`; `correlation_id UUID NOT NULL`. FKs tenant; solo inserción; debe producir eventos compensatorios de asignación/reversión en vez de editar el pago.

### `reembolsos` (`TENANT_EVENT`)

Tabla añadida para representar reembolso monetario sin crédito. Campos: `devolucion_id UUID NULL`; `pedido_especial_id UUID NULL`; `metodo VARCHAR(12) NOT NULL`; `importe NUMERIC(14,2) NOT NULL`; `fecha_hora TIMESTAMPTZ NOT NULL`; `referencia_externa VARCHAR(120) NULL`; `registrado_por UUID NOT NULL`; `motivo VARCHAR(500) NOT NULL`. FK tenant a devolución o pedido; `CHECK ((devolucion_id IS NOT NULL) <> (pedido_especial_id IS NOT NULL))`; `CHECK(importe>0 AND metodo IN ('EFECTIVO','YAPE'))`; reembolso acumulado no puede exceder lo recibido y aún no reembolsado. Append-only. El método de reembolso requiere aprobación.

### `anulaciones_ventas` (`TENANT_EVENT`)

Campos: `venta_id UUID NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `estado_reversion VARCHAR(20) NOT NULL`; `devolucion_dinero_estado VARCHAR(20) NOT NULL`; `solicitada_por UUID NOT NULL`; `autorizada_por UUID NULL`; `correlation_id UUID NOT NULL`. FK tenant; `UNIQUE(tenant_id,venta_id)` para una anulación final; solo inserción. El inventario se revierte únicamente para unidades disponibles y verificadas.

### `devoluciones` (`TENANT_EVENT`)

Campos: `venta_id UUID NOT NULL`; `fecha_hora TIMESTAMPTZ NOT NULL`; `motivo VARCHAR(500) NOT NULL`; `tipo VARCHAR(12) NOT NULL`; `importe_calculado NUMERIC(14,2) NOT NULL`; `importe_dinero_devuelto NUMERIC(14,2) NOT NULL`; `estado VARCHAR(20) NOT NULL`; `creada_por UUID NOT NULL`; `autorizada_por UUID NULL`; `correlation_id UUID NOT NULL`. FK tenant; checks de no negatividad y límite de reembolso; solo inserción; no hay campo de crédito.

### `devoluciones_detalle` (`TENANT`)

Campos: `devolucion_id UUID NOT NULL`; `venta_detalle_id UUID NOT NULL`; `lote_producto_id UUID NOT NULL`; `unidad_producto_id UUID NULL`; `cantidad INTEGER NOT NULL`; `apto_reingreso BOOLEAN NOT NULL`; `importe_snapshot NUMERIC(14,2) NOT NULL`; `movimiento_producto_id UUID NULL`. FKs tenant; check de cantidad positiva; cantidad devuelta acumulada <= cantidad vendida; si es apto, movimiento debe apuntar al lote original. Solo inserción.

### Excluidos del esquema V1

`movimientos_saldos_favor` y `aplicaciones_saldos_favor` del modelo propuesto se excluyen por B-19. No hay `credito_generado` en devolución ni endpoint de aplicación de créditos. Se pueden reabrir en otra etapa con decisión explícita.

## 5. IA, auditoría, idempotencia, archivos, reportes y plataforma

### `conversaciones_ia` (`TENANT_MUTABLE`)

Campos: `usuario_id UUID NOT NULL`; `titulo VARCHAR(160) NULL`; `estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA'`; `eliminada_at TIMESTAMPTZ NULL`. FK tenant/usuario; índice tenant/usuario/updated_at. Eliminar conversación no elimina operaciones relacionadas.

### `mensajes_ia` (`TENANT_EVENT`)

Campos: `usuario_id UUID NOT NULL`; `conversacion_id UUID NULL`; `message_key UUID NOT NULL`; `rol VARCHAR(12) NOT NULL`; `contenido TEXT NOT NULL`; `modalidad VARCHAR(12) NOT NULL`; `estado VARCHAR(16) NOT NULL`; `proveedor VARCHAR(80) NULL`; `tokens_entrada INTEGER NULL`; `tokens_salida INTEGER NULL`; `contabiliza_interaccion BOOLEAN NOT NULL DEFAULT false`; `fecha_local_contabilizada DATE NULL`; `payload_redactado JSONB NULL`. FKs tenant/usuario/conversación; `UNIQUE(tenant_id,usuario_id,message_key)`; índice por conversación/fecha. Append-only; el mismo `message_key` cuenta una sola vez; contenido sujeto a retención y protección de datos.

### `memorias_ia` (`TENANT_MUTABLE`)

Campos: `usuario_id UUID NOT NULL`; `clave VARCHAR(100) NOT NULL`; `contenido TEXT NOT NULL`; `activa BOOLEAN NOT NULL DEFAULT true`. FK tenant/usuario; `UNIQUE(tenant_id,usuario_id,clave)`. Solo se guarda por solicitud del propietario; usuario puede consultar/editar/eliminar su memoria.

### `autorizaciones_ia` (`TENANT`)

Campos: `usuario_id UUID NOT NULL`; `accion VARCHAR(80) NOT NULL`; `recurso_tipo VARCHAR(40) NOT NULL`; `recurso_id UUID NOT NULL`; `payload_hash BYTEA NOT NULL`; `version_recurso BIGINT NULL`; `expira_at TIMESTAMPTZ NOT NULL`; `aprobada_at TIMESTAMPTZ NULL`; `usada_at TIMESTAMPTZ NULL`; `revocada_at TIMESTAMPTZ NULL`; `estado VARCHAR(16) NOT NULL`; `idempotency_record_id UUID NULL`. FKs tenant/usuario; check expira después de creada; índice parcial de autorizaciones pendientes; append-only salvo transición auditada a estado final. Al ejecutar se compara acción, recurso, tenant, usuario, hash, versión y estado actual.

### `ejecuciones_herramientas_ia` (`TENANT_EVENT`)

Campos: `usuario_id UUID NOT NULL`; `conversacion_id UUID NULL`; `herramienta VARCHAR(100) NOT NULL`; `idempotency_key VARCHAR(120) NOT NULL`; `payload_hash BYTEA NOT NULL`; `estado VARCHAR(20) NOT NULL`; `resultado_resumen JSONB NULL`; `error_codigo VARCHAR(80) NULL`; `iniciada_at TIMESTAMPTZ NOT NULL`; `finalizada_at TIMESTAMPTZ NULL`. FKs tenant; `UNIQUE(tenant_id,usuario_id,herramienta,idempotency_key)`; no incluir secretos ni payload sensible sin redacción.

### `consumo_ia_diario` (`TENANT_MUTABLE`, proyección)

Campos: `fecha_local DATE NOT NULL`; `interacciones INTEGER NOT NULL DEFAULT 0`; `tokens BIGINT NOT NULL DEFAULT 0`; `segundos_voz BIGINT NOT NULL DEFAULT 0`; `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()`. `UNIQUE(tenant_id,fecha_local)`; check interacciones 0..100; incrementar atómicamente bajo lock/UPSERT; el ledger de `mensajes_ia` es fuente reconciliable. El umbral 80 no bloquea solicitudes; la interacción 101 de IA devuelve 429.

### `tareas_ia` (`TENANT_MUTABLE`)

Campos: `usuario_id UUID NOT NULL`; `tipo VARCHAR(40) NOT NULL`; `estado VARCHAR(20) NOT NULL`; `contexto_json JSONB NOT NULL`; `proxima_accion VARCHAR(100) NULL`; `vence_at TIMESTAMPTZ NULL`. FK tenant/usuario; al reanudar consultar estado de dominio actual. JSON no es autoridad para stock/precio/permiso.

### `eventos_tareas_ia` (`TENANT_EVENT`)

Campos: `tarea_id UUID NOT NULL`; `tipo VARCHAR(30) NOT NULL`; `detalle_json JSONB NOT NULL`. FK tenant/tarea; append-only; no incluir secretos.

### `reportes_ia` (`TENANT_EVENT`)

Campos: `usuario_id UUID NOT NULL`; `mensaje_id UUID NULL`; `categoria VARCHAR(40) NOT NULL`; `descripcion TEXT NOT NULL`; `estado VARCHAR(20) NOT NULL DEFAULT 'RECIBIDO'`. FK tenant/usuario/mensaje; reporte no cambia reglas automáticamente.

### `notificaciones` (`TENANT_MUTABLE`)

Campos: `usuario_id UUID NOT NULL`; `tipo VARCHAR(40) NOT NULL`; `severidad VARCHAR(12) NOT NULL`; `titulo VARCHAR(160) NOT NULL`; `mensaje VARCHAR(1000) NOT NULL`; `leida_at TIMESTAMPTZ NULL`; `ocultada_at TIMESTAMPTZ NULL`. FK tenant/usuario; índice `(tenant_id,usuario_id,leida_at,created_at)`; notificaciones críticas no se borran físicamente.

### `preferencias_notificaciones` (`TENANT_MUTABLE`)

Campos: `usuario_id UUID NOT NULL`; `tipo VARCHAR(40) NOT NULL`; `habilitada BOOLEAN NOT NULL DEFAULT true`. FK tenant/usuario; `UNIQUE(tenant_id,usuario_id,tipo)`; preferencias no pueden desactivar alertas críticas de stock.

### `cierres_mensuales` (`TENANT`)

Campos: `anio SMALLINT NOT NULL`; `mes SMALLINT NOT NULL`; `periodo_inicio TIMESTAMPTZ NOT NULL`; `periodo_fin TIMESTAMPTZ NOT NULL`; `zona_horaria VARCHAR(64) NOT NULL`; `snapshot_json JSONB NOT NULL`; `snapshot_hash BYTEA NOT NULL`; `version_calculo VARCHAR(40) NOT NULL`; `watermark_operacion UUID NULL`; `cerrado_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `cerrado_por UUID NOT NULL`; `estado VARCHAR(12) NOT NULL DEFAULT 'CERRADO'`. FKs tenant/usuario; `UNIQUE(tenant_id,anio,mes)`; checks mes 1..12 y fin>inicio. Inmutable luego de commit. Correcciones posteriores en período siguiente, cierre no se recalcula.

### `auditoria_operaciones` (`TENANT_EVENT`)

Campos: `actor_id UUID NULL`; `accion VARCHAR(80) NOT NULL`; `entidad_tipo VARCHAR(50) NOT NULL`; `entidad_id UUID NOT NULL`; `before_json JSONB NULL`; `after_json JSONB NULL`; `motivo VARCHAR(500) NULL`; `origen VARCHAR(20) NOT NULL`; `correlation_id UUID NOT NULL`; `idempotency_key_hash BYTEA NULL`. FK tenant/actor; índices por recurso/fecha y actor/fecha; append-only y acceso restringido. Sanitizar secretos y datos sensibles.

### `auditoria_administrativa` (`PLATFORM`)

Campos: `administrador_id UUID NOT NULL`; `accion VARCHAR(80) NOT NULL`; `tenant_objetivo UUID NULL`; `motivo VARCHAR(500) NOT NULL`; `before_json JSONB NULL`; `after_json JSONB NULL`; `occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()`. FK administrador/tenant; append-only; no habilita al administrador acceso general a datos comerciales.

### `solicitudes_idempotencia` (`TENANT`)

Campos: `actor_id UUID NOT NULL`; `metodo VARCHAR(8) NOT NULL`; `ruta_canonica VARCHAR(240) NOT NULL`; `scope VARCHAR(120) NOT NULL`; `idempotency_key_hash BYTEA NOT NULL`; `payload_hash BYTEA NOT NULL`; `api_version VARCHAR(16) NOT NULL`; `estado VARCHAR(16) NOT NULL`; `http_status SMALLINT NULL`; `respuesta_json JSONB NULL`; `recurso_tipo VARCHAR(40) NULL`; `recurso_id UUID NULL`; `started_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `completed_at TIMESTAMPTZ NULL`; `respuesta_expira_at TIMESTAMPTZ NULL`; `tombstone_until TIMESTAMPTZ NULL`. `UNIQUE(tenant_id,actor_id,scope,idempotency_key_hash)`; FK tenant/actor; índice por estado/fecha. La clave cruda nunca se registra. Las filas `IN_PROGRESS` se reclaman atómicamente; proceso concurrente espera/recibe estado seguro. Política exacta de retención T-04.

### `archivos` (`TENANT`)

Entidad de metadatos propuesta (sin implementar almacenamiento). Campos: `subido_por UUID NOT NULL`; `object_key VARCHAR(512) NOT NULL`; `nombre_original VARCHAR(255) NOT NULL`; `mime_declarado VARCHAR(120) NULL`; `mime_detectado VARCHAR(120) NOT NULL`; `tamano_bytes BIGINT NOT NULL`; `sha256 BYTEA NOT NULL`; `categoria VARCHAR(24) NOT NULL`; `estado VARCHAR(20) NOT NULL`; `solicitud_borrado_at TIMESTAMPTZ NULL`; `borrado_at TIMESTAMPTZ NULL`. `UNIQUE(tenant_id,object_key)`; FK tenant/usuario; checks tamaño>0 y estado; índices tenant/categoría/estado y hash. El perfil agrega `created_at`. Descarga nunca usa URL pública; endpoint verifica tenant y emite respuesta autorizada. Límite/MIME/retención propuestos T-03.

### `registros_papelera` (`TENANT_EVENT`)

Campos: `entidad_tipo VARCHAR(40) NOT NULL`; `entidad_id UUID NOT NULL`; `snapshot_json JSONB NOT NULL`; `eliminado_por UUID NOT NULL`; `eliminado_at TIMESTAMPTZ NOT NULL`; `expira_at TIMESTAMPTZ NULL`; `restaurado_at TIMESTAMPTZ NULL`. Usar solo para catálogos recuperables sin referencias históricas; nunca finanzas/operaciones. Índice tenant/entidad; snapshot sin secretos.

### `administradores_plataforma` (`PLATFORM`)

Campos: `usuario_id UUID NOT NULL`; `estado VARCHAR(16) NOT NULL`; `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`; `UNIQUE(usuario_id)`; FK usuario; operaciones privilegiadas siempre auditadas.

### `incidentes_sistema` (`PLATFORM`)

Campos: `severidad VARCHAR(12) NOT NULL`; `estado VARCHAR(20) NOT NULL`; `resumen VARCHAR(1000) NOT NULL`; `iniciado_at TIMESTAMPTZ NOT NULL`; `resuelto_at TIMESTAMPTZ NULL`; `responsable_id UUID NULL`. Restringir acceso; no almacenar PII en resumen.

### `registros_errores` (`PLATFORM` o tenant opcional)

Campos: `tenant_id UUID NULL`; `componente VARCHAR(80) NOT NULL`; `severidad VARCHAR(12) NOT NULL`; `codigo VARCHAR(80) NOT NULL`; `mensaje_sanitizado VARCHAR(2000) NOT NULL`; `correlation_id UUID NOT NULL`; `occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()`. Índice fecha/severidad/correlation; excluir contraseñas, tokens, payloads secretos y datos personales no necesarios.

### `mantenimientos` (`PLATFORM`)

Campos: `tipo VARCHAR(32) NOT NULL`; `estado VARCHAR(20) NOT NULL`; `inicio_programado TIMESTAMPTZ NULL`; `fin_programado TIMESTAMPTZ NULL`; `iniciado_at TIMESTAMPTZ NULL`; `finalizado_at TIMESTAMPTZ NULL`; `mensaje VARCHAR(1000) NULL`. Consulta histórica permitida según estado de negocio; nuevas operaciones pueden bloquearse.

### `historial_mantenimientos` (`PLATFORM`)

Campos: `mantenimiento_id UUID NOT NULL`; `evento VARCHAR(40) NOT NULL`; `detalle VARCHAR(1000) NULL`; `occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()`. FK mantenimiento; append-only.

## 6. Restricciones e índices específicos

| Dominio | Restricciones obligatorias |
|---|---|
| Tenant | PK interna UUID; tabla tenant-owned incluye `tenant_id NOT NULL`; `UNIQUE(tenant_id,id)` y FK compuestas; nunca usar `tenant_id` del cuerpo API. |
| Inventario ingrediente | Saldo físico por lote = SUM(movimientos); reservado pendiente = SUM(eventos reserva menos consumo/liberación); disponible = físico - reservado; físico y disponible nunca negativos. |
| Compra/lote | Una línea crea exactamente un lote y un movimiento positivo; precio/unidades originales inmutables; corrección solo sobre remanente; consumo histórico inalterable. |
| Producción | Al confirmar se reserva bajo bloqueo; al iniciar se revalida reserva y receta/snapshot; completar consume lo reservado y crea lotes de producto; cancelar libera reserva; después de consumir, la corrección compensa solo unidades de producto aún disponibles. |
| Producto terminado | Saldo por lote = SUM(movimientos); devolución apta acredita únicamente lote original; descarte descuenta lote; la integridad de cada torta/unidad fraccionable se registra en `unidades_producto_lote`. |
| Venta | Total = subtotal - descuentos; líneas y cabecera concilian a 2 decimales; venta exige cliente; asignaciones a lote suman cantidad; lote(s) inmutables en snapshot. |
| Pago | Asignación total de pago <= pago recibido; suma aplicada a venta <= saldo; usar bloqueo/versionado de pago y venta; reembolso acumulado <= pagos recibidos netos. |
| Devolución | Cantidad acumulada por línea <= vendida; importe reembolsado <= importe neto elegible y pago recibido neto; producto apto vuelve al lote y unidad de origen. |
| Idempotencia | Clave única por tenant+actor+scope; hash de payload canónico; `COMPLETED` devuelve respuesta/recurso original; hash distinto = conflicto; no reejecutar al vencer la respuesta. |
| IA | Autorización única a acción/recurso/tenant/usuario/hash/versión; bloqueo/claim atómico; cuota única por `message_key` y fecha local. |
| Cierres | UNIQUE tenant/año/mes; snapshot cerrado inmutable; recálculo solo con nuevo `version_calculo` futuro y sin sustituir el cierre original. |

## 7. Transacciones y concurrencia (propuesta de implementación)

1. Operaciones de reserva/consumo bloquean lotes elegibles en orden FIFO determinista `(fecha_ingreso,id)` y bloquean/versionan la proyección por ingrediente; validan disponibilidad en la misma transacción que inserta reserva/movimiento.
2. No se bloquea solo una lectura de saldo previamente calculada. Actualizaciones de stock se serializan por ingrediente/lote; uso de `SELECT ... FOR UPDATE` o estrategia equivalente debe verificarse con el diseño JPA y PostgreSQL.
3. Crear una fila de idempotencia (scope+key) y ejecutar la mutación dentro de una transacción; si otra solicitud reclama la misma clave, no muta por duplicado. Un payload diferente con clave existente retorna conflicto.
4. Asignación de pago bloquea pago y venta/pedido, valida ambas sumas y agrega evento. Dos pagos concurrentes sobre la última deuda no pueden sobreasignar.
5. Devolución/descarte/corrección bloquea los lotes/unidades afectados y verifica la suma de eventos de venta previa.
6. Fallo en mitad de la operación revierte reserva, movimientos, estado, auditoría transaccional y resultado de idempotencia; no hay respuesta de éxito antes del commit.
7. El orden de bloqueos es estable por tipo de recurso y UUID para evitar interbloqueos; si la base de datos informa interbloqueo, se reintenta la transacción completa con la misma clave.

## 8. Preguntas de aprobación del modelo

Las preguntas T-01 a T-16 están especificadas en `docs/decisiones-negocio-v1.md`. En particular, no se puede congelar aún: medio(s) de pago de compra; período de idempotencia; expiración de autorización IA; reparto de centavos y reembolsos con deuda pendiente; retención/límite de archivos; estrategia de sesión; visibilidad de costos incompletos; granularidad de unidades de torta; vínculo de adelanto a pedido especial; precisión y redondeo de conversiones; política de precios editados en venta; consumo real al cancelar producción iniciada.

**Estado:** secciones 1 y 2, con las decisiones de Etapas 3 y 4, están aprobadas y se implementan mediante V1–V3. Las secciones 3 y 4 contienen el diseño de Etapa 5 y se implementan mediante V4. T-16 sigue pendiente y la cancelación posterior al inicio se rechaza sin consumir ni liberar inventario parcialmente. Las secciones posteriores a Etapa 5 siguen propuestas.
