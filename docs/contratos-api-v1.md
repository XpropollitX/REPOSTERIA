# Contratos API V1 - identidad, consulta de DNI y Etapa 4 aprobadas; dominios posteriores propuestos

Los contratos de identidad/negocio de Etapa 3 y los contratos de unidades, categorías, ingredientes, inventario y compras de Etapa 4 están aprobados dentro del alcance descrito aquí. Las rutas y DTO de producción y dominios posteriores siguen siendo propuestas y no se implementan en Etapa 4.

## Convenciones comunes

- Base `/api/v1`; JSON UTF-8. Instantes ISO-8601 con offset/UTC; fechas civiles `YYYY-MM-DD`; la interfaz presenta fechas con la zona horaria del negocio (`America/Lima` predeterminada). Los importes se serializan como cadenas decimales con dos dígitos; cantidades y costos como cadenas para preservar precisión.
- Se requiere autenticación salvo registro, login, verificación y recuperación. En V1 el rol es propietario del negocio autenticado. El tenant siempre se deriva del principal; cuerpos, filtros y rutas no aceptan `tenantId` como autoridad. La búsqueda de recursos se limita al tenant del principal; un recurso de otro tenant se responde como no encontrado.
- Nunca serializar entidades JPA. Los DTO de request/response son explícitos. Las respuestas de mutación solo informan éxito después del commit.
- Listados: `page` base cero, default `0`; `size` default `25`, máximo `100`, valores permitidos `10,25,50,100`; `sort` usa campos allowlist; filtros acotados; respuesta `{items,page,size,totalItems,totalPages,sort}`. No se devuelven todos los registros por defecto.
- Error envelope: `{timestamp,status,code,message,path,correlationId,fieldErrors:[{field,code,message}],details?}`. `details` se usa solo para datos contractuales del error, como `eligibleSessions` en 428. No stack trace, SQL ni secretos.
- Common HTTP mapping: `400 VALIDATION_ERROR`; `401 UNAUTHENTICATED`; `403 FORBIDDEN` / `BUSINESS_PAUSED`; `404 TENANT_RESOURCE_NOT_FOUND`; `409` state/idempotency/stock/concurrency conflict; `422` business rule; `429 AI_DAILY_LIMIT_REACHED`; `500 INTERNAL_ERROR` generic.
- Every non-idempotent mutation requires `Idempotency-Key` (opaque random value), especially POST create/stock/financial/correction/export operations. Naturally idempotent logout/read-only plan and idempotent `PUT`/`PATCH`/`DELETE` rely on version/conditional semantics; AI messages use `messageId` as their idempotency identity. Scope is tenant+actor+canonical method/path/action; payload is canonicalized and hashed. Same key and hash returns original status/body/resource; same scope/key with different hash returns `409 IDEMPOTENCY_CONFLICT`; simultaneous duplicate waits/replays, not double-executes. For business mutations, the full response is retained for 30 days and then cleared while the key/payload tombstone remains, preventing re-execution; replay after expiry returns `409 IDEMPOTENCY_RESULT_EXPIRED`.
- Optimistic version field or `If-Match` is required for mutable resources (`PATCH`, updates, approvals) where concurrent edits could overwrite each other; mismatch returns `409 VERSION_CONFLICT`.
- `403` for paused business on new mutations and AI; historical reads remain permitted. Authentication/session paths always apply auth controls.

## DTOs base

Field types are logical JSON types; exact validation and DB mapping reside in `docs/diccionario-datos-v1.md`. `tenantId` is deliberately absent from every request.

| DTO | Request/response shape |
|---|---|
| `ErrorResponse` | `timestamp`, `status`, `code`, `message`, `path`, `correlationId`, `fieldErrors[]`, `details` opcional (incluye `eligibleSessions` para el error 428). |
| `PageResponse<T>` | `items:T[]`, `page`, `size`, `totalItems`, `totalPages`, `sort`. |
| `SessionView` | `sessionId`, `deviceLabel`, `createdAt`, `lastActivityAt`, `expiresAt`, `current`. No token hash or bearer secret. |
| `BusinessView` | `id`, `name`, `status`, `timeZone`, `currency`, `version`. Identifier is output-only, not authority. |
| `UnitView` | `id`, `code`, `name`, `dimension`, `discrete`, `precision`. |
| `CategoryCreateRequest` | `name`. |
| `CategoryUpdateRequest` | `name?`, `active?`, `version`. |
| `CategoryView` | `id`, `name`, `active`, `version`. |
| `IngredientCreateRequest` | `name`, `categoryId?`, `inventoryUnitId`, `minimumStock`, `active?`, `confirmPossibleDuplicate`. |
| `IngredientUpdateRequest` | `name?`, `categoryId?`, `inventoryUnitId?`, `minimumStock?`, `active?`, `confirmPossibleDuplicate`, `version`. |
| `OpeningBalanceRequest` | `ingredientId`, `quantity`, `unitId`, `unitCost?`, `costUnknown`, `asOf`, `reference?`; if unknown, `unitCost` must be absent. |
| `InventoryAdjustmentRequest` | `ingredientId`, optional `lotId`, non-zero `quantityDelta`, `unitId`, `reason`, `authorizationId?`. |
| `PurchaseCreateRequest` | `purchasedAt`, optional `supplierNameSnapshot`, `lines[{ingredientId,quantity,purchaseUnitId,unitPrice,totalPrice}]`, `payment{method,reference?}`, `note?`. Must be paid in full at registration with one method (`EFECTIVO` or `YAPE`); purchases have no discount in V1. |
| `PurchaseCorrectionRequest` | `reason`, `lines[{purchaseLineId,quantityDelta}]`, `authorizationId?`; only quantity deltas in the original purchase unit are supported, and only remaining unreserved stock is corrected. |
| `RecipeVersionCreateRequest` | `yield`, `notes?`, `items[{ingredientId,quantity,unitId,optional,order}]`, `presentationYields[]`. |
| `ProductionPlanRequest` | `recipeVersionId`, target quantity, `presentationId?`, `allowSurplus`, `moldConstraints?`. |
| `ProductionCreateRequest` | `recipeVersionId`, target quantity, `specialOrderId?`, plan hash/accepted plan reference, `allowSurplus`, `authorizationId?` when required. |
| `ProductionCompleteRequest` | `actualQuantity`, `batches[{batchId,actualQuantity}]`, `reason?`. |
| `ProductionCorrectionRequest` | `reason`, delta and target remaining quantities, `authorizationId`, expected `version`. |
| `SaleCreateRequest` | `customerId`, `lines[{productId,presentationId,quantity,priceOverride?,priceOverrideReason?,lineDiscount}]`, `generalDiscount`, `note?`. Server validates catalog price/stock; owner override is not approved yet (T-15). |
| `SaleView` | `id`, `number`, `status`, customer snapshot, line snapshots/lot allocations, totals, paid, due, `version`. |
| `PaymentCreateRequest` | `method` (`EFECTIVO`/`YAPE`), `amount`, `receivedAt`, `externalReference?`, `note?`. |
| `ReturnCreateRequest` | `reason`, `lines[{saleLineId,quantity,lotId,physicalUnitId?,eligibleForRestock}]`, `refundMethod`, `refundAmount`, `authorizationId?`. |
| `SpecialOrderCreateRequest` | `customerId`, `productId`, `presentationId`, `quantity`, `requestedDeliveryAt`, `unitPrice`, discounts, `note?`. |
| `SpecialOrderView` | order id/number/state/due date, customer/product/presentation snapshots, production link, payment summary, sale link after delivery, version. |
| `FileMetadataView` | opaque `fileId`, original display name, detected MIME, byte size, category, creation time; never exposes object key. |
| `MonthlyCloseView` | business month, time zone, closedAt, calculation version, total summaries, completeness flags, snapshot hash; immutable. |
| `AuthorizationCreateRequest` | `action`, `resourceType`, `resourceId`, `payloadHash` or canonical payload to be hashed server-side, `resourceVersion`, `reason`. |
| `AuthorizationView` | `id`, action, target, payload hash, expiresAt, state. |
| `AiMessageRequest` | `messageId` (client-generated UUID, unique per user message), `conversationId?`, `text` or `audioReference`/transcript metadata, `modality`, `resumeTaskId?`. Do not send tenant authority. |

