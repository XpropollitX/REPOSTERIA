# Flujos de aceptación V1

## Convenciones para ejecutar

- Estos son casos de aceptación de backend/DB y contrato; no requieren UI, IA proveedor real ni base de datos configurada en esta etapa. Se automatizarán en tests JUnit/Mockito/containers después de aprobar diseño.
- Cada prueba mutante usa claves idempotentes distintas por operación; repetir la misma clave/payload debe reproducir el resultado sin un segundo movimiento, cobro, reserva o conteo de cuota.
- Salvo cuando se prueba aislamiento, cada objeto pertenece al tenant autenticado `A`. El tenant jamás viene del body.
- Para pruebas de dinero se usa PEN y valores de prueba explícitos; redondeo de residuo se etiqueta como pendiente T-06/T-07.
- Evidencia mínima por flujo: respuesta/estado, registros de auditoría, ledger, snapshots y conteo antes/después; ninguna respuesta de éxito antes de commit.

## A-01 - Compra crea lotes y movimientos por detalle

**Dado**
- Tenant A activo y un ingrediente “Harina” con unidad de inventario kg.
- Saldo inicial cero.
- Compra de dos detalles válidos pagada completa: 5 kg de harina y 2 kg de azúcar; costos de prueba conocidos.

**Cuando** el propietario registra la compra con una clave idempotente.

**Entonces**
1. Se crea una cabecera de compra pagada y dos detalles inmutables con cantidad/unidad/precio originales.
2. Se crean exactamente dos lotes, uno por detalle, vinculados a su ingrediente y a la línea correspondiente.
3. Cada lote tiene un único movimiento positivo con referencia a la compra/detalle.
4. El saldo derivado de cada ingrediente coincide con la suma de lotes y movimientos.
5. Repetir misma clave/hash devuelve la misma compra y no crea lotes/movimientos extra.
6. Misma clave con cuerpo diferente da 409 y no altera datos.
7. Datos no pueden referenciar ingredientes de otro tenant.

## A-02 - FIFO por lote, costo desconocido y stock insuficiente

**Caso FIFO**
- Crear lote inicial antiguo con 2 kg de costo desconocido y lote posterior con 5 kg de costo conocido.
- Reservar/consumir 3 kg para una producción: primero se asignan 2 kg del lote antiguo y luego 1 kg del posterior.
- Los movimientos negativos y snapshots referencian ambos lotes; costo derivado se marca incompleto, costo desconocido permanece NULL y no se sustituye por cero.
- Saldo físico resultante es 4 kg; disponibilidad descuenta reservas activas de otros trabajos.

**Caso insuficiente**
- Dado saldo físico 4 kg, reservas activas 1 kg y operación que requiere 4 kg.
- Al confirmar, retorna `INSUFFICIENT_STOCK`; no se crea reserva parcial, producción confirmada, consumo ni movimiento.
- La transacción deja estado original intacto y stock nunca negativo.

**Concurrencia**
- Lanzar dos confirmaciones simultáneas que individualmente requieren el saldo completo de un mismo lote.
- Exactamente una confirma y reserva; la otra ve conflicto/faltante. No hay doble reserva ni saldo disponible negativo.

## A-03 - Plan determinista y finalización de producción

**Dado** una receta-version fija, rendimiento, inventario suficiente y moldes con capacidades/cantidad simultánea conocidas.

**Cuando**
1. Se solicita plan para una cantidad objetivo.
2. Se repite el cálculo con el mismo estado/snapshot.
3. El propietario acepta y confirma el plan con hash de plan vigente.
4. Producción inicia y finaliza reportando cantidades reales.

**Entonces**
- Mismo input/estado produce mismo número de tandas; se elige menos tandas y empate por menor excedente.
- Moldes se reutilizan en tandas consecutivas y no se excede capacidad simultánea física.
- Plan preview no cambia stock; confirmar revalida disponibilidad y crea reservas FIFO por lote.
- Cambiar receta/version/stock después del preview invalida hash o devuelve conflicto; no se ejecuta plan obsoleto.
- Iniciar conserva versión exacta de receta y snapshots de ingredientes/lotes/costos.
- Completar convierte reservas en consumos físicos exactamente una vez, crea lote terminado y marca costo incompleto si cualquier costo de ingrediente lo era.
- Reintento idempotente no consume otra vez.
- Cancelar antes del inicio libera toda la reserva sin ledger de consumo. Cancelar ya iniciada exige resolver T-16: cantidades físicas usadas deben registrarse contra lotes reservados y solo el remanente se libera, o la transición se rechaza; nunca se restaura ingrediente físicamente usado.

## A-04 - Excedente y descarte por lote

**Dado** producción solicitada para 10 unidades y resultado real de 12 (excedente permitido).

**Cuando** termina y luego se descartan 2 unidades del lote terminado con motivo.

**Entonces**
- Lote inicia con 12 unidades; excedente 2 queda disponible para venta.
- Descarte exige cantidad positiva/motivo y genera evento/movimiento negativo en ese lote exacto.
- Saldo final de lote es 10; reporte conserva cantidad inicial, excedente y descarte.
- Intentar descartar más que disponible retorna 409 y no agrega movimiento.
- Repetir solicitud con misma clave no duplica descarte.

