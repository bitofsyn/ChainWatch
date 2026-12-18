package com.chainwatch.backend.notification.consumer;

import com.chainwatch.backend.messaging.producer.DetectedEventMessage;
import com.chainwatch.backend.notification.domain.NotificationMessage;
import com.chainwatch.backend.notification.service.NotificationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "chainwatch.infra", name = "kafka-enabled",
        havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "spring.kafka", name = "bootstrap-servers")
public class DetectedEventNotificationConsumer {

    /** 컨슈머 그룹 ID. 랙을 볼 때 이 이름으로 찾는다. */
    public static final String GROUP_ID = "chainwatch-notifications";

    private final NotificationService notificationService;

    public DetectedEventNotificationConsumer(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(
            topics = "${chainwatch.kafka.topics.detected-events}",
            groupId = GROUP_ID,
            containerFactory = "detectedEventKafkaListenerContainerFactory"
    )
    public void consumeDetectedEvent(DetectedEventMessage message) {
        notificationService.notify(NotificationMessage.from(message));
    }
}
