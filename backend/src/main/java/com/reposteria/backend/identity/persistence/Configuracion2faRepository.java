package com.reposteria.backend.identity.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface Configuracion2faRepository extends JpaRepository<Configuracion2faEntity, UUID> {
}
