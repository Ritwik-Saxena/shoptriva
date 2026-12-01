package com.shoptriva.payment.repository;

import com.shoptriva.payment.entity.Payment;
import com.shoptriva.payment.entity.PaymentProvider;
import com.shoptriva.payment.entity.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository
        extends JpaRepository<Payment, Long> {

    Optional<Payment> findByOrderIdAndInitiationKey(
            Long orderId,
            String initiationKey
    );

    Optional<Payment> findByProviderAndProviderOrderId(
            PaymentProvider provider,
            String providerOrderId
    );

    Optional<Payment> findFirstByOrderIdAndStatusInOrderByIdDesc(
            Long orderId,
            Collection<PaymentStatus> statuses
    );

    List<Payment> findByOrderIdOrderByIdDesc(
            Long orderId
    );

    Optional<Payment> findByIdAndOrderUserId(
            Long id,
            Long userId
    );
    @Query("""
        SELECT p.id AS paymentId,
               p.order.id AS orderId
        FROM Payment p
        WHERE p.provider = :provider
          AND p.providerOrderId = :providerOrderId
        """)
    Optional<PaymentReference> findPaymentReference(
            @Param("provider") PaymentProvider provider,
            @Param("providerOrderId") String providerOrderId
    );

    interface PaymentReference {

        Long getPaymentId();

        Long getOrderId();
    }
}
