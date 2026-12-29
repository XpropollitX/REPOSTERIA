ALTER TABLE negocios
    ADD CONSTRAINT negocios_propietario_usuario_unique
    UNIQUE (propietario_usuario_id);
