# Estados, transiciones y flujos V1

## Reglas transversales

- Toda transición ocurre dentro de una transacción del backend; valida tenant, estado actual, versión, existencias, autorización e idempotency key.
- No se permite saltar transiciones ni alterar retrospectivamente snapshots. Los eventos ya confirmados se mantienen y las correcciones añaden eventos compensatorios.
- Los términos `confirmar`, `iniciar` y `completar` son acciones distintas. Reservar no equivale a consumir; crear pedido especial no equivale a venta entregada.
- Errores de transición `409 INVALID_STATE_TRANSITION`; conflicto de versión `409 VERSION_CONFLICT`; falta de stock `409 INSUFFICIENT_STOCK`; recurso fuera de tenant `404 TENANT_RESOURCE_NOT_FOUND`.
- Propietario autenticado es el actor de negocio en V1. Administrador de plataforma solo opera en rutas administrativas limitadas y auditadas, no tiene permiso general de lectura comercial.

## Máquinas de estado

### Negocio y cuenta

| Agregado | Estado inicial y transiciones válidas | Acciones/condiciones |
|---|---|---|
| Cuenta de usuario | `PENDIENTE_VERIFICACION -> ACTIVO -> BLOQUEADO -> ACTIVO`; `ACTIVO -> ELIMINACION_PENDIENTE -> ACTIVO` por cancelación dentro de ventana; vencida pasa a `DESACTIVADO` conforme política de retención. | Cinco fallos dentro de 15 minutos bloquean el login por 15 minutos. Reset password invalida todas las sesiones. El detalle de desbloqueo/retención legal permanece sujeto a política aprobada. |
| Negocio | `ACTIVO -> PAUSADO -> ACTIVO`; `ACTIVO/PAUSADO -> ELIMINACION_PENDIENTE`; `ACTIVO/PAUSADO -> SUSPENDIDO` solo admin con motivo. | Pausado permite consultas históricas; bloquea mutaciones nuevas y IA. Suspensión no concede acceso comercial al admin. Eliminar espera 30 días y puede cancelarse durante espera. |
| Verificación/2FA | `PENDIENTE -> USADA`; `PENDIENTE -> EXPIRADA/REVOCADA`. | OTP válido 5 min; máximo 5 solicitudes por usuario/canal en 15 min y cooldown de reenvío de 60 s. Emitir otro challenge del mismo propósito invalida el anterior. Recovery code una vez. |
| Sesión | `ACTIVA -> REVOCADA/EXPIRADA`. | Expira tras 7 días de inactividad o 30 días absolutos; máximo dos sesiones/dispositivos simultáneos. En tercer dispositivo el usuario elige cuál cerrar. No se crea una tercera sesión antes de revocar una previa. |

### Ingredientes, inventario, compra e idempotencia

| Agregado | Estado/transición | Acciones y efecto |
|---|---|---|
| Ingrediente/categoría | `ACTIVO <-> INACTIVO`. | No se borra si tiene historia; unidad/categoría no se cambia retroactivamente. |
| Lote ingrediente | `DISPONIBLE -> AGOTADO` derivado por saldo físico; no es transición manual. | Saldo = sumatoria del ledger; fecha FIFO estable. Costo desconocido sigue nulo y propaga incompleto. |
| Reserva insumos | `ACTIVA -> CONSUMIDA` al completar producción; `ACTIVA -> LIBERADA` al cancelar antes de consumo. | Una vez terminada no se reabre. Error/ajuste tras consumo usa movimiento compensatorio ligado al lote original. Reserva expiración no está aprobada; no liberar automáticamente por tiempo sin política. |
| Compra | La compra permanece `REGISTRADA`; `correcciones_compras` registra eventos de corrección append-only. | Compra queda pagada al crear. No se elimina ni se cambia precio histórico consumido; solo saldo remanente se compensa con movimientos referenciados a la corrección. Requiere motivo y autorización humana para IA. |
| Movimiento ingrediente | No tiene edición/borrado. | Corrección es nuevo movimiento reverso/compensatorio con referencia al evento original, lote y actor/motivo. |
| Idempotency record | `IN_PROGRESS -> COMPLETED` o `FAILED_RETRYABLE/FAILED_FINAL`. | Commit de dominio e idempotency response atómicos. Si falla transacción, no aparentar éxito ni dejar un resultado de éxito persistido. Misma clave/hash reproduce respuesta; hash distinto conflicto. |

