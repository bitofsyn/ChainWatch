package com.chainwatch.backend.support;

import java.util.Map;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 테스트에서만 BCrypt 강도를 최솟값(4)으로 낮춘다. 비밀번호를 수십 번 바꾸는 테스트가 해시 계산에
 * 시간을 쓰지 않게 한다. 컴포넌트 스캔으로 모든 {@code @SpringBootTest}에 적용된다.
 * 운영 강도를 바꾸는 설정은 일부러 두지 않았다.
 */
@Configuration(proxyBeanMethods = false)
class FastPasswordEncoderConfig {

    private static final int MIN_STRENGTH = 4;

    @Bean
    static BeanPostProcessor fastPasswordEncoder() {
        return new BeanPostProcessor() {
            @Override
            @SuppressWarnings("deprecation")
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (!(bean instanceof PasswordEncoder)) {
                    return bean;
                }
                return new DelegatingPasswordEncoder("bcrypt", Map.of(
                        "bcrypt", new BCryptPasswordEncoder(MIN_STRENGTH),
                        "noop", NoOpPasswordEncoder.getInstance()));
            }
        };
    }
}