## Identity, business, sessions

Permiso de identidad: login/registro públicos con rate limit; recursos autenticados requieren dueño. Requests de verificación/recovery no revelan si el email existe. Las contraseñas no aparecen en respuestas.

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `POST /api/v1/auth/dni/lookup` | `DniLookupRequest{dni}` -> `DniLookupResponse{names,surnames}` | Público durante registro; `dni` exactamente 8 dígitos. Factiliza usa `GET https://api.factiliza.com/v1/dni/info/{dni}` con `Authorization: Bearer <token>`. Máximo 10 consultas por combinación IP+DNI en 15 minutos. La respuesta incluye `Cache-Control: no-store`. Si falta `DNI_LOOKUP_API_KEY`, falla el proveedor o agota cuota/límite, el registro manual permanece disponible. Plan gratuito anunciado: 100 consultas al mes, sujeto a cambios. Angular consumirá este contrato en Etapa 8 y no almacena el token. | 400 `INVALID_DNI_FORMAT`; 404 `DNI_NOT_FOUND`; 422 `DNI_LOOKUP_INCOMPLETE`; 401 `DNI_LOOKUP_INVALID_TOKEN`; 429 `DNI_LOOKUP_QUOTA_LIMITED` o `DNI_LOOKUP_RATE_LIMITED`; 502 `DNI_LOOKUP_EXTERNAL_ERROR`/`DNI_LOOKUP_INVALID_RESPONSE`; 503 `DNI_LOOKUP_UNAVAILABLE`; 504 `DNI_LOOKUP_TIMEOUT`; sin key. La respuesta no incluye el DNI completo, el cuerpo del proveedor ni secretos. |
| `POST /api/v1/auth/register` | `RegisterRequest{names,surnames,email,password,businessName}` -> `RegisterResponse{userId,businessId,status,verificationRequired}` | Público; contraseña 12–128 caracteres; permite frases sin requisitos artificiales de clases; valida formatos y unicidad de email; alta usuario+negocio+propietario atómica; no tenant en body. | 400, 409 `EMAIL_ALREADY_REGISTERED`, 429 rate limit; requiere Idempotency-Key. Respuesta completa 30 días y tombstone mientras exista la operación, sin reejecución tras expirar la respuesta. |
| `POST /api/v1/auth/login` | `LoginRequest{email,password,deviceLabel,sessionToRevokeId?}` -> `LoginResponse{user,business,session?,cookieIssued,secondFactorRequired,challengeId?}` | Público; credenciales verificadas; cinco fallos dentro de 15 min bloquean por 15 min; máximo dos sesiones activas. Si se alcanza el límite y no se envía ID, 428 con sesiones elegibles (`sessionId`, etiqueta y última actividad); reintentar con `sessionToRevokeId` propio. Revocar y crear la nueva sesión atómicamente. Si requiere 2FA, aún no crea sesión ni cookie; envía OTP y entrega `challengeId`. Sesión vence tras 7 días inactiva o 30 días absolutos. | 401 genérico, 423 `LOGIN_TEMPORARILY_BLOCKED`, 428 `DEVICE_LIMIT_SELECTION_REQUIRED`; sin paginación/idempotencia. |
| `POST /api/v1/auth/logout` | vacío -> `204` | Revoca sesión actual autenticada. | 401; no key (naturalmente idempotente). |
| `POST /api/v1/auth/verify-email` | `VerificationRequest{challengeId,code}` -> `VerificationResponse{verified}` | Código de un uso, hash, OTP válido 5 min; máximo cinco solicitudes totales por usuario/canal en 15 min; cooldown de 60 s para reenvíos del mismo propósito e invalida el challenge anterior del mismo propósito. El canal aprobado para Etapa 3 es email vía SMTP configurado por variables de entorno. | 400, 410 `VERIFICATION_EXPIRED`, 422 `INVALID_VERIFICATION_CODE`; sin key. |
| `POST /api/v1/auth/verify-email/resend` | `VerificationResendRequest{email}` -> `202` vacío | Respuesta genérica tanto si el correo está pendiente como si no existe o ya fue verificado; crea un challenge nuevo solo para cuenta pendiente. Aplica cooldown/límite aprobados. | 202, 429 `VERIFICATION_RATE_LIMITED`; no key. |
| `POST /api/v1/auth/verify-phone` | `VerificationRequest{challengeId,code}` -> `VerificationResponse` | SMS queda fuera de V1 por la decisión registrada para Etapa 3. | No se implementa en V1. |
| `POST /api/v1/auth/password/forgot` | `PasswordRecoveryRequest{email}` -> `202` genérico | Público, no revelar existencia; limita solicitudes; entrega solo al email verificado mediante SMTP. | 429 `RECOVERY_RATE_LIMITED`; no key. |
| `POST /api/v1/auth/password/reset` | `PasswordResetRequest{token,newPassword}` -> `204` | Nueva contraseña de 12–128 caracteres; permite frases sin requisitos artificiales de clases. Token almacenado solo como hash, un uso, vence a los 15 minutos; revoca todas las sesiones del usuario al completar. | 400, 410 `RESET_TOKEN_EXPIRED`, 422; no key. |
| `POST /api/v1/auth/2fa/challenge` | `SecondFactorRequest{challengeId,code}` -> `SecondFactorResponse{verified,user,business,session,cookieIssued}` | OTP de login vinculado al usuario/challenge, vence en 5 min; máximo 5 intentos por 15 min. Solo al verificar emite la sesión/cookie. | 400/410/429; sin key. |
| `POST /api/v1/auth/2fa/enrollment` | vacío -> `SecondFactorEnrollmentView{challengeId,expiresAt}` | Autenticado; email verificado; envía OTP de un uso para enrolar 2FA opcional. | 401/403/429; sin key. |
| `POST /api/v1/auth/2fa/enrollment/confirm` | `SecondFactorEnrollmentConfirmRequest{challengeId,code}` -> `SecondFactorView{enabled,enabledAt}` | Autenticado; challenge `ENROLL_2FA` vigente; habilita solo después de comprobar OTP. | 400/401/404/410/422; sin key. |
| `POST /api/v1/auth/2fa/disable-challenge` | `SecondFactorDisableChallengeRequest{password}` -> `SecondFactorEnrollmentView{challengeId,expiresAt}` | Autenticado; revalida contraseña y envía OTP al email verificado para desactivación. | 400/401/404/410/429; sin key. |
| `DELETE /api/v1/auth/2fa` | `SecondFactorDisableRequest{challengeId,code}` -> `204` | Autenticado; OTP `DISABLE_2FA` vigente y un solo uso; deshabilita 2FA. | 401/404/410/422; naturalmente idempotente tras desactivar. |
| `GET /api/v1/business/me` | -> `BusinessView` | Autenticado, negocio propio. | 401/404. |
| `PATCH /api/v1/business/me` | `BusinessUpdateRequest{name?,timeZone?,logoFileId?,color?,version}` -> `BusinessView` | Owner; no cambia propietario/tenant/moneda V1; versión optimista. `logoFileId` se rechaza con `422 FILE_RESOURCE_UNAVAILABLE` hasta que exista el módulo de archivos; no se acepta una referencia sin validar tenant. | 400/403/409/422. |
| `POST /api/v1/business/pause` | `BusinessPauseRequest{reason}` -> `BusinessView` | Owner; motivo requerido, 1–200 caracteres; pausa solo desde `ACTIVO`; históricos read-only al pausar. | 400/403/404/409; `Idempotency-Key` obligatoria, scope tenant+usuario+método+ruta. |
| `POST /api/v1/business/reactivate` | `BusinessReactivateRequest{confirmation:true}` -> `BusinessView` | Owner; exige confirmación explícita y permite transición solo de `PAUSADO` a `ACTIVO`; no reabre estados suspendidos/eliminados. | 400/403/404/409/422; `Idempotency-Key` obligatoria, mismo scope. |
| `GET /api/v1/settings` | -> `SettingsView` | Owner tenant actual. | 401/404. |
| `PUT /api/v1/settings` | `SettingsUpdateRequest{settings,version}` -> `SettingsView` | Solo claves allowlist y schema-valid; zona IANA. | 400/403/409/422. |
| `GET /api/v1/sessions` | -> `PageResponse<SessionView>` | Sesiones del usuario autenticado, no de otro miembro. | 401; page/size/sort. |
| `DELETE /api/v1/sessions/{id}` | vacío -> `204` | Revoca sesión propia; admin no puede cerrar sesión ajena sin flujo auditado. | 404/409. |
| `POST /api/v1/sessions/close-others` | `{}` -> `204` | Revoca otras sesiones de usuario. | 401; key opcional; idempotente. |

