package com.wallet.config;

import com.wallet.event.WalletEvents;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

@Configuration
public class KafkaConfig {

    /**
     * 3 partitions → up to 3 consumers per group in parallel.
     * Partition key = wallet id, so one wallet's events stay ordered
     * (Kafka only guarantees order WITHIN a partition).
     */
    @Bean
    public NewTopic transferCompletedTopic() {
        return TopicBuilder.name(WalletEvents.TOPIC_TRANSFER_COMPLETED)
                .partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic paymentCompletedTopic() {
        return TopicBuilder.name(WalletEvents.TOPIC_PAYMENT_COMPLETED)
                .partitions(3).replicas(1).build();
    }

    /**
     * Retry policy for consumers: exponential backoff (1s, 2s, 4s), then the
     * poison message goes to "<topic>.DLT" instead of blocking the partition
     * forever. DLT messages are inspected/replayed manually.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<Object, Object> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template);
        var backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1000L);
        backOff.setMultiplier(2.0);
        return new DefaultErrorHandler(recoverer, backOff);
    }
}
