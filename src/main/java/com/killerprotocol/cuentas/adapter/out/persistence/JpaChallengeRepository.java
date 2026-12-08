package com.killerprotocol.cuentas.adapter.out.persistence;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.killerprotocol.cuentas.adapter.out.persistence.entity.TwoFactorChallengeEntity;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.ChallengeSpringDataRepository;
import com.killerprotocol.cuentas.application.port.out.ChallengeRepository;
import com.killerprotocol.cuentas.domain.model.Account;
import com.killerprotocol.cuentas.domain.model.TwoFactorChallenge;

public class JpaChallengeRepository implements ChallengeRepository {

    private final ChallengeSpringDataRepository repo;
    private final Clock clock;

    public JpaChallengeRepository(ChallengeSpringDataRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void crear(TwoFactorChallenge desafio, String email) {
        repo.save(aEntidad(desafio));
    }

    @Override
    public Optional<TwoFactorChallenge> buscarPorId(UUID id) {
        return repo.findById(id).map(e -> TwoFactorChallenge.reconstruir(
                e.getId(), e.getAccountId(), e.getCodeHash(), e.getSalt(),
                e.getCreatedAt(), e.getExpiresAt(), e.getAttempts(), e.getConsumedAt(), clock));
    }

    @Override
    public void guardar(TwoFactorChallenge desafio) {
        repo.save(aEntidad(desafio));
    }

    @Override
    public void invalidarPendienteDe(Account cuenta) {
        repo.invalidarPendientes(cuenta.id(), clock.instant());
    }

    @Override
    public long conteoRecientesPorEmail(String email, Instant desde) {
        return repo.conteoPorEmailDesde(email, desde);
    }

    static TwoFactorChallengeEntity aEntidad(TwoFactorChallenge d) {
        return new TwoFactorChallengeEntity(d.id(), d.accountId(), d.codeHash(), d.salt(),
                d.expiresAt(), d.attempts(), d.consumedAt(), d.createdAt());
    }
}
