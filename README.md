# Gestión de Repostería

Plataforma web multi-tenant para administrar negocios de repostería. El stack objetivo documentado es Java/Spring Boot, Maven, Spring Security, JPA/Hibernate, PostgreSQL, Angular, Bootstrap y SCSS.

## Estado del repositorio

Las Etapas 3 y 4 implementan en `backend/` identidad multi-tenant y el dominio de unidades, categorías, ingredientes, inventario, compras y reservas internas de insumos. JPA/Hibernate persiste identidad; `JdbcClient` implementa las operaciones transaccionales del inventario. Producción y los demás dominios, además de `frontend/`, permanecen reservados para etapas posteriores.

Como extensión aprobada de V1, el registro cuenta con una consulta pública de DNI mediante el backend usando Factiliza como proveedor. Factiliza procesa datos de fuentes públicas y no se describe como una conexión directa con RENIEC. El plan gratuito anunciado ofrece 100 consultas al mes y puede cambiar.

## Estado de Etapa 5

El backend incluye el paquete inicial de recetas, versiones, moldes, planificación y producción definido por los contratos existentes. Cancelar una producción después de iniciarla está bloqueado mientras T-16 permanezca pendiente. La migración V4 creó las tablas propuestas; Docker/Testcontainers no estuvo disponible en esta verificación, por lo que las pruebas con PostgreSQL 16 de la Etapa 5 quedaron marcadas como omitidas por infraestructura.

Variables requeridas: `DNI_LOOKUP_BASE_URL=https://api.factiliza.com` y `DNI_LOOKUP_API_KEY`. Sin token la consulta queda deshabilitada y el registro manual sigue habilitado. Angular consumirá el endpoint en la Etapa 8; no forma parte de esta implementación.

La respuesta de consulta usa `Cache-Control: no-store` para evitar que nombres y apellidos sean conservados por caché de navegador o proxy.

## Documentos de referencia disponibles

- [Documento Maestro](./Documento_Maestro_Reposteria.docx): alcance funcional, reglas, arquitectura y diseño.
- [Modelo de Datos PostgreSQL V1](./Modelo_Datos_PostgreSQL_V1.docx): propuesta de modelo y restricciones; requiere revisión técnica antes de implementarse.
- [Contratos API V1](./Contratos_API_V1.docx): catálogo inicial; los DTO y contratos definitivos deben cotejarse con el modelo aprobado.
- [Auditoría de Coherencia y Modelo de Datos](./Auditoria_Coherencia_y_Modelo_Datos.docx): hallazgos, decisiones pendientes y secuencia recomendada.

La auditoría original identificó decisiones pendientes del modelo y los contratos. Las aprobaciones posteriores cerraron únicamente identidad/negocio (Etapa 3) e inventario/compras (Etapa 4), como se registra en la documentación de `docs/`. El modelo cita `AUDITORIA_COHERENCIA_MODELO_API.docx`; ese nombre no coincide con el documento de auditoría presente y queda señalado para cotejo, sin modificar la fuente.

La documentación y el estado de aprobación por etapa están en [docs/README.md](./docs/README.md). Las decisiones y contratos de Etapas 3 y 4 se registran allí; las propuestas de producción y etapas posteriores no se consideran decisiones cerradas.

## Estructura inicial

- `docs/`: decisiones, diccionario, contratos, flujos y criterios de aceptación; los DOCX de referencia existentes se conservan en la raíz.
- `backend/`: aplicación Java/Spring Boot, migraciones Flyway y pruebas.
- `frontend/`: espacio reservado para la aplicación Angular.

## Backend

El backend usa Maven, Java 21 y Spring Boot 4.2.1. Los perfiles son `local` (predeterminado), `test` y `prod`. El perfil local toma URL/usuario/contraseña de `DB_URL`, `DB_USERNAME` y `DB_PASSWORD`; solo tiene valores sugeridos no secretos para URL y usuario. `DB_PASSWORD` debe existir en el entorno.

Local habilita Flyway (incluida la migración V3 de Etapa 4) y permite Hibernate `ddl-auto=update`. `prod` usa Flyway y `ddl-auto=validate`; DB_URL, DB_USERNAME y DB_PASSWORD son obligatorios. `test` usa PostgreSQL `reposteria_test` o las variables `DB_TEST_URL`, `DB_TEST_USERNAME` y `DB_TEST_PASSWORD`; las pruebas de integración sobrescriben estas propiedades con PostgreSQL Testcontainers. Los endpoints Actuator expuestos se limitan a salud; el perfil local expone además `info`.

El cifrado de payload temporal del outbox de email requiere `OUTBOX_ENCRYPTION_KEY` (clave Base64 de 32 bytes). La configuración SMTP, si se habilitan flujos de email, usa `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD` y `MAIL_FROM`. No guardes estas credenciales ni claves en Git.

**Verificación de Etapas 3 y 4:** `backend\mvnw.cmd clean test` pasa con 41 pruebas, incluidas 21 de integración sobre PostgreSQL 16 en Testcontainers, sin pruebas omitidas. Las pruebas Spring MVC cubren las rutas de Etapa 4; Testcontainers detectó Docker Desktop. Las migraciones V1–V3 se probaron en la base efímera de pruebas. La base local `reposteria` recibió V1 y V2 en la Etapa 3; **V3 no se aplicó a esa base durante esta etapa**. Para conectar el perfil local, define `DB_PASSWORD` en el entorno del proceso que inicia Spring; no la guardes en este archivo ni la compartas en el chat. Maven informó respuestas 401 al descargar metadatos de dos feeds privados, pero las dependencias necesarias ya estaban disponibles y la suite terminó correctamente.

## Configuración y secretos

La base de datos local se llamará `reposteria`. La configuración local de Spring debe usar variables de entorno con estos valores sugeridos:

```properties
spring.datasource.url=${DB_URL:jdbc:postgresql://localhost:5432/reposteria}
spring.datasource.username=${DB_USERNAME:postgres}
spring.datasource.password=${DB_PASSWORD}
```

`DB_PASSWORD` debe proporcionarse desde el entorno; no se define una contraseña predeterminada. No guardes contraseñas reales ni secretos en Git. En local se permite `ddl-auto=update`; en producción se usa Flyway y `ddl-auto=validate`.

## Secuencia de trabajo

El trabajo se realiza por etapas. Las Etapas 3 y 4 están limitadas a los dominios indicados y aprobados en `docs/decisiones-negocio-v1.md`, `docs/contratos-api-v1.md` y `docs/diccionario-datos-v1.md`. No se implementan aquí las propuestas pendientes de producción ni otras etapas. Las pruebas PostgreSQL con Testcontainers requieren que Docker Engine esté disponible; en esta verificación estuvo disponible y no hubo pruebas omitidas.
