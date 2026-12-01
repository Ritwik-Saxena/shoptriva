package com.shoptriva.payment.gateway;

import com.shoptriva.common.exception.PaymentGatewayException;
import com.shoptriva.payment.config.PaymentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class RazorpayPaymentGatewayTest {

    private RazorpayPaymentGateway gateway;

    private PaymentProperties properties;

    // Dummy credentials used only for automated testing
    private static final String API_SECRET =
            "dummy-api-secret";

    private static final String WEBHOOK_SECRET =
            "dummy-webhook-secret";

    @BeforeEach
    void setUp() {

        properties = new PaymentProperties();

        properties.setKeyId("rzp_test_dummy");
        properties.setKeySecret(API_SECRET);
        properties.setWebhookSecret(WEBHOOK_SECRET);

        gateway = new RazorpayPaymentGateway(
                RestClient.create(),
                properties
        );
    }

    @Test
    void shouldAcceptValidPaymentSignature()
            throws Exception {

        String orderId = "order_test123";
        String paymentId = "pay_test123";

        String signature = sign(
                orderId + "|" + paymentId,
                API_SECRET
        );

        assertTrue(
                gateway.verifyPaymentSignature(
                        orderId,
                        paymentId,
                        signature
                )
        );
    }

    @Test
    void shouldRejectInvalidPaymentSignature() {

        assertFalse(
                gateway.verifyPaymentSignature(
                        "order_test123",
                        "pay_test123",
                        "0".repeat(64)
                )
        );
    }

    @Test
    void shouldRejectModifiedPaymentId()
            throws Exception {

        String signature = sign(
                "order_test123|pay_original",
                API_SECRET
        );

        assertFalse(
                gateway.verifyPaymentSignature(
                        "order_test123",
                        "pay_modified",
                        signature
                )
        );
    }

    @Test
    void shouldAcceptValidWebhookSignature()
            throws Exception {

        String payload =
                "{\"event\":\"payment.captured\"}";

        String signature = sign(
                payload,
                WEBHOOK_SECRET
        );

        assertTrue(
                gateway.verifyWebhookSignature(
                        payload.getBytes(StandardCharsets.UTF_8),
                        signature
                )
        );
    }

    @Test
    void shouldRejectModifiedWebhookPayload()
            throws Exception {

        String originalPayload =
                "{\"event\":\"payment.captured\"}";

        String modifiedPayload =
                "{\"event\":\"payment.failed\"}";

        String signature = sign(
                originalPayload,
                WEBHOOK_SECRET
        );

        assertFalse(
                gateway.verifyWebhookSignature(
                        modifiedPayload.getBytes(
                                StandardCharsets.UTF_8
                        ),
                        signature
                )
        );
    }

    @Test
    void shouldRejectMalformedSignature() {

        assertFalse(
                gateway.verifyWebhookSignature(
                        "{}".getBytes(StandardCharsets.UTF_8),
                        "invalid_signature"
                )
        );
    }

    @Test
    void shouldRejectNonHexSignature() {

        assertFalse(
                gateway.verifyWebhookSignature(
                        "{}".getBytes(StandardCharsets.UTF_8),
                        "z".repeat(64)
                )
        );
    }

    @Test
    void shouldRejectMissingWebhookSecret() {

        properties.setWebhookSecret("");

        assertThrows(
                PaymentGatewayException.class,
                () -> gateway.verifyWebhookSignature(
                        "{}".getBytes(StandardCharsets.UTF_8),
                        "0".repeat(64)
                )
        );
    }

    private String sign(
            String payload,
            String secret
    ) throws Exception {

        Mac mac = Mac.getInstance("HmacSHA256");

        mac.init(
                new SecretKeySpec(
                        secret.getBytes(StandardCharsets.UTF_8),
                        "HmacSHA256"
                )
        );

        return HexFormat.of().formatHex(
                mac.doFinal(
                        payload.getBytes(StandardCharsets.UTF_8)
                )
        );
    }
}
