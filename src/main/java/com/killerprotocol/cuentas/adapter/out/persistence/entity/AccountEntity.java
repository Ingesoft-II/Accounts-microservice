package com.killerprotocol.cuentas.adapter.out.persistence.entity;

import java.time.Instant;
import java.util.UUID;

import com.killerprotocol.cuentas.adapter.out.persistence.converters.AccountStatusTextoConverter;
import com.killerprotocol.cuentas.adapter.out.persistence.converters.RolesTextoConverter;

import com.killerprotocol.cuentas.domain.model.AccountStatus;
import com.killerprotocol.cuentas.domain.model.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "accounts")
public class AccountEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "email", nullable = false, unique = true)
    private String email;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    @Convert(converter = RolesTextoConverter.class)
    @Column(name = "roles", nullable = false)
    private java.util.Set<Role> roles;

    @Convert(converter = AccountStatusTextoConverter.class)
    @Column(name = "status", nullable = false)
    private AccountStatus status;

    @Column(name = "suspended_until")
    private Instant suspendedUntil;

    @Column(name = "google_subject", nullable = false, unique = true)
    private String googleSubject;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AccountEntity() {
        // JPA
    }

    public AccountEntity(UUID id, String email, String displayName, java.util.Set<Role> roles,
                         AccountStatus status, Instant suspendedUntil, String googleSubject,
                         Instant verifiedAt, Instant createdAt) {
        this.id = id;
        this.email = email;
        this.displayName = displayName;
        this.roles = roles;
        this.status = status;
        this.suspendedUntil = suspendedUntil;
        this.googleSubject = googleSubject;
        this.verifiedAt = verifiedAt;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getDisplayName() {
        return displayName;
    }

    public java.util.Set<Role> getRoles() {
        return roles;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public Instant getSuspendedUntil() {
        return suspendedUntil;
    }

    public String getGoogleSubject() {
        return googleSubject;
    }

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    void setRoles(java.util.Set<Role> roles) {
        this.roles = roles;
    }

    void setStatus(AccountStatus status) {
        this.status = status;
    }

    void setSuspendedUntil(Instant suspendedUntil) {
        this.suspendedUntil = suspendedUntil;
    }

    void setVerifiedAt(Instant verifiedAt) {
        this.verifiedAt = verifiedAt;
    }
}
