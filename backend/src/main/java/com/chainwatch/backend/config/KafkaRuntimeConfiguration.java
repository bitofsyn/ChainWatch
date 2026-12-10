package com.chainwatch.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;

@Configuration(proxyBeanMethods = false)
@EnableKafka
@ConditionalOnProperty(
    prefix = "chainwatch.infra",
    name = "kafka-enabled",
    havingValue = "true",
    matchIfMissing = true
)
@ConditionalOnProperty(prefix = "spring.kafka", name = "bootstrap-servers")
class KafkaRuntimeConfiguration {
}
