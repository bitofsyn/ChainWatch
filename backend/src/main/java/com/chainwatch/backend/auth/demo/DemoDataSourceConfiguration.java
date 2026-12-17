package com.chainwatch.backend.auth.demo;

import java.util.List;
import javax.sql.DataSource;
import org.hibernate.jpa.boot.spi.IntegratorProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** DB 연결을 체험 스키마로 돌릴 수 있게 DataSource를 감싸고, Hibernate 매핑 정보를 받아 둔다. */
@Configuration(proxyBeanMethods = false)
class DemoDataSourceConfiguration {

    @Bean
    static BeanPostProcessor demoSchemaRoutingDataSourcePostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource dataSource && !(bean instanceof DemoSchemaRoutingDataSource)) {
                    return new DemoSchemaRoutingDataSource(dataSource);
                }
                return bean;
            }
        };
    }

    @Bean
    HibernateMetadataCapture hibernateMetadataCapture() {
        return new HibernateMetadataCapture();
    }

    @Bean
    HibernatePropertiesCustomizer demoMetadataIntegrator(HibernateMetadataCapture capture) {
        return properties -> properties.put("hibernate.integrator_provider", (IntegratorProvider) () -> List.of(capture));
    }
}
