package com.killerprotocol.cuentas.adapter.out.persistence.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.killerprotocol.cuentas.adapter.out.persistence.entity.RefreshTokenEntity;

public interface RefreshTokenSpringDataRepository extends JpaRepository<RefreshTokenEntity, UUID> {

    Optional<RefreshTokenEntity> findByTokenHash(String tokenHash);

    List<RefreshTokenEntity> findByAccountId(UUID accountId);

    List<RefreshTokenEntity> findByFamilyId(UUID familyId);

    @Transactional
    @Modifying
    @Query("UPDATE RefreshTokenEntity t SET t.revokedAt = :cuando "
            + "WHERE t.familyId = :familyId AND t.revokedAt IS NULL")
    int revocarFamilia(@Param("familyId") UUID familyId, @Param("cuando") Instant cuando);

    @Transactional
    @Modifying
    @Query("UPDATE RefreshTokenEntity t SET t.revokedAt = :cuando "
            + "WHERE t.accountId = :accountId AND t.revokedAt IS NULL")
    int revocarPorAccount(@Param("accountId") UUID accountId, @Param("cuando") Instant cuando);
}
