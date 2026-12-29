package com.reposteria.backend.identity.persistence;

import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NegocioRepository extends JpaRepository<NegocioEntity, UUID> {

    Optional<NegocioEntity> findByIdAndPropietarioUsuarioId(UUID id, UUID propietarioUsuarioId);

    Optional<NegocioEntity> findByPropietarioUsuarioId(UUID propietarioUsuarioId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from NegocioEntity b
            where b.id = :tenantId and b.propietarioUsuarioId = :userId
            """)
    Optional<NegocioEntity> findOwnedForUpdate(
            @Param("tenantId") UUID tenantId, @Param("userId") UUID userId);
}
