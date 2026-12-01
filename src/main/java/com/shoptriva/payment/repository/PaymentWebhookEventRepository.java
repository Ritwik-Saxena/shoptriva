package com.shoptriva.payment.repository;

import com.shoptriva.payment.entity.PaymentProvider;
import com.shoptriva.payment.entity.PaymentWebhookEvent;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PaymentWebhookEventRepository
        extends JpaRepository<PaymentWebhookEvent, Long> {

    Optional<PaymentWebhookEvent> findByProviderAndProviderEventId(
            PaymentProvider provider,
            String providerEventId
    );

    // Prevent concurrent processing of the same event
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT e FROM PaymentWebhookEvent e
            WHERE e.provider = :provider
            AND e.providerEventId = :eventId
            """)
    Optional<PaymentWebhookEvent> findForUpdate(
            @Param("provider") PaymentProvider provider,
            @Param("eventId") String eventId
    );
}
