package com.chainwatch.backend.auth.demo;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.integrator.spi.Integrator;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.service.spi.SessionFactoryServiceRegistry;

/** 체험 스키마를 엔티티 정의 그대로 만들 수 있도록 Hibernate 매핑 정보를 붙잡아 둔다. */
public class HibernateMetadataCapture implements Integrator {

    private volatile Metadata metadata;
    private volatile ServiceRegistry serviceRegistry;

    @Override
    public void integrate(Metadata metadata, BootstrapContext bootstrapContext, SessionFactoryImplementor sessionFactory) {
        this.metadata = metadata;
        this.serviceRegistry = sessionFactory.getServiceRegistry();
    }

    @Override
    public void disintegrate(SessionFactoryImplementor sessionFactory, SessionFactoryServiceRegistry serviceRegistry) {
        this.metadata = null;
        this.serviceRegistry = null;
    }

    Metadata metadata() {
        if (metadata == null) {
            throw new IllegalStateException("Hibernate metadata is not available yet");
        }
        return metadata;
    }

    ServiceRegistry serviceRegistry() {
        if (serviceRegistry == null) {
            throw new IllegalStateException("Hibernate service registry is not available yet");
        }
        return serviceRegistry;
    }
}
