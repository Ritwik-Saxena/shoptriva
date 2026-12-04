package com.shoptriva.common.kafka;

import com.shoptriva.notification.exception.InvalidEventException;

import org.apache.kafka.common.TopicPartition;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.core.KafkaTemplate;

import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;

import org.springframework.util.backoff.FixedBackOff;

@Configuration
@EnableKafka
@ConditionalOnProperty(
        name = "shoptriva.kafka.enabled",
        havingValue = "true"
)
public class KafkaConsumerConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(
            KafkaTemplate<String, String> kafkaTemplate
    ) {

        // Route failed records to the corresponding
        // dead-letter topic using the same partition.

        DeadLetterPublishingRecoverer recoverer =
                new DeadLetterPublishingRecoverer(

                        kafkaTemplate,

                        (record, exception) ->
                                new TopicPartition(

                                        record.topic() + ".DLT",

                                        record.partition()
                                )
                );

        // Do not treat recovery as successful
        // if publishing to the DLT itself fails.

        recoverer.setFailIfSendResultIsError(
                true
        );

        // One initial attempt + three retries.
        // Retry interval: two seconds.

        FixedBackOff backOff =
                new FixedBackOff(
                        2000L,
                        3L
                );

        DefaultErrorHandler errorHandler =
                new DefaultErrorHandler(
                        recoverer,
                        backOff
                );

        // Invalid event data will not become
        // valid simply by retrying the same record.

        errorHandler.addNotRetryableExceptions(
                InvalidEventException.class
        );

        return errorHandler;
    }
}
