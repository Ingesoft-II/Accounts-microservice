package com.killerprotocol.cuentas.adapter.out.persistence.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.killerprotocol.cuentas.adapter.out.persistence.entity.TwoFactorChallengeEntity;

public interface ChallengeSpringDataRepository extends JpaRepository<TwoFactorChallengeEntity, UUID> {

    List<TwoFactorChallengeEntity> findByAccountId(UUID accountId);

    List<TwoFactorChallengeEntity> findByAccountIdAndCreatedAtAfter(UUID accountId, Instant desde);

    @Transactional
    @Modifying
    @Query("UPDATE TwoFactorChallengeEntity c SET c.consumedAt = :cuando "
            + "WHERE c.accountId = :accountId AND c.consumedAt IS NULL")
    int invalidarPendientes(@Param("accountId") UUID accountId, @Param("cuando") Instant cuando);

    @Query("SELECT COUNT(c) FROM TwoFactorChallengeEntity c JOIN AccountEntity a "
            + "ON c.accountId = a.id WHERE a.email = :email AND c.createdAt >= :desde")
    long conteoPorEmailDesde(@Param("email") String email, @Param("desde") Instant desde);
}
