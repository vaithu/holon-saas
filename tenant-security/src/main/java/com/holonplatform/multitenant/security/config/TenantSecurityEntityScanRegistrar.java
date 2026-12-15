package com.holonplatform.multitenant.security.config;

import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.persistence.autoconfigure.EntityScanPackages;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.type.AnnotationMetadata;

/**
 * Registers {@code com.holonplatform.multitenant.security} as an additional entity-scan package
 * via Spring Boot's {@link EntityScanPackages}, so consuming applications do not need to widen
 * their own {@code @EntityScan} to include the framework's API key, session, MFA and IdP
 * entities.
 */
class TenantSecurityEntityScanRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    public void registerBeanDefinitions(AnnotationMetadata importingClassMetadata,
                                        BeanDefinitionRegistry registry) {
        EntityScanPackages.register(registry, "com.holonplatform.multitenant.security");
    }
}
