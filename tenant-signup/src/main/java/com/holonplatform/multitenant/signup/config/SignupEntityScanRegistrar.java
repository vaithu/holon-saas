package com.holonplatform.multitenant.signup.config;

import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.persistence.autoconfigure.EntityScanPackages;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.type.AnnotationMetadata;

/**
 * Registers {@code com.holonplatform.multitenant.signup} (containing
 * {@code PasswordResetToken}) as an additional JPA entity-scan package via Spring Boot's
 * {@link EntityScanPackages}, so applications do not need to widen their own {@code @EntityScan}
 * to include holon-saas's internal packages.
 */
class SignupEntityScanRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    public void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        EntityScanPackages.register(registry, "com.holonplatform.multitenant.signup");
    }
}
