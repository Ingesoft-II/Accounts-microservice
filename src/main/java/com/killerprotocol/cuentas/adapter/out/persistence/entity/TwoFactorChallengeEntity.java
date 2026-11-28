package com.killerprotocol.cuentas.adapter.out.persistence.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "two_factor_challenges")
public class TwoFactorChallengeEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "code_hash", nullable = false)
    private String codeHash;

    @Column(name = "salt", nullable = false)
    private String salt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TwoFactorChallengeEntity() {
    }

    public TwoFactorChallengeEntity(UUID id, UUID accountId, String codeHash, String salt,
                                    Instant expiresAt, int attempts, Instant consumedAt,
                                    Instant createdAt) {
        this.id = id;
        this.accountId = accountId;
        this.codeHash = codeHash;
        this.salt = salt;
        this.expiresAt = expiresAt;
        this.attempts = attempts;
        this.consumedAt = consumedAt;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public String getSalt() {
        return salt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getConsumedAt() {
        return consumedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    void incrementAttempts() {
        this.attempts++;
    }

    void setConsumedAt(Instant consumedAt) {
        this.consumedAt = consumedAt;
    }
}
