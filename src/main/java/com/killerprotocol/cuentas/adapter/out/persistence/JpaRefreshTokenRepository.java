package com.killerprotocol.cuentas.adapter.out.persistence;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.killerprotocol.cuentas.adapter.out.persistence.entity.RefreshTokenEntity;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.RefreshTokenSpringDataRepository;
import com.killerprotocol.cuentas.application.port.out.RefreshTokenRepository;
import com.killerprotocol.cuentas.domain.model.RefreshToken;

public class JpaRefreshTokenRepository implements RefreshTokenRepository {

    private final RefreshTokenSpringDataRepository repo;
    private final Clock clock;

    public JpaRefreshTokenRepository(RefreshTokenSpringDataRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Optional<RefreshToken> buscarPorHash(String tokenHash) {
        return repo.findByTokenHash(tokenHash).map(e -> RefreshToken.reconstruir(
                e.getId(), e.getAccountId(), e.getTokenHash(), e.getFamilyId(),
                e.getExpiresAt(), e.getRotatedAt(), e.getRevokedAt(), clock));
    }

    @Override
    public void guardar(RefreshToken token) {
        repo.save(new RefreshTokenEntity(token.id(), token.accountId(), token.tokenHash(),
                token.familyId(), token.expiresAt(), token.rotatedAt(), token.revokedAt()));
    }

    @Override
    public void revocarFamilia(UUID familyId) {
        repo.revocarFamilia(familyId, clock.instant());
    }

    @Override
    public void revocarPorAccount(UUID accountId) {
        repo.revocarPorAccount(accountId, clock.instant());
    }
}
