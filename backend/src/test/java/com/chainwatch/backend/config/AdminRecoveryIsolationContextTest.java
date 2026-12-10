package com.chainwatch.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chainwatch.backend.messaging.consumer.FeedCacheConsumer;
import com.chainwatch.backend.messaging.consumer.RawTransactionDltMonitor;
import com.chainwatch.backend.notification.consumer.DetectedEventNotificationConsumer;
import com.chainwatch.backend.user.recovery.AdminPasswordRecoveryRunner;
import org.web3j.protocol.Web3j;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles("admin-recovery")
@SpringBootTest(properties = {
        "chainwatch.admin-recovery.enabled=false",
        "spring.kafka.bootstrap-servers=localhost:9094"
})
class AdminRecoveryIsolationContextTest {

    @Autowired ApplicationContext context;

    @Test
    void recoveryProfileLoadsWithoutWebKafkaOrSchedulingRuntime() {
        assertThat(context.getBeansOfType(AdminPasswordRecoveryRunner.class)).isEmpty();
        assertThat(context.getBeansOfType(FeedCacheConsumer.class)).isEmpty();
        assertThat(context.getBeansOfType(RawTransactionDltMonitor.class)).isEmpty();
        assertThat(context.getBeansOfType(DetectedEventNotificationConsumer.class)).isEmpty();
        assertThat(context.getBeansOfType(Web3j.class)).isEmpty();
        assertThat(context.containsBean("org.springframework.context.annotation.internalScheduledAnnotationProcessor"))
                .isFalse();
        assertThat(context.getEnvironment().getProperty("spring.main.web-application-type"))
                .isEqualTo("none");
        assertThat(context.getEnvironment().getProperty("chainwatch.infra.kafka-enabled"))
                .isEqualTo("false");
    }
}
