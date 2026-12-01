package com.shoptriva.payment.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "shoptriva.payment.razorpay")
public class PaymentProperties {

    private String keyId;

    private String keySecret;

    private String webhookSecret;
}