## A-05 - Venta normal y atribución por lote

**Dado** cliente obligatorio y producto terminado disponible en dos lotes FIFO; una línea de venta de porciones puede usar porciones de ambos lotes.

**Cuando** se registra la venta.

**Entonces**
- Server valida cliente y saldo; toma FIFO y persiste una asignación de origen por cada lote/unidad física consumida.
- El movimiento negativo de producto, detalle, cantidad base, precio/descuento snapshot y respuesta se confirman atómicamente.
- No se permite sobreventa concurrente; cliente de otro tenant se reporta como `404`.
- Venta de torta entera solo se acepta desde una unidad física intacta de un lote de producción. No se ensamblan porciones de lotes distintos.
- Venta normal no puede iniciarse contra producto en producción aún no completada.
- Precio de línea queda como snapshot; el cliente no impone un precio. Si se permite override del propietario, requiere aplicar la política T-15 antes de aceptarlo.

## A-06 - Pedido especial: anticipo, producción, entrega y cancelación

### Registrar y producir

**Dado** pedido especial con cliente, torta entera y fecha de entrega, aunque falten ingredientes.

**Cuando** se registra pedido y el cliente abona una parte.

**Entonces**
- Pedido queda `PENDIENTE_PRODUCCION`; anticipo es pago recibido asignado al pedido, no venta entregada.
- Puede persistirse sin stock suficiente; reporte de faltante/alerta de mínimo se muestra.
- Intento de iniciar producción sin stock falla sin reserva/consumo.
- Al reponer ingredientes y volver a solicitar producción, se vuelve a leer inventario actual; se crea producción nueva y se reserva FIFO.
- Al completar producción se liga lote nuevo al pedido; al entregar se crea/activa venta, descuenta producto terminado una vez y migra asignación de adelanto mediante eventos sin duplicar ingreso.

### Cancelar antes del inicio

**Dado** pedido con adelanto y sin producción iniciada.

**Cuando** owner cancela.

**Entonces** pedido queda cancelado, se registra reembolso total del adelanto como evento monetario, no saldo a favor, no producción/consumo; repetición no duplica reembolso.

### Cancelar después del inicio

**Dado** pedido con producción iniciada o completada.

**Cuando** owner solicita cancelación.

**Entonces**
- No se acepta cancelación automática ni borrado; requiere decisión humana de monto/método de reembolso.
- El reembolso no supera pagos recibidos netos.
- Unidades producidas vendidas/descartadas se conservan; solo disponibilidad restante puede compensarse.
- El pedido, producción, auditoría y movimientos previos siguen visibles.

> La selección de reembolso tras inicio y la semántica contable del anticipo aún requieren aprobación (T-07/T-14); esos subcasos verifican invariantes, no el importe exacto.

## A-07 - Pago parcial y asignación manual a venta

**Dado** un cliente con dos ventas pendientes diferentes y un pago entrante en efectivo/Yape.

**Cuando** el usuario selecciona la venta destino y aplica el pago.

**Entonces**
- El pago registra importe, método, fecha, actor y referencia opcional; la asignación identifica la venta elegida.
- Otra venta del cliente no se reduce automáticamente.
- Pago mayor al saldo elegido falla con `PAYMENT_OVERPAYMENT`; no crea pago parcial oculto.
- Dos pagos concurrentes sobre la misma deuda no sobreasignan saldo.
- Corrección/reversión conserva recibo original y crea compensación auditada.
- Resumen de deuda concilia suma de cobros activos y reembolsos.

## A-08 - Devolución, reembolso y reingreso al lote original

**Dado** venta de unidades asignadas a un lote específico, con parte físicamente apta y parte no apta.

**Cuando** el owner registra devolución y monto de reembolso permitido.

**Entonces**
- Cada línea declara cantidad, aptitud y lote/unidad de origen; si el lote no corresponde a la asignación de venta, error `RETURN_LOT_MISMATCH`.
- Cantidad acumulada devuelta no supera cantidad vendida menos devoluciones previas.
- Apto genera movimiento positivo únicamente en lote original; no apto no reingresa.
- Reembolso monetario queda separado del movimiento de inventario; no se genera crédito a favor.
- Reembolso no supera pago recibido neto todavía no reembolsado.
- Reintento idempotente no duplica reembolso ni stock.

## A-09 - Descuento general y devolución parcial

**Dado** venta con más de una línea, descuento por línea en una y descuento general en cabecera.

**Cuando** el backend distribuye el descuento general, registra la venta y más tarde se devuelve una parte de una línea.

**Entonces**
- Snapshot conserva descuento de línea, monto general prorrateado por línea, total final y precio de cada línea; suma de líneas redondeadas coincide exactamente con cabecera.
- Cambio posterior del precio o descuento de catálogo no altera venta.
- Devolución parcial calcula valor desde snapshot de la unidad devuelta, no precio actual; no excede pago neto recibido.
- Se verifica el caso de residuo sub-centavo y desempate estable según algoritmo aprobado T-06; mientras no esté aprobado, resultado esperado es bloqueo de aprobación, no aceptar una cifra inventada.
- No se permite descuento global superior al subtotal ni doble aplicación no confirmada (T-06 pendiente).