**Estado de implementación Etapa 3:** disponibles en código registro/login/logout, verificación y reenvío de email, recuperación/restablecimiento de contraseña, 2FA, perfil del negocio, sesiones y pausa/reactivación. El registro limita a cinco intentos por email y veinte por IP en 15 minutos. Pausa/reactivación exige clave idempotente y persiste auditoría before/after. El contrato de settings se conserva como propuesta, pero su implementación se difiere hasta aprobar la allowlist y sus validaciones. Los endpoints de teléfono permanecen fuera del alcance aprobado.

## Unidades, categorías, ingredientes, inventario y compras (Etapa 4)

Permiso: owner. Cualquier list/detail queda tenant-scoped. Stock se calcula desde ledger y reservas; filtros de lista son acotados. Operaciones de ajuste, apertura, compra, corrección usan autorización si se ejecutan por IA y política de acción sensible.

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `GET /api/v1/units` | -> `UnitView[]` | Catálogo global de cinco unidades: `g`, `kg`, `ml`, `l`, `unidad`. Solo conversiones masa↔masa y volumen↔volumen definidas en catálogo. | 401. |
| `GET /api/v1/ingredient-categories` | query `page,size,sort` -> `PageResponse<CategoryView>` | Categorías del tenant autenticado. | page/size. |
| `POST /api/v1/ingredient-categories` | `CategoryCreateRequest{name}` -> `CategoryView` | Nombre normalizado único por tenant. | 400/409 `CATEGORY_ALREADY_EXISTS`; key. |
| `PATCH /api/v1/ingredient-categories/{id}` | `CategoryUpdateRequest{name?,active?,version}` -> `CategoryView` | No acepta campos vacíos; versión optimista; solo tenant actual. | 400/404/409 `VERSION_CONFLICT`. |
| `GET /api/v1/ingredients` | query `q,categoryId,active,lowStock,page,size,sort` -> `PageResponse<IngredientView>` | Solo tenant actual. | 400 filtro inválido; page/size. |
| `POST /api/v1/ingredients` | `IngredientCreateRequest{name,categoryId?,inventoryUnitId,minimumStock,active?,confirmPossibleDuplicate}` -> `IngredientView` | Nombre/categoría/unidad y mínimo válidos. Coincidencia normalizada requiere confirmación explícita; no hay endpoint separado de búsqueda de duplicados. | 400/404/409 `POSSIBLE_DUPLICATE` (incluye coincidencias en `details`), key. |
| `GET /api/v1/ingredients/{id}` | -> `IngredientDetailView{ingredient,physicalStock,reserved,available,costCompleteness}` | Tenant actual. | 404 cross-tenant/ausente. |
| `PATCH /api/v1/ingredients/{id}` | `IngredientUpdateRequest{name?,categoryId?,inventoryUnitId?,minimumStock?,active?,confirmPossibleDuplicate,version}` -> `IngredientView` | No modifica movimientos/lotes previos; no cambia unidad si hay stock o reservas; versión optimista. Coincidencias requieren confirmación explícita. | 400/404/409 `POSSIBLE_DUPLICATE` / `VERSION_CONFLICT`/422. |
| `GET /api/v1/ingredients/{id}/lots` | query `state,asOf,page,size,sort` -> `PageResponse<IngredientLotView>` | Stock ledger + reservas derivados. | page/size; 404. |
| `GET /api/v1/ingredients/{id}/movements` | query `from,to,type,lotId,page,size,sort` -> `PageResponse<MovementView>` | Solo historial visible tenant. | rango acotado; page/size. |
| `POST /api/v1/inventory/opening-balances` | `OpeningBalanceRequest{ingredientId,quantity,unitId,unitCost?,costUnknown,asOf,reference?}` -> `OpeningBalanceView{lot,movement}` | Cantidad positiva; costo conocido o desconocido coherentes; crea lote+ledger atómicos. | 400/404/409/422; key. |
| `POST /api/v1/inventory/adjustments` | `InventoryAdjustmentRequest{ingredientId,lotId?,quantityDelta,unitId,reason,authorizationId?}` -> `AdjustmentView{movementIds,balances,movements}` | Motivo requerido; delta negativo FIFO y distribuido entre lotes elegibles; delta positivo crea lote; sin stock negativo. | 400/404/409 `INSUFFICIENT_STOCK`/422; key. |
| `GET /api/v1/inventory/alerts` | query `kind,ingredientId,page,size,sort` -> `PageResponse<InventoryAlertView>` | `kind` omitido o `LOW_STOCK`; disponibilidad física menos reservas menor o igual al mínimo configurado. | 400 filtro inválido; page/size. |
| `GET /api/v1/purchases` | query `from,to,number,page,size,sort` -> `PageResponse<PurchaseView>` | Tenant. | page/size. |
| `POST /api/v1/purchases` | `PurchaseCreateRequest{purchasedAt,supplierNameSnapshot?,lines[],payment,note?}` -> `PurchaseDetailView{purchase,lines,lots,corrections}` | Pago total con un solo medio `EFECTIVO` o `YAPE`; no descuentos; línea >0; cada línea crea un lote/movimiento; total concilia. | 400/404/409/422; key. |
| `GET /api/v1/purchases/{id}` | -> `PurchaseDetailView{purchase,lines,lots,corrections}` | Tenant. | 404. |
| `POST /api/v1/purchases/{id}/corrections` | `PurchaseCorrectionRequest{reason,lines[{purchaseLineId,quantityDelta}],authorizationId?}` -> `PurchaseCorrectionView` | Solo delta de cantidad en unidad original. Aumento registra entrada en lote original; reducción no puede superar stock físico restante menos reservado. Auditoría before/after; no cambia consumo ni costo consumido y no ajusta pago al proveedor. | 400/404/409 `CORRECTION_EXCEEDS_REMAINING_STOCK`/422; key. |

