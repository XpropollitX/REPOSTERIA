# Instrucciones del repositorio

## Alcance y fuentes

- Trabaja una etapa a la vez y limita cada cambio a la etapa autorizada por el usuario.
- Antes de cada etapa, inspecciona el estado real y lee las instrucciones y referencias pertinentes.
- El Documento Maestro define la intención funcional. El modelo de datos y los contratos API son propuestas sujetas a la revisión y aprobación indicada en la auditoría; no los conviertas en diseño definitivo antes de cerrar esa etapa.
- Si una instrucción reciente del usuario contradice un documento, prevalece la instrucción reciente y se registra el cambio.
- No inventes reglas, decisiones, documentos de referencia ni contratos ausentes. Conserva los documentos existentes.

## Límites de implementación

- No implementes etapas futuras automáticamente. Al terminar una etapa, informa cambios, verificaciones, pendientes y riesgos, y espera aprobación antes de avanzar.
- No crees entidades ni migraciones hasta que se aprueben el modelo de datos y los contratos API.
- El backend es responsable de reglas, permisos, cálculos, validaciones, transacciones y acceso a datos. No expongas entidades JPA directamente.
- Obtén el tenant del usuario autenticado; no confíes en un `tenantId` del cliente y respeta el aislamiento en cada acceso a datos.
- No agregues credenciales ni secretos al repositorio, documentación o logs. Usa variables de entorno para la configuración local.
- No publiques, despliegues ni contrates servicios.

## Verificación

- Ejecuta las verificaciones pertinentes a los cambios realizados. Informa fallos sin ocultarlos ni desactivar pruebas para hacerlas pasar.
- Revisa los efectos sobre seguridad, aislamiento por tenant, transacciones, concurrencia, idempotencia, auditoría y documentación cuando sean aplicables.
