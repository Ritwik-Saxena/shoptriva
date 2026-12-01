package com.shoptriva.payment.gateway;

public interface PaymentGateway {

    GatewayOrder createOrder(
            long amountMinor,
            String currency,
            String receipt
    );

    GatewayPayment fetchPayment(
            String providerPaymentId
    );

    boolean verifyPaymentSignature(
            String providerOrderId,
            String providerPaymentId,
            String signature
    );

    boolean verifyWebhookSignature(
            byte[] payload,
            String signature
    );

    record GatewayOrder(
            String id,
            long amountMinor,
            String currency,
            String receipt,
            String status
    ) {}

    record GatewayPayment(
            String id,
            String orderId,
            long amountMinor,
            String currency,
            String status,
            boolean captured,
            String method
    ) {}
}