Las reservas, consumos, liberaciones y reversiones son operaciones internas del servicio, preparadas para producción futura. No tienen endpoints públicos en Etapa 4. Se asignan FIFO por fecha de ingreso e ID; reservar reduce disponibilidad, consumir registra el movimiento físico y libera cualquier cantidad no consumida; revertir consumo agrega un movimiento compensatorio al lote de origen.

## Recetas, moldes y producción

Permiso owner. Snapshot de plan/receta es autoritativo solo después de confirmación del backend. Stock reservado bajo transacción al confirmar; terminar consume reservas. Cancelar antes del inicio libera; luego de producción iniciada aplicar solo corrección de unidades disponibles.

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `GET /api/v1/recipes` | query `productId,status,page,size,sort` -> `PageResponse<RecipeView>` | Tenant. | page/size. |
| `POST /api/v1/recipes` | `RecipeCreateRequest{name,productId,firstVersion}` -> `RecipeView` | Ingredientes y rendimiento válidos; una transacción crea identidad+versión. | 400/404/409; key. |
| `GET /api/v1/recipes/{id}` | -> `RecipeDetailView{recipe,currentVersion,versions}` | Tenant. | 404. |
| `POST /api/v1/recipes/{id}/versions` | `RecipeVersionCreateRequest` -> `RecipeVersionView` | Crea versión inmutable; optional solo declarado por owner; receta no se altera históricamente. | 400/404/409/422; key. |
| `POST /api/v1/recipes/{id}/duplicate` | `RecipeDuplicateRequest{name}` -> `RecipeView` | Duplica snapshot como nueva receta, no replica historia de producción. | 400/404/409; key. |
| `GET /api/v1/molds` | query `active,page,size,sort` -> `PageResponse<MoldView>` | Tenant. | page/size. |
| `POST /api/v1/molds` | `MoldCreateRequest` -> `MoldView` | Capacidad y cantidad simultánea positivas; unidades compatibles. | 400/409; key. |
| `PATCH /api/v1/molds/{id}` | `MoldUpdateRequest{fields,version}` -> `MoldView` | Cambio no reescribe producción histórica. | 400/404/409. |
| `PUT /api/v1/recipes/{id}/molds` | `RecipeMoldsUpdateRequest{molds[],version}` -> `RecipeMoldView[]` | Reemplazo completo de asociaciones actuales; no toca snapshots usados. | 400/404/409; key. |
| `POST /api/v1/production/plans` | `ProductionPlanRequest` -> `ProductionPlanView{planId,recipeVersion,supply,rounds,surplus,ingredientNeeds,available,shortages,planHash,expiresAt}` | Determinismo: menor tandas y menor excedente; no reserva stock. | 400/404/409/422; sin key (cálculo read-only, no cambia estado). |
| `POST /api/v1/production` | `ProductionCreateRequest` -> `ProductionView{production,reservation}` | Recalcula plan/hash y disponibilidad; confirma snapshot y reserva FIFO atómicamente; si no hay stock no inicia. | 400/404/409 `INSUFFICIENT_STOCK`/422; key. |
| `GET /api/v1/production` | query `state,recipeId,from,to,page,size,sort` -> `PageResponse<ProductionView>` | Tenant. | page/size. |
| `GET /api/v1/production/{id}` | -> `ProductionDetailView{snapshot,batches,reservation,consumptions,finishedLots,corrections}` | Tenant. | 404. |
| `POST /api/v1/production/{id}/start` | `ProductionStartRequest{version}` -> `ProductionView` | Reserva vigente, stock reservado y transición válida; inicia preparación. | 404/409/422; key. |
| `POST /api/v1/production/{id}/complete` | `ProductionCompleteRequest` -> `ProductionCompletionView{production,lots,movements,costCompleteness}` | Consume exacto reservado; cantidades reales; excedente se incluye en lote terminados; costos incompletos marcados. | 400/404/409/422; key. |
| `POST /api/v1/production/{id}/cancel` | `ProductionCancelRequest{reason,authorizationId?,version}` -> `ProductionCancellationView` | Pre-inicio libera reserva completa. Mientras T-16 permanece pendiente, una producción iniciada retorna `409 CANCEL_STARTED_PRODUCTION_NOT_APPROVED` sin consumo parcial ni liberación. | 404/409/422; key. |
| `POST /api/v1/production/{id}/corrections` | `ProductionCorrectionRequest` -> `ProductionCorrectionView` | Calcula cantidad todavía disponible excluyendo vendida/descartada; compensaciones auditadas. | 400/404/409/422; key+autorización específica. |
| `POST /api/v1/product-lots/{id}/discards` | `ProductDiscardRequest{quantity,reason,unitId?,authorizationId?}` -> `ProductDiscardView` | Cantidad disponible suficiente; reduce lote/unidad de origen; motivo requerido. | 400/404/409/422; key+autorización si IA. |

