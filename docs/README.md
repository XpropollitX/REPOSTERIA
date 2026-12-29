# Documentación de Gestión de Repostería

## Referencias originales

Los DOCX de referencia proporcionados por el usuario permanecen en la raíz del proyecto:

- [Documento Maestro](../Documento_Maestro_Reposteria.docx)
- [Modelo de Datos PostgreSQL V1](../Modelo_Datos_PostgreSQL_V1.docx)
- [Contratos API V1](../Contratos_API_V1.docx)
- [Auditoría de Coherencia y Modelo de Datos](../Auditoria_Coherencia_y_Modelo_Datos.docx)

No se modificaron ni sustituyeron por los artefactos de diseño.

## Artefactos de Etapa 2 y decisiones aprobadas por etapa

1. [Decisiones de negocio y diseño V1](./decisiones-negocio-v1.md): decisiones aprobadas y preguntas pendientes; B-24 a B-28 registran acuerdos de Etapa 4.
2. [Diccionario de datos PostgreSQL V1](./diccionario-datos-v1.md): secciones 1 y 2 aprobadas e implementadas en V1–V3; secciones posteriores siguen propuestas.
3. [Contratos API V1](./contratos-api-v1.md): contratos aprobados de identidad y Etapa 4; producción y dominios siguientes siguen propuestos.
4. [Estados y flujos V1](./estados-y-flujos-v1.md): transiciones, cancelaciones, autorizaciones IA y reglas de aislamiento para el alcance correspondiente.
5. [Aceptación V1](./aceptacion-v1.md): flujos paso a paso y criterios observables para pruebas.
6. [Cobertura de auditoría V1](./cobertura-auditoria-v1.md): trazabilidad de hallazgos P0/P1 y aclaraciones de la auditoría.

La consulta automática de DNI para completar nombres durante el registro fue movida de V2 a V1 por instrucción posterior aprobada. El backend integra Factiliza mediante documentación pública: el proveedor usa datos de fuentes públicas y no se presenta como conexión directa con RENIEC. Las pruebas usan clientes simulados y no requieren credenciales reales. El DNI no se duplica ni se usa como contraseña.

La Etapa 5 incorpora en el backend recetas, versiones, detalles opcionales, moldes, planificación, reservas, consumos y lotes terminados según los contratos y el diccionario ya registrados. No se implementan ventas, pedidos especiales ni pagos. La cancelación después de iniciar queda bloqueada por T-16 hasta que exista aprobación específica.

Los DOCX originales se conservan sin cambios. Sus propuestas no se tratan como aprobadas por sí solas: prevalecen las decisiones posteriores del usuario, registradas por etapa. La aprobación de las secciones 1 y 2 no autoriza a implementar los dominios de las etapas siguientes.
