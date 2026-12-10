package com.chainwatch.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.detection.consumer.RawTransactionDetectionConsumer;
import com.chainwatch.backend.messaging.config.KafkaConsumerConfig;
import com.chainwatch.backend.messaging.config.KafkaTopicConfig;
import com.chainwatch.backend.messaging.consumer.FeedCacheConsumer;
import com.chainwatch.backend.messaging.consumer.RawTransactionDltMonitor;
import com.chainwatch.backend.messaging.service.KafkaConsumerLagProbe;
import com.chainwatch.backend.notification.consumer.DetectedEventNotificationConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;

@SpringBootTest(properties = {
        "chainwatch.infra.kafka-enabled=false",
        "spring.kafka.bootstrap-servers=localhost:9094",
        "spring.kafka.admin.auto-create=false"
})
class KafkaDisabledContextTest {

    @Autowired ApplicationContext context;

    @Test
    void kafkaFlagDisablesAllConsumersEvenWhenBootstrapServersExist() {
        assertThat(context.getBean(KafkaListenerEndpointRegistry.class)
                .getListenerContainers()).isEmpty();
        assertMissing(KafkaConsumerConfig.class);
        assertMissing(KafkaTopicConfig.class);
        assertMissing(FeedCacheConsumer.class);
        assertMissing(RawTransactionDltMonitor.class);
        assertMissing(RawTransactionDetectionConsumer.class);
        assertMissing(DetectedEventNotificationConsumer.class);
        assertMissing(KafkaConsumerLagProbe.class);
    }

    private void assertMissing(Class<?> type) {
        assertThat(context.getBeansOfType(type)).isEmpty();
        assertThat(context.getBeanProvider(type).getIfAvailable()).isNull();
        assertThatThrownByLookup(type);
    }

    private void assertThatThrownByLookup(Class<?> type) {
        try {
            context.getBean(type);
            throw new AssertionError("Unexpected bean: " + type.getName());
        } catch (NoSuchBeanDefinitionException expected) {
            // expected
        }
    }
}