## Productos, clientes, ventas, pedidos especiales

Permiso owner. El precio presentado por cliente no es autoridad: el backend recalcula con el precio actual aceptado explícitamente en la solicitud. Toda línea conserva snapshot. Venta normal descuenta stock en misma transacción; pedido pendiente no descuenta producto terminado aún.

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `GET /api/v1/products` | query `categoryId,active,q,page,size,sort` -> `PageResponse<ProductView>` | Tenant. | page/size. |
| `POST /api/v1/products` | `ProductCreateRequest{name,categoryId?,description?,presentations[]}` -> `ProductView` | Presentaciones y precios válidos. | 400/409; key. |
| `PATCH /api/v1/products/{id}` | `ProductUpdateRequest{fields,version}` -> `ProductView` | No altera snapshots de venta. | 400/404/409. |
| `GET /api/v1/products/{id}/lots` | query `state,page,size,sort` -> `PageResponse<FinishedLotView>` | Saldo por ledger; tenant. | 404; page/size. |
| `GET /api/v1/products/{id}/movements` | query `from,to,type,lotId,page,size,sort` -> `PageResponse<ProductMovementView>` | Ledger append-only, tenant-scoped. | 404; rango acotado y page/size. |
| `GET /api/v1/product-lots/{id}` | -> `FinishedLotDetailView{lot,physicalUnits,available,sourceProduction,movements}` | Tenant; origen de producción. | 404. |
| `POST /api/v1/products/{id}/photo` | multipart `file`, `category=PRODUCT_MAIN` -> `FileMetadataView` | MIME/tamaño de contenido validado; solo un asset principal vigente; almacén privado. | 400/404/413 `FILE_TOO_LARGE`/415 `UNSUPPORTED_MEDIA_TYPE`; key/upload nonce. T-03 fija valores por aprobar. |
| `GET /api/v1/customers` | query `q,active,page,size,sort` -> `PageResponse<CustomerView>` | Tenant. | page/size. |
| `POST /api/v1/customers/duplicate-check` | `CustomerDuplicateCheckRequest{name,phone?}` -> `{possibleDuplicates:[CustomerMatch{id,maskedName,maskedPhone,matchReasons}]}` | Solo advertencia; no crea ni bloquea cliente. | 400; page no requerido, máximo 10 matches. |
| `POST /api/v1/customers` | `CustomerCreateRequest{name,phone?,address?,acknowledgedPossibleDuplicates[]}` -> `CustomerView{duplicateWarning?}` | Cliente nuevo; coincidencias no son unique y usuario confirma creación duplicada si se le advierte. | 400/409 para coincidencia no confirmada; key. |
| `GET /api/v1/customers/{id}` | -> `CustomerDetailView{customer,salesSummary}` | Tenant; no exponer datos de otro negocio. | 404. |
| `GET /api/v1/sales` | query `customerId,status,from,to,unpaid,page,size,sort` -> `PageResponse<SaleView>` | Tenant. | page/size. |
| `POST /api/v1/sales` | `SaleCreateRequest` -> `SaleView` | Cliente requerido; cliente/stock del tenant; valida descuentos y porciones FIFO por lote; total y stock atómicos. | 400/404/409 `INSUFFICIENT_STOCK`/422; key. |
| `GET /api/v1/sales/{id}` | -> `SaleDetailView{lines,lotAllocations,payments,returns,refunds,auditSummary}` | Tenant. | 404. |
| `POST /api/v1/sales/{id}/payments` | `PaymentCreateRequest` -> `PaymentView{payment,allocation,saleBalance}` | Efectivo/Yape; monto>0; sin sobrepago; lock venta/saldo; asignación a esta venta explícita. | 400/404/409/422 `PAYMENT_OVERPAYMENT`; key. |
| `POST /api/v1/special-orders` | `SpecialOrderCreateRequest` -> `SpecialOrderView` | Cliente obligatorio; puede crearse con faltante de ingredientes; stock no se reserva al registrar pedido. | 400/404/409/422; key. |
| `GET /api/v1/special-orders` | query `state,customerId,dueFrom,dueTo,page,size,sort` -> `PageResponse<SpecialOrderView>` | Tenant. | page/size. |
| `GET /api/v1/special-orders/{id}` | -> `SpecialOrderDetailView{order,payments,production,sale,cancellations}` | Tenant. | 404. |
| `PATCH /api/v1/special-orders/{id}` | `SpecialOrderUpdateRequest{deliveryAt,note,version}` -> `SpecialOrderView` | Solo si transición permite cambio; cambios de precio/cantidad requieren snapshot/cotización aceptada y autorización explícita. | 400/404/409/422. |
| `POST /api/v1/special-orders/{id}/payments` | `PaymentCreateRequest` -> `PaymentView{payment,orderBalance}` | Abono vinculado explícitamente al pedido; no sobrepago contra monto acordado; si todavía no hay venta se registra como anticipo. | 400/404/409/422; key. |
| `POST /api/v1/special-orders/{id}/production` | `SpecialOrderProductionRequest{recipeVersionId,planId,acceptedPlanHash}` -> `ProductionView` | Revalidar stock suficiente; produce lote nuevo para el pedido; crea reserva y vínculo atómicos; no usar porciones existentes. | 404/409 `INSUFFICIENT_STOCK`/422; key. |
| `POST /api/v1/special-orders/{id}/deliver` | `SpecialOrderDeliveryRequest{productionId,lotId,quantity,version}` -> `SaleView` | Producción completada y stock lote disponible; crea venta desde snapshot acordado, aplica pagos/anticipos existentes, descuenta producto terminado una sola vez. | 404/409/422; key. |
| `POST /api/v1/special-orders/{id}/cancel` | `SpecialOrderCancelRequest{reason,refundDecision?,actualIngredientUsage?,authorizationId?,version}` -> `SpecialOrderCancellationView` | Pre-inicio: devuelve adelanto completo; producción iniciada: decisión humana explícita; no reembolsa más de recibido; compensa stock según unidades no vendidas/no descartadas. Consumo físico durante producción depende de T-16. | 400/404/409/422; key+autorización. La decisión de monto/medio tras iniciar queda pendiente. |
| `POST /api/v1/payments/{id}/corrections` | `PaymentCorrectionRequest{reason,correction,authorizationId,version}` -> `PaymentCorrectionView` | No edita evento original; compensa asignaciones; autorización humana. | 404/409/422; key. |
| `POST /api/v1/sales/{id}/cancel` | `SaleCancelRequest{reason,authorizationId?,version}` -> `SaleCancellationView` | Solo si inventario/cobro es reconciliable; partes devueltas por devolución, no borrar venta; dinero reembolsado como evento. | 404/409/422; key+autorización. |
| `POST /api/v1/sales/{id}/returns` | `ReturnCreateRequest` -> `ReturnView{lines,refund,stockMovements}` | Cliente/venta tenant; lote original; cantidades aún no devueltas; apto vuelve al lote original; dinero no excede recibido neto. | 400/404/409 `RETURN_LOT_MISMATCH`/422; key+autorización IA. |

