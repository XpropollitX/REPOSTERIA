package com.reposteria.backend.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "configuracion_2fa")
public class Configuracion2faEntity {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "habilitado", nullable = false)
    private boolean habilitado;

    @Column(name = "canal", length = 16)
    private String canal;

    @Column(name = "secreto_cifrado")
    private byte[] secretoCifrado;

    @Column(name = "habilitado_at")
    private Instant habilitadoAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Configuracion2faEntity() {
    }

    public Configuracion2faEntity(UUID userId, Instant now) {
        this.userId = userId;
        this.updatedAt = now;
    }

    public boolean isHabilitado() {
        return habilitado;
    }

    public void enable(Instant now) {
        this.habilitado = true;
        this.canal = "EMAIL";
        this.habilitadoAt = now;
        this.updatedAt = now;
    }

    public void disable(Instant now) {
        this.habilitado = false;
        this.canal = null;
        this.habilitadoAt = null;
        this.updatedAt = now;
    }
}
