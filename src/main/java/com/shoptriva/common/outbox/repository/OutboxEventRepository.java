package com.shoptriva.common.outbox.repository;

import com.shoptriva.common.outbox.entity.OutboxEvent;
import com.shoptriva.common.outbox.enums.OutboxStatus;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface OutboxEventRepository
        extends JpaRepository<OutboxEvent, Long> {

    Optional<OutboxEvent> findByEventId(
            String eventId
    );

    Optional<OutboxEvent>
    findByAggregateTypeAndAggregateIdAndEventType(
            String aggregateType,
            Long aggregateId,
            String eventType
    );

    boolean existsByAggregateTypeAndAggregateIdAndEventType(
            String aggregateType,
            Long aggregateId,
            String eventType
    );

    List<OutboxEvent> findByStatusOrderByIdAsc(
            OutboxStatus status
    );

    long countByStatus(
            OutboxStatus status
    );

    // ==========================================
    // CLAIM NEXT AVAILABLE EVENT
    // ==========================================

    @Query(
            value = """
                    SELECT *
                    FROM outbox_events
                    WHERE (
                        status IN ('PENDING', 'RETRY')
                        AND next_attempt_at <= :now
                    )
                    OR (
                        status = 'PROCESSING'
                        AND locked_until <= :now
                    )
                    ORDER BY id ASC
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true
    )
    Optional<OutboxEvent> findNextAvailableForUpdate(
            @Param("now") LocalDateTime now
    );

    // ==========================================
    // LOCK EVENT BEFORE UPDATING ITS STATUS
    // ==========================================

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT e
            FROM OutboxEvent e
            WHERE e.id = :id
            """)
    Optional<OutboxEvent> findByIdForUpdate(
            @Param("id") Long id
    );
}