### Archivos privados

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `GET /api/v1/files/{id}/content` | -> stream binario o redirect interno de vida corta | Owner autenticado; validar tenant, relación con producto/documento y permisos actuales en cada descarga; nunca revelar object key ni URL pública. | 401/403/404/410; sin paging. |
| `DELETE /api/v1/files/{id}` | `FileDeleteRequest{reason?,version}` -> `204` | Owner, marcar tombstone; job de borrado físico sigue política de retención; no borrar si referencia histórica requiere conservar snapshot. | 404/409; idempotente. |

## Dashboard, reportes y cierres

### Definición de reportes V1

| Reporte | Base temporal y contenido | Integridad |
|---|---|---|
| Ventas | Fecha/hora de venta en zona del negocio; ventas netas de devoluciones/anulaciones, descuentos por línea/general, agrupables por producto/cliente. | Precios y descuentos desde snapshot, no catálogo actual. |
| Dinero recibido | Fecha/hora real de recepción; cobros en efectivo/Yape, anticipos y reembolsos separados. | No confundir importe vendido, cobrado y reembolsado. Tratamiento de adelanto pre-entrega requiere T-14. |
| Deudas | Saldo a fecha de corte; ventas, asignaciones y devoluciones aplicables, agrupación por cliente/antigüedad. | Derivado de eventos; no usar saldo cache como única fuente. |
| Compras | Fecha de compra, importes pagados, detalle por ingrediente/cantidad/unidad/precio. | No hay proveedores de catálogo ni cuentas por pagar V1. |
| Consumo | Fecha de consumo, ingrediente, producción, lotes FIFO, cantidades y costo conocido/incompleto. | No inventar costo de lotes iniciales; marcar incompleto. |
| Producción | Solicitud/real, receta/version snapshot, tandas, excedente, lotes terminados y descartes. | Nunca recalcular receta histórica. |
| Ajustes | Movimientos positivos/negativos de ingredientes/productos, motivo, actor, fecha y referencia. | Solo ledger auditado; correcciones posteriores no reescriben el período cerrado. |
| Inventario de producto terminado | Saldo físico y disponible por producto/lote/presentación y unidad física fraccionable. | Cantidades, no valorización oficial V1; costo puede figurar incompleto. |
| Ganancia bruta estimada | Venta neta menos COGS snapshot conocido por lotes consumidos. | Si algún costo falta, mostrar estado incompleto y componentes conocidos; formato exacto T-10. |
| Productos más vendidos/sin ventas | Intervalo seleccionado; unidades/importe netos de devoluciones; productos activos sin venta durante el mismo intervalo. | No extrapolar a V2 de estadísticas avanzadas. |
| Cierre mensual | Composición reproducible de reportes anteriores hasta el corte del período local. | Snapshot/hash/version de cálculo terminal; correction after close appears following period. |

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `GET /api/v1/dashboard/summary` | query `from,to` -> `DashboardSummaryView{sales,received,debt,ingredientAlerts,finishedStock,production,completeness}` | Tenant; intervalo bounded; hora zona negocio. | 400/403/404. |
| `GET /api/v1/reports/sales` | query `from,to,customerId,productId,page,size,sort` -> `ReportPage<SalesReportRow>` | Snapshot de precios/descuentos/devoluciones; cost completeness separado. | page/size; intervalo max definido por versión API. |
| `GET /api/v1/reports/receipts` | query `from,to,method,page,size` -> `ReportPage<ReceiptReportRow>` | Efectivo/Yape por fecha de recepción, separar pagos y reembolsos. | page/size. |
| `GET /api/v1/reports/debts` | query `asOf,customerId,ageBucket,page,size` -> `ReportPage<DebtReportRow>` | Saldo deriva de ventas, asignaciones y devoluciones. | page/size. |
| `GET /api/v1/reports/purchases` | query `from,to,ingredientId,page,size` -> `ReportPage<PurchaseReportRow>` | Compras pagadas; fecha de compra. | page/size. |
| `GET /api/v1/reports/consumption` | query `from,to,ingredientId,recipeId,page,size` -> `ReportPage<ConsumptionReportRow>` | Movimientos/producción; costo incompleto marcado. | page/size. |
| `GET /api/v1/reports/production` | query `from,to,productId,state,page,size` -> `ReportPage<ProductionReportRow>` | Receta snapshot, yield, lotes, descartes/excedente. | page/size. |
| `GET /api/v1/reports/adjustments` | query `from,to,resourceType,resourceId,page,size,sort` -> `ReportPage<AdjustmentReportRow>` | Ajustes y compensaciones de inventario, actor/motivo/referencia. | page/size. |
| `GET /api/v1/reports/finished-inventory` | query `asOf,productId,lotId,page,size,sort` -> `ReportPage<FinishedInventoryRow>` | Existencia física/disponible por lote; no valorización oficial V1. | page/size. |
| `GET /api/v1/reports/gross-profit` | query `from,to,productId,page,size` -> `ReportPage<GrossProfitRow>` | Ganancia estimada; si COGS incompleto devuelve estado `INCOMPLETE`, no cifra exacta engañosa. Política de agregación T-10. | page/size. |
| `GET /api/v1/reports/products/performance` | query `from,to,mode=TOP_SELLING|NO_SALES,page,size` -> `ReportPage<ProductPerformanceRow>` | Cuenta ventas netas menos devoluciones; `NO_SALES` lista productos activos sin ventas en intervalo. | page/size. |
| `POST /api/v1/reports/exports` | `ReportExportRequest{reportType,filters,format}` -> `ExportJobView` | Solo PDF/Excel de reportes V1; generación async si aplica; export privado con permiso tenant y expiración. | 400/403/422; key. |
| `POST /api/v1/reports/monthly-close` | `MonthlyCloseRequest{year,month,calculationVersion,confirmation}` -> `MonthlyCloseView` | Owner; un cierre por mes; datos y corte por zona negocio; no reabre ni sobrescribe; correcciones posteriores siguiente período. | 400/404/409 `MONTH_ALREADY_CLOSED`/422; key+autorización si IA. |
| `GET /api/v1/reports/monthly-close/{year}/{month}` | -> `MonthlyCloseView` | Tenant y período cerrado. | 404. |

