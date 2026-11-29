package com.killerprotocol.cuentas.adapter.out.persistence;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.killerprotocol.cuentas.adapter.out.persistence.entity.AccountEntity;
import com.killerprotocol.cuentas.adapter.out.persistence.repository.AccountSpringDataRepository;
import com.killerprotocol.cuentas.application.port.out.AccountRepository;
import com.killerprotocol.cuentas.domain.model.Account;

public class JpaAccountRepository implements AccountRepository {

    private final AccountSpringDataRepository repo;

    public JpaAccountRepository(AccountSpringDataRepository repo) {
        this.repo = repo;
    }

    @Override
    public Account buscarPorGoogleSubject(String googleSubject) {
        return repo.findByGoogleSubject(googleSubject)
                .map(JpaAccountRepository::aDominio)
                .orElse(null);
    }

    @Override
    public Account buscarPorId(UUID id) {
        return repo.findById(id)
                .map(JpaAccountRepository::aDominio)
                .orElse(null);
    }

    @Override
    public Account buscarPorId(String playerId) {
        if (playerId == null) {
            return null;
        }
        try {
            return buscarPorId(UUID.fromString(playerId));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public void guardar(Account cuenta) {
        repo.save(aEntidad(cuenta));
    }

    @Override
    public Set<Account> listarPublicosPorIds(Set<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return Set.of();
        }
        return repo.findByIdIn(ids).stream()
                .map(JpaAccountRepository::aDominio)
                .collect(Collectors.toSet());
    }

    static Account aDominio(AccountEntity e) {
        return new Account(e.getId(), e.getEmail(), e.getDisplayName(), e.getRoles(),
                e.getStatus(), e.getSuspendedUntil(), e.getGoogleSubject(),
                e.getVerifiedAt(), e.getCreatedAt());
    }

    static AccountEntity aEntidad(Account a) {
        return new AccountEntity(a.id(), a.email(), a.displayName(), a.roles(), a.status(),
                a.suspendedUntil(), a.googleSubject(), a.verifiedAt(), a.createdAt());
    }
}
