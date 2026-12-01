package com.shoptriva.payment.repository;

import com.shoptriva.payment.entity.PaymentAttempt;
import com.shoptriva.payment.entity.PaymentProvider;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PaymentAttemptRepository
        extends JpaRepository<PaymentAttempt, Long> {

    Optional<PaymentAttempt> findByProviderAndProviderPaymentId(
            PaymentProvider provider,
            String providerPaymentId
    );

    List<PaymentAttempt> findByPaymentIdOrderByIdDesc(
            Long paymentId
    );
}
