package com.reposteria.backend.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "negocios")
public class NegocioEntity {

    @Id
    private UUID id;

    @Column(name = "propietario_usuario_id", nullable = false)
    private UUID propietarioUsuarioId;

    @Column(name = "nombre_comercial", nullable = false, length = 160)
    private String nombreComercial;

    @Column(name = "logo_file_id")
    private UUID logoFileId;

    @Column(name = "color_principal", length = 7, columnDefinition = "char(7)")
    @JdbcTypeCode(SqlTypes.CHAR)
    private String colorPrincipal;

    @Column(name = "estado", nullable = false, length = 32)
    private String estado;

    @Column(name = "zona_horaria", nullable = false, length = 64)
    private String zonaHoraria;

    @Column(name = "moneda", nullable = false, length = 3, columnDefinition = "char(3)")
    @JdbcTypeCode(SqlTypes.CHAR)
    private String moneda;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected NegocioEntity() {
    }

    public NegocioEntity(UUID id, UUID ownerId, String name, Instant now) {
        this.id = id;
        this.propietarioUsuarioId = ownerId;
        this.nombreComercial = name;
        this.estado = "ACTIVO";
        this.zonaHoraria = "America/Lima";
        this.moneda = "PEN";
        this.version = null;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPropietarioUsuarioId() {
        return propietarioUsuarioId;
    }

    public String getNombreComercial() {
        return nombreComercial;
    }

    public String getEstado() {
        return estado;
    }

    public String getZonaHoraria() {
        return zonaHoraria;
    }

    public String getMoneda() {
        return moneda;
    }

    public Long getVersion() {
        return version;
    }

    public String getColorPrincipal() {
        return colorPrincipal;
    }

    public void update(
            String name, String timeZone, String color, Instant now) {
        this.nombreComercial = name;
        this.zonaHoraria = timeZone;
        if (color != null) {
            this.colorPrincipal = color;
        }
        this.updatedAt = now;
    }

    public void pause(Instant now) {
        this.estado = "PAUSADO";
        this.updatedAt = now;
    }

    public void reactivate(Instant now) {
        this.estado = "ACTIVO";
        this.updatedAt = now;
    }
}
