package com.killerprotocol.cuentas.adapter.out.persistence.repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.killerprotocol.cuentas.adapter.out.persistence.entity.AccountEntity;

public interface AccountSpringDataRepository extends JpaRepository<AccountEntity, UUID> {

    Optional<AccountEntity> findByGoogleSubject(String googleSubject);

    Optional<AccountEntity> findByEmail(String email);

    List<AccountEntity> findByIdIn(Set<UUID> ids);
}
