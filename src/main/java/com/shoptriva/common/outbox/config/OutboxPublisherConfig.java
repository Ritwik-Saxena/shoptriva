package com.shoptriva.common.outbox.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(
        name = {
                "shoptriva.kafka.enabled",
                "shoptriva.outbox.publisher.enabled"
        },
        havingValue = "true"
)
public class OutboxPublisherConfig {
}
