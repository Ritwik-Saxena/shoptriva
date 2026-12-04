package com.shoptriva.notification.repository;

import com.shoptriva.notification.entity.ProcessedEvent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ProcessedEventRepository
        extends JpaRepository<ProcessedEvent, Long> {

    boolean existsByEventIdAndConsumerName(
            String eventId,
            String consumerName
    );

    long countByEventIdAndConsumerName(
            String eventId,
            String consumerName
    );
}