## Asistente IA

IA solo invoca herramientas explícitas; no SQL arbitrario ni acceso DB directo. Cada mensaje usuario cuenta una vez según `messageId`, incluso si es voz/seguimiento. Tools/procesos/notificaciones no cuentan. En 80 interacciones se informa aviso; la interacción 101 se rechaza; UI manual sigue disponible. Cómputo diario usa fecha local del negocio.

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `POST /api/v1/assistant/messages` | `AiMessageRequest` -> `AiMessageResponse{messageId,answer,toolSummaries,authorizationRequired,usage}` | Usuario autenticado; `messageId` único; cuota incrementa atómicamente solo al primer registro; contexto tenant; manual no se ve afectado. | 400/401/403/409 `MESSAGE_ID_CONFLICT`/429 `AI_DAILY_LIMIT_REACHED`; `messageId` idempotente. |
| `GET /api/v1/assistant/conversations` | query `state,page,size,sort` -> `PageResponse<ConversationView>` | Propias del tenant/usuario. | page/size. |
| `GET /api/v1/assistant/conversations/{id}` | query `page,size,before` -> `ConversationDetailView` | Propia; contenido sujeto a retención. | 404; page/size para mensajes. |
| `DELETE /api/v1/assistant/conversations/{id}` | -> `204` | Marca conversación eliminada; no borra acciones de dominio ni auditoría. | 404/409; naturalmente idempotente. |
| `GET /api/v1/assistant/usage` | -> `AiUsageView{localDate,used,limit,warningThreshold,remaining,resetAt,timeZone}` | Negocio actual. | 401/404. |
| `POST /api/v1/assistant/authorizations` | `AuthorizationCreateRequest` -> `AuthorizationView` | Muestra acción/recurso/payload exacto a usuario; usuario confirma específicamente; payload canónico/hash generado servidor. | 400/404/409/422; key. |
| `POST /api/v1/assistant/authorizations/{id}/approve` | `AuthorizationApproveRequest{confirmation,expectedPayloadHash}` -> `AuthorizationView` | Dueño autenticado; aprobación humana explícita; expira según propuesta T-05. | 404/409/410/422; key. |
| `POST /api/v1/assistant/tasks/{id}/resume` | `TaskResumeRequest{messageId}` -> `AiMessageResponse` | Relee estado de negocio y revalida autorización/stock; no reutiliza snapshot conversacional obsoleto. | 404/409/429; messageId idempotente. |
| `POST /api/v1/assistant/reports` | `AiReportRequest{messageId?,category,description}` -> `AiReportView` | No altera política de negocio; redactar PII innecesaria. | 400/401; key. |