## A-10 - Aislamiento multi-tenant por acceso y relaciones

**Dado** tenants A y B con clientes, ingredientes, ventas y lotes cuyos IDs existen en ambos.

**Cuando**
1. Usuario de A solicita detalle de recurso B.
2. Usuario de A intenta crear venta que referencia cliente, producto, lote o receta de B.
3. Usuario de A manipula ID en route, query, payload, autorización IA o exportación.

**Entonces**
- Reads y writes de B no son visibles; respuesta uniforme `404 TENANT_RESOURCE_NOT_FOUND` para evitar enumeración.
- FK compuesta rechaza una relación cruzada incluso si una capa de servicio omitiera filtro.
- No se escribe movimiento parcial, response cache, file, auditoría tenant errónea o resultado de exportación en B.
- Intento queda auditado de forma segura sin filtrar secreto/PII.
- Pruebas paralelas no reutilizan tenant context en conexión pooled/transacción.
- RLS permanece apagado en esta aceptación; si se propone habilitar, se agrega suite explícita bajo rol no owner/no bypass y `SET LOCAL`.

## A-11 - Cuota diaria IA y continuidad manual

**Dado** negocio con zona horaria configurada y contador local diario.

**Cuando**
- Se procesan mensajes de usuario hasta interacción 80, 100 y se intenta la 101.
- Herramientas internas se invocan varias veces para responder a un mensaje.
- Se reintenta el mismo `messageId` tras timeout.
- Cambia fecha a medianoche local; usuario también intenta módulo manual al límite.

**Entonces**
- En 80 se informa aviso; mensajes 1..100 pueden procesarse; 101 recibe 429 sin ejecutar herramienta.
- Un mensaje de texto, voz o seguimiento cuenta una interacción cada uno; tools/proceso/alerta no suman aparte.
- Mismo `messageId` y hash se reproduce y cuenta una vez; hash distinto mismo ID da conflicto.
- Fecha siguiente en la zona del negocio inicia cuota nueva.
- En límite, operación manual disponible sigue funcionando.
- Dos solicitudes concurrentes no admiten más de 100 interacciones.

## A-12 - Cierre mensual fijo y corrección posterior

**Dado** ventas, pagos, compras, consumo, producción y ajustes fechados dentro de un mes de negocio.

**Cuando** owner cierra mes y luego corrige una compra/venta con efecto económico.

**Entonces**
- Un único cierre por tenant/año/mes contiene período, zona, versión de cálculo, snapshot de reportes y hash.
- Repetir mismo cierre idempotente devuelve snapshot original; una segunda solicitud distinta no lo sobrescribe (`409 MONTH_ALREADY_CLOSED`).
- Corrección posterior conserva before/after, operación original y compensación en período siguiente.
- Snapshot y hash de cierre cerrado no cambian.
- Reporte del siguiente período muestra ajuste compensatorio, no reescribe resultado cerrado.
- Fallo antes del commit no deja cierre parcial.

## Cobertura mínima de consistencia

Los casos A-01..A-12 también deben comprobar: claves únicas por tenant, FK compuestas, `NUMERIC` sin conversión binary float, append-only en ledger/auditoría, mensajes de error sanitizados, transacción atómica y ausencia de éxito antes del commit. Las pruebas de carreras de A-02, A-05, A-07 y A-11 son bloqueantes para la aceptación de V1.

## A-13 - Consulta de DNI durante registro

**Dado** que el usuario inicia el registro público y conoce un DNI de 8 dígitos.

**Cuando** solicita la consulta y el proveedor simulado encuentra el registro.

**Entonces** el backend devuelve nombres y apellidos sin devolver el DNI completo ni secretos; la pantalla permite revisar y modificar los datos antes de enviarlos junto al registro manual.

**Casos de respaldo**
- DNI con formato distinto a 8 dígitos retorna `400 INVALID_DNI_FORMAT`.
- DNI inexistente retorna `404 DNI_NOT_FOUND`.
- Datos incompletos o inválidos permiten continuar manualmente.
- Servicio no configurado o token ausente retorna `503 DNI_LOOKUP_UNAVAILABLE` y no bloquea el registro.
- Token rechazado por Factiliza retorna `401 DNI_LOOKUP_INVALID_TOKEN`.
- Cuota mensual o rate limit retorna `429 DNI_LOOKUP_QUOTA_LIMITED`.
- Timeout retorna `504 DNI_LOOKUP_TIMEOUT`.
- Error externo retorna `502 DNI_LOOKUP_EXTERNAL_ERROR`.
- Respuesta inválida retorna `502 DNI_LOOKUP_INVALID_RESPONSE` y no bloquea el registro.
- La décima consulta válida por combinación IP+DNI queda dentro del límite; la siguiente durante la ventana de 15 minutos retorna `429 DNI_LOOKUP_RATE_LIMITED`.
- Las pruebas usan un cliente simulado y nunca llaman al proveedor real ni requieren credenciales reales.