### Receta, producción, lote terminado y descarte

| Agregado | Transiciones válidas | Acciones/condiciones |
|---|---|---|
| Receta | `ACTIVA <-> INACTIVA`; cada edición material crea `recetas_versiones(n+1)`. | Versiones usadas por producción inmutables. IA no altera receta/moldes automáticamente. |
| Plan de producción | `CALCULADO -> ACEPTADO` implícito al confirmar con `planHash` vigente; `CALCULADO -> EXPIRADO` por cambio de datos/ventana. | Cálculo determinista: menos tandas; desempate menor excedente. Un plan no reserva. Confirmación vuelve a calcular disponibilidad y persiste snapshot. |
| Producción | `BORRADOR/PLANIFICADA -> CONFIRMADA -> INICIADA -> COMPLETADA`; `CONFIRMADA -> CANCELADA`; `INICIADA -> COMPLETADA`, `INICIADA -> CANCELADA_CON_CONSUMO_PARCIAL` (propuesta T-16), o `INICIADA -> CORREGIDA_PARCIALMENTE`; no cancelar completa tras ventas/descartes. | `CONFIRMADA` reserva FIFO por lotes; `INICIADA` revalida reserva; completar consume reserva reconciliada y crea lote(s) de producto terminado incluyendo excedente. Cancelación pre-inicio libera reserva. Cancelación después de iniciar debe registrar ingrediente realmente usado y liberar remanente o bloquearse; política T-16 pendiente. |
| Corrección producción | `SOLICITADA -> APLICADA/RECHAZADA`; un evento final por petición. | Valida vendido+descartado+disponible; corrige solo unidades aún disponibles; crea movimiento(s) negativo(s) ligado(s) a lote original y auditoría before/after. Se autoriza explícitamente si la inicia IA. |
| Lote producto terminado | Saldo derivado `DISPONIBLE -> PARCIAL -> AGOTADO`. | Entradas vienen de producción/reingreso apto; salidas venta/descarte/corrección; devolución apta reingresa solo lote original. |
| Unidad física fraccionable | `INTACTA -> PARCIAL -> AGOTADA`. | Venta entera consume una unidad intacta completa de un lote. Venta de porciones puede consumir FIFO de unidades/lotes distintos; una porción no restaura la unidad a intacta. |
| Descarte | `REGISTRADO` (terminal). | Motivo y cantidad requeridos; movimiento reduce stock en lote. Si producto no se descarta físicamente todavía, no puede declararse movimiento final; la política de aprobación visual está fuera del backend. |

### Pedido especial, venta, pago, devolución y reembolso

