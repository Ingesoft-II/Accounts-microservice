package com.killerprotocol.cuentas.adapter.out.persistence.repository;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.killerprotocol.cuentas.adapter.out.persistence.entity.ProcessedEventEntity;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEventEntity, String> {

    @Transactional
    @Modifying
    @Query(value = """
            insert into processed_events (event_id, processed_at)
            select :eventId, :ahora from (values (1)) as v
            where not exists (select 1 from processed_events pe where pe.event_id = :eventId)
            """, nativeQuery = true)
    int insertIgnore(@Param("eventId") String eventId, @Param("ahora") Instant ahora);
}
