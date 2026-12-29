package com.reposteria.backend.identity.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "usuarios")
public class UsuarioEntity {

    @Id
    private UUID id;

    @Column(name = "nombres", nullable = false, length = 120)
    private String nombres;

    @Column(name = "apellidos", nullable = false, length = 120)
    private String apellidos;

    @Column(name = "email", nullable = false, length = 320)
    private String email;

    @Column(name = "email_normalized", nullable = false, length = 320)
    private String emailNormalized;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "estado", nullable = false, length = 24)
    private String estado;

    @Column(name = "email_verificado_at")
    private Instant emailVerificadoAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected UsuarioEntity() {
    }

    public UsuarioEntity(
            UUID id,
            String nombres,
            String apellidos,
            String email,
            String emailNormalized,
            String passwordHash,
            String estado,
            Instant createdAt) {
        this.id = id;
        this.nombres = nombres;
        this.apellidos = apellidos;
        this.email = email;
        this.emailNormalized = emailNormalized;
        this.passwordHash = passwordHash;
        this.estado = estado;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getNombres() {
        return nombres;
    }

    public String getApellidos() {
        return apellidos;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getEstado() {
        return estado;
    }

    public Instant getEmailVerificadoAt() {
        return emailVerificadoAt;
    }

    public void verifyEmail(Instant now) {
        this.emailVerificadoAt = now;
        this.estado = "ACTIVO";
        this.updatedAt = now;
    }

    public void changePassword(String encodedPassword, Instant now) {
        this.passwordHash = encodedPassword;
        this.updatedAt = now;
    }
}