| Agregado | Transiciones válidas | Acciones/condiciones |
|---|---|---|
| Pedido especial | `PENDIENTE_PRODUCCION -> EN_PRODUCCION -> LISTO_PARA_ENTREGA -> ENTREGADO`; `PENDIENTE_PRODUCCION -> CANCELADO`; `EN_PRODUCCION/LISTO_PARA_ENTREGA -> CANCELACION_EN_REVISION -> CANCELADO` si se resuelve disposición. | Puede existir con faltante de ingredientes, pero no puede iniciar hasta reservar. Se asocia a nueva producción. Al entregar, crea/activa venta y descuenta producto terminado. Entrega solo dentro de cantidad acordada o tras cambio aceptado. Cancelar en producción en curso debe resolver consumo real de ingredientes (T-16). |
| Pago de pedido especial | `RECIBIDO -> ASIGNADO_A_PEDIDO -> REASIGNADO_A_VENTA` al entregar; `RECIBIDO -> REEMBOLSADO` al cancelar conforme regla. | La reasignación se registra mediante reversión de asignación al pedido y nueva asignación a venta, no edita el recibo original. No sobrepago; el adelanto no crea una venta entregada. Semántica de reporte de adelanto requiere T-14. |
| Venta normal | `REGISTRADA_PENDIENTE_PAGO -> PARCIALMENTE_PAGADA -> PAGADA`; además `REGISTRADA/PARCIALMENTE_PAGADA/PAGADA -> PARCIALMENTE_DEVUELTA -> DEVUELTA_TOTAL`; anulación crea evento relacionado, no borra venta. | Registro descuenta stock en misma transacción; cliente obligatorio; pago puede aplicarse después. No sobrepago. |
| Asignación pago | `ACTIVA -> REVERTIDA` por evento compensatorio. | Cobro recibido no implica asignación automática si cliente tiene varias ventas; usuario elige venta. Lock para impedir carreras. |
| Devolución | `SOLICITADA -> ACEPTADA/RECHAZADA`; aceptada puede ser parcialmente apta/no apta por línea. | Reembolso monetario; el importe y cantidad acumulados no exceden lo vendido/pagado neto; apto vuelve al lote/unidad de origen. V1 no crea crédito. |
| Reembolso | `PENDIENTE -> PAGADO` o `FALLIDO`; `PAGADO` terminal. | Registro after confirmation del backend/proceso de pago manual; no afirmar pagado antes de su registro. Medio efectivo/Yape, política después de cancelación ya iniciada aún pendiente. |
| Cliente | `ACTIVO -> INACTIVO`; coincidencia no es transición. | Duplicado nominal/celular solo advierte; usuario decide crear otro. |

### IA, archivos, reportes y cierre

| Agregado | Transiciones válidas | Acciones/condiciones |
|---|---|---|
| Autorización IA | `PENDIENTE -> APROBADA -> CONSUMIDA`; `PENDIENTE/APROBADA -> EXPIRADA/REVOCADA`; denegada terminal. | Hash acción+payload+recurso+tenant+usuario; un solo uso; al consumir revalida estado real y permisos. La duración exacta está propuesta en T-05. |
| Mensaje/cuota IA | `RECIBIDO -> PROCESADO/ERROR`; contabilización `0 -> 1` una vez por `messageId`. | Operación atómica por negocio+fecha local. Mensajes texto/voz/seguimiento cuentan; herramienta interna, retry de transporte, proceso y notificación no cuentan. 80 avisa; 100 máximo; manual continúa. |
| Tarea IA | `ACTIVA -> EN_ESPERA -> REANUDADA -> COMPLETADA/CANCELADA/EXPIRADA`. | Al reanudar consultar backend; no reutilizar datos/stock/precios de contexto viejo. |
| Archivo | `SUBIENDO -> DISPONIBLE -> PENDIENTE_BORRADO -> BORRADO` o `FALLIDO`. | Descarga autorizada por tenant y recurso; confirmar tipo de contenido, hash y tamaño; URL privada/temporal solo después de autorización. Límites y retención T-03. |
| Exportación reporte | `SOLICITADA -> GENERANDO -> DISPONIBLE/ERROR -> EXPIRADA`. | Artefacto privado; validar tenant y autorización en cada descarga; no incluir otro tenant. |
| Cierre mensual | `ABIERTO -> CERRADO` (terminal). | Cierra período de negocio, captura snapshot, hash y versión de cálculo. Corrección posterior se fecha en siguiente período; nunca reescribe/reabre cierre. |

## Matriz de autorización humana para operaciones iniciadas por IA

“Autorización” significa aprobación explícita específica al usuario, tenant, acción, recurso y hash del payload; no basta con permiso general. El usuario vuelve a ver los cambios exactos y la IA no puede ampliar el payload aprobado.

