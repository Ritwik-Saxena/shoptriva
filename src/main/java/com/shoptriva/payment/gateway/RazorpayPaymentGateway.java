package com.shoptriva.payment.gateway;

import com.shoptriva.common.exception.PaymentGatewayException;
import com.shoptriva.payment.config.PaymentProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

@Component
public class RazorpayPaymentGateway
        implements PaymentGateway {

    private final RestClient restClient;
    private final PaymentProperties properties;

    public RazorpayPaymentGateway(
            @Qualifier("razorpayRestClient")
            RestClient restClient,
            PaymentProperties properties
    ) {
        this.restClient = restClient;
        this.properties = properties;
    }

    // ==========================================
    // 1. CREATE RAZORPAY ORDER
    // ==========================================

    @Override
    public GatewayOrder createOrder(
            long amountMinor,
            String currency,
            String receipt
    ) {

        validateCredentials();

        Map<String, Object> request = Map.of(
                "amount", amountMinor,
                "currency", currency,
                "receipt", receipt,
                "partial_payment", false
        );

        try {

            Map<?, ?> response = restClient.post()
                    .uri("/orders")
                    .headers(headers -> headers.setBasicAuth(
                            properties.getKeyId(),
                            properties.getKeySecret()
                    ))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(Map.class);

            if (response == null) {
                throw new PaymentGatewayException(
                        "Empty response from Razorpay",
                        true
                );
            }

            return new GatewayOrder(
                    requiredString(response, "id"),
                    requiredLong(response, "amount"),
                    requiredString(response, "currency"),
                    requiredString(response, "receipt"),
                    requiredString(response, "status")
            );

        } catch (RestClientException ex) {

            throw new PaymentGatewayException(
                    "Unable to create Razorpay order",
                    true,
                    ex
            );
        }
    }

    // ==========================================
    // 2. FETCH PAYMENT DETAILS
    // ==========================================

    @Override
    public GatewayPayment fetchPayment(
            String providerPaymentId
    ) {

        validateCredentials();

        try {

            Map<?, ?> response = restClient.get()
                    .uri("/payments/{paymentId}",
                            providerPaymentId)
                    .headers(headers -> headers.setBasicAuth(
                            properties.getKeyId(),
                            properties.getKeySecret()
                    ))
                    .retrieve()
                    .body(Map.class);

            if (response == null) {
                throw new PaymentGatewayException(
                        "Empty payment response from Razorpay",
                        true
                );
            }

            return new GatewayPayment(
                    requiredString(response, "id"),
                    requiredString(response, "order_id"),
                    requiredLong(response, "amount"),
                    requiredString(response, "currency"),
                    requiredString(response, "status"),
                    Boolean.TRUE.equals(response.get("captured")),
                    response.get("method") instanceof String method
                            ? method : null
            );

        } catch (RestClientException ex) {

            throw new PaymentGatewayException(
                    "Unable to fetch Razorpay payment",
                    true,
                    ex
            );
        }
    }

    // ==========================================
    // 3. VERIFY PAYMENT SIGNATURE
    // ==========================================

    @Override
    public boolean verifyPaymentSignature(
            String providerOrderId,
            String providerPaymentId,
            String signature
    ) {

        validateCredentials();

        if (providerOrderId == null
                || providerPaymentId == null) {
            return false;
        }

        String data = providerOrderId
                + "|"
                + providerPaymentId;

        return verifyHmac(
                data.getBytes(StandardCharsets.UTF_8),
                properties.getKeySecret(),
                signature
        );
    }

    // ==========================================
    // 4. VERIFY WEBHOOK SIGNATURE
    // ==========================================

    @Override
    public boolean verifyWebhookSignature(
            byte[] payload,
            String signature
    ) {

        String secret = properties.getWebhookSecret();

        if (secret == null || secret.isBlank()) {

            throw new PaymentGatewayException(
                    "Razorpay webhook secret is missing",
                    false
            );
        }

        return verifyHmac(
                payload,
                secret,
                signature
        );
    }


    // ==========================================
    // 5. HMAC SHA-256 VERIFICATION
    // ==========================================

    private boolean verifyHmac(
            byte[] data,
            String secret,
            String signature
    ) {

        if (data == null
                || signature == null
                || signature.length() != 64) {
            return false;
        }

        try {

            Mac mac = Mac.getInstance("HmacSHA256");

            SecretKeySpec secretKey = new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"
            );

            mac.init(secretKey);

            byte[] expected = mac.doFinal(data);

            byte[] provided =
                    HexFormat.of().parseHex(signature);

            // Constant-time signature comparison
            return MessageDigest.isEqual(
                    expected,
                    provided
            );

        } catch (IllegalArgumentException ex) {

            return false;

        } catch (GeneralSecurityException ex) {

            throw new PaymentGatewayException(
                    "Unable to verify payment signature",
                    false,
                    ex
            );
        }
    }

    // ==========================================
    // 6. VALIDATION HELPERS
    // ==========================================

    private void validateCredentials() {

        if (properties.getKeyId() == null
                || properties.getKeyId().isBlank()
                || properties.getKeySecret() == null
                || properties.getKeySecret().isBlank()) {

            throw new PaymentGatewayException(
                    "Razorpay credentials are missing",
                    false
            );
        }

        // ShopTriva currently supports test mode only
        if (!properties.getKeyId().startsWith("rzp_test_")) {

            throw new PaymentGatewayException(
                    "Only Razorpay test mode is supported",
                    false
            );
        }
    }

    private String requiredString(
            Map<?, ?> response,
            String field
    ) {

        Object value = response.get(field);

        if (!(value instanceof String text)
                || text.isBlank()) {

            throw new PaymentGatewayException(
                    "Invalid gateway response field: " + field,
                    true
            );
        }

        return text;
    }

    private long requiredLong(
            Map<?, ?> response,
            String field
    ) {

        Object value = response.get(field);

        try {

            if (value instanceof Number number) {

                return new java.math.BigDecimal(
                        number.toString()
                ).longValueExact();
            }

        } catch (ArithmeticException
                 | NumberFormatException ignored) {
            // Reject invalid monetary values
        }

        throw new PaymentGatewayException(
                "Invalid gateway response field: " + field,
                true
        );
    }
}