## Notificaciones y administración

| Método / ruta | DTO entrada -> DTO salida | Validación / permiso | Errores; paginación / idempotencia |
|---|---|---|---|
| `GET /api/v1/notifications` | query `unread,type,page,size,sort` -> `PageResponse<NotificationView>` | Propias del usuario actual. | page/size. |
| `PATCH /api/v1/notifications/{id}/read` | `NotificationReadRequest{version}` -> `NotificationView` | Propia; estado idempotente. | 404/409. |
| `GET /api/v1/admin/businesses` | query `q,status,page,size,sort` -> `PageResponse<AdminBusinessView>` | Rol plataforma explícito; no expone ventas/ingredientes ni contenido comercial privado. | 401/403; page/size; acceso auditado. |
| `POST /api/v1/admin/businesses/{id}/suspend` | `AdminSuspendRequest{reason,authorizationId}` -> `AdminBusinessView` | Admin plataforma; motivo y before/after audit; autorización según política administrativa. | 403/404/409; key. |
| `POST /api/v1/admin/businesses/{id}/reactivate` | `AdminReactivateRequest{reason,authorizationId}` -> `AdminBusinessView` | Admin plataforma; auditado, scope limitado. | 403/404/409; key. |

## Códigos de error de dominio

| Code | HTTP | Uso |
|---|---:|---|
| `TENANT_RESOURCE_NOT_FOUND` | 404 | Recurso inexistente o fuera del tenant. |
| `UNIT_NOT_FOUND` | 404 | Unidad fuera del catálogo disponible. |
| `CATEGORY_ALREADY_EXISTS` | 409 | Ya existe una categoría con el mismo nombre normalizado en el tenant. |
| `POSSIBLE_DUPLICATE` | 409 | Ingrediente posiblemente duplicado; la creación requiere confirmación explícita. |
| `INSUFFICIENT_STOCK` | 409 | No alcanza stock físico disponible para reservar/consumir. |
| `CORRECTION_EXCEEDS_REMAINING_STOCK` | 409 | Una reducción de compra supera el remanente no reservado del lote de origen. |
| `IDEMPOTENCY_IN_PROGRESS` | 409 | Una solicitud equivalente aún no completó su transacción. |
| `IDEMPOTENCY_RESULT_EXPIRED` | 409 | El tombstone impide reejecutar, pero la respuesta original ya venció. |
| `INCOMPATIBLE_UNITS` | 422 | No existe conversión aprobada entre las unidades. |
| `CONVERSION_PRECISION_LOSS` | 422 | La conversión cae por debajo de la precisión de cantidad soportada. |
| `DISCRETE_UNIT_FRACTION` | 422 | La unidad discreta requiere cantidad entera. |
| `LOT_COST_INCOMPLETE` | 200 con flag / 422 solo si operación exige costo exacto | El stock puede usarse; reporte/costo se marca incompleto. |
| `INVALID_STATE_TRANSITION` | 409 | Estado no admite acción. |
| `AUTHORIZATION_REQUIRED` | 403 | Acción sensible necesita autorización específica. |
| `AUTHORIZATION_EXPIRED` | 410 | Aprobación ya no válida. |
| `IDEMPOTENCY_CONFLICT` | 409 | Clave reusada con payload diferente. |
| `AI_DAILY_LIMIT_REACHED` | 429 | IA excede cuota; operación manual disponible. |
| `BUSINESS_PAUSED` | 403 | Mutación nueva durante pausa. |
| `PAYMENT_OVERPAYMENT` | 422 | Asignación excede saldo. |
| `RETURN_LOT_MISMATCH` | 422 | Reingreso/reembolso refiere lote diferente al origen vendido. |
| `VERSION_CONFLICT` | 409 | Concurrencia optimista. |
| `CUSTOMER_POSSIBLE_DUPLICATE` | 409 | Solicitud aún no contiene confirmación explícita de duplicado. |
| `COST_INCOMPLETE` | 200 con flag | La consulta devuelve dato parcial debidamente marcado; no se inventa costo. |

## Gates pendientes de etapas posteriores

T-01, T-03 y T-05 a T-07, T-09 a T-16 de [decisiones-negocio-v1.md](./decisiones-negocio-v1.md); especialmente el contrato de reembolsos con saldo pendiente, adelantos de pedido antes de venta, almacenamiento MIME/tamaño, autorización IA, edición de precio en venta y consumo al cancelar producción en curso. Los gates de compras, unidades, ingredientes, inventario y reservas de Etapa 4 quedaron cerrados con las decisiones registradas. `DELETE /assistant/conversations` solo elimina conversación, no datos de negocio. No se incluyen endpoints V2 de proveedores, SUNAT, offline o importación Excel.

**Estado:** identidad/negocio, consulta DNI y la sección de unidades, categorías, ingredientes, inventario y compras quedan aprobadas para Etapas 3 y 4 con las decisiones registradas. La sección de recetas, moldes y producción fue implementada en V4. T-16 sigue pendiente: cancelar una producción iniciada retorna `409 CANCEL_STARTED_PRODUCTION_NOT_APPROVED` y no registra consumo parcial ni liberación. Productos vendidos, pedidos especiales, pagos y devoluciones siguen propuestos y no forman parte de esta etapa.
