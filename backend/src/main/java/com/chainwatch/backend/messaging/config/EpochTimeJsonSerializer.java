package com.chainwatch.backend.messaging.config;

import org.springframework.kafka.support.JacksonMapperUtils;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import tools.jackson.databind.cfg.DateTimeFeature;

/**
 * Kafka 메시지를 JSON으로 쓴다. 시각은 소수점 있는 epoch 초(1797464903.123456789)로 보낸다.
 *
 * <p>Jackson 3부터 기본값이 ISO-8601 문자열로 바뀌었지만, 같은 토픽을 읽는 archiver(Python)가
 * epoch 초를 숫자로 해석하므로 기존 메시지 형식을 유지한다(archiver/app/records.py 참고).
 */
public class EpochTimeJsonSerializer extends JacksonJsonSerializer<Object> {

    public EpochTimeJsonSerializer() {
        super(JacksonMapperUtils.enhancedJsonMapper().rebuild()
                .enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(DateTimeFeature.WRITE_DATE_TIMESTAMPS_AS_NANOSECONDS)
                .build());
    }
}