| Acción propuesta | Requiere aprobación humana |
|---|---|
| Consulta de inventario, reportes o estado; plan read-only | No, sujeto a permisos/tenant/cuota. |
| Crear borrador/receta o cliente nuevo sin mutación sensible | Confirmación UX ordinaria si el usuario no dio una instrucción inequívoca; duplicado muestra advertencia. Regla exacta de IA para transacciones no sensibles a confirmar. |
| Ajuste positivo/negativo de inventario, inventario inicial | Sí, con cantidad/lote/motivo. |
| Corregir compra/precio/stock registrado | Sí, impacto antes/después. |
| Confirmar producción con reserva de insumos | Sí, mostrar plan, faltantes, tandas/excedente y stock a reservar. |
| Cancelar/corregir producción tras inicio, descartar producto | Sí, mostrar unidades no disponibles y compensación. |
| Crear venta/pedido y tomar pago | Mostrar confirmación de resumen y monto; pago/asignación sensibles requieren autorización específica cuando se invoquen por IA. |
| Cancelar venta, aceptar devolución/reembolso, cancelar pedido especial ya iniciado | Sí, monto, método, cantidad y lote de origen explícitos. |
| Cancelar pedido antes de producción | Sí, devolución completa del adelanto y consecuencias. |
| Pausar negocio, modificar identidad/configuración de seguridad, eliminación de cuenta | Sí. |
| Crear cierre mensual o exportar datos privados | Sí, confirmar período/destinatario/formato; cierre irreversible. |
| Cambiar receta/versiones, precios de presentación o permisos | Confirmación explícita del nuevo valor y snapshot resultante; no cambiar historia. |

El catálogo definitivo debe aprobarse con T-09. Para UI manual se exigen validaciones de formulario y confirmación de operaciones destructivas, pero no se duplica un diálogo si una confirmación reciente ya está ligada exactamente al payload.

## RLS y aislamiento

Decisión base: tenant se obtiene del principal autenticado, cada operación filtra el tenant, y claves compuestas impiden relaciones cruzadas. Recomendación V1: RLS desactivado; no es requisito para aprobar el contrato lógico. Solo evaluar habilitación integral con rol no owner/no `BYPASSRLS`, `SET LOCAL` tenant dentro de transacción, contexto limpio en pooling, tratamiento de conexiones async y pruebas positivas/negativas con dos tenants. Nunca habilitar solo algunas tablas ni confiar solo en RLS.

## Reglas de redondeo que faltan

La precisión base/`HALF_UP` está aprobada, pero puntos de redondeo y residuos requieren T-06/T-07:

1. Importes por línea se redondean a 2 decimales una sola vez en el punto contractual; header = suma exacta de líneas.
2. Descuento general prorrateado sobre base elegible; propuesta: método de mayores residuos a centavo, empate por UUID estable, de modo que suma de asignaciones = descuento original.
3. La devolución parcial usa el importe neto snapshot por unidad devuelta, no precio actual; reembolso acumulado se limita a cobro neto recibido.
4. Conversión de cantidades mantiene precisión interna y almacena cantidad base a 3 decimales; factor de conversión de hasta 9 decimales es propuesta, modo de redondeo/merma por redondeo está pendiente.
5. Costo por lote a 6 decimales; costo total de transacción a 2 decimales; cualquier ingrediente de costo desconocido implica incompletitud aunque otros costos se conozcan.

## Preguntas que bloquean congelar transiciones

- ¿El adelanto de pedido especial se reporta como “dinero recibido” antes de la entrega y cómo se muestra la deuda antes/después de convertir pedido en venta? Ver T-14.
- Si una producción ya inició y se cancela, ¿quién decide importe/método de reembolso, permite reembolso cero/parcial y qué pasa con producto ya elaborado?
- ¿Cancelación de una venta pagada reembolsa en uno de los medios V1 o se permite efectivo/Yape independientemente del método recibido?
- ¿Se exige que la cantidad de devolución alcance una unidad de presentación completa o se devuelven porciones?
- ¿Qué interacciones del asistente pueden ejecutar operaciones rutinarias sin autorización adicional? La matriz anterior es recomendación de seguridad, no reemplaza definición UX completa.
- ¿Los estados de verificación, eliminación y retención de identidad satisfacen requisitos legales aplicables?

**Estado:** máquinas de estado y efectos están definidos como propuesta verificable. Los estados de reembolso/cancelación iniciada y las decisiones listadas requieren aprobación antes de considerar congelados los contratos.
