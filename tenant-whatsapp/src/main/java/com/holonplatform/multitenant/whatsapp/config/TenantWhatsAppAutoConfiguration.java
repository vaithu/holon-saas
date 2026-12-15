package com.holonplatform.multitenant.whatsapp.config;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.whatsapp.TenantWhatsAppService;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppClientProvider;
import com.holonplatform.multitenant.whatsapp.internal.DatabaseTenantWhatsAppService;
import com.holonplatform.multitenant.whatsapp.internal.DefaultWhatsAppClientProvider;
import com.holonplatform.multitenant.whatsapp.internal.WhatsAppConversationDatastoreHelper;
import com.holonplatform.multitenant.whatsapp.internal.WhatsAppMessageDatastoreHelper;
import com.holonplatform.multitenant.whatsapp.service.ConversationWindowTracker;
import com.holonplatform.multitenant.whatsapp.spi.TenantWhatsAppCredentialsProvider;
import com.holonplatform.multitenant.whatsapp.webhook.WhatsAppWebhookController;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.function.Supplier;

/**
 * Spring Boot auto-configuration for the WhatsApp integration module.
 *
 * <h3>What this configures</h3>
 * <ul>
 *   <li>{@link ConversationWindowTracker} – 24-hour conversation-window tracker, backed by
 *       {@link WhatsAppConversationDatastoreHelper} (Holon Datastore)</li>
 *   <li>{@link DatabaseTenantWhatsAppService} – default service, backed by
 *       {@link WhatsAppMessageDatastoreHelper} (Holon Datastore); replace with your own bean</li>
 *   <li>{@link WhatsAppWebhookController} – REST endpoint for Meta webhooks</li>
 * </ul>
 *
 * <p>A {@code Datastore} bean must be configured (e.g. via {@code holon-datastore-jpa}) for
 * this module to start: there is no in-memory fallback, matching the tenant-users module's
 * established pattern.</p>
 *
 * <h3>Jackson 3</h3>
 * <p>Uses the Spring Boot 4 auto-configured Jackson 3 {@code ObjectMapper} (a
 * {@code JsonMapper}) when available, falling back to a default {@code JsonMapper}. No
 * Jackson 2 dependency is required.</p>
 *
 * <h3>Replacing the default implementation</h3>
 * <pre>
 * {@code @Service}
 * public class MyWhatsAppService implements TenantWhatsAppService { ... }
 * </pre>
 * The auto-configuration uses {@code @ConditionalOnMissingBean} so your custom bean takes precedence.
 *
 * <p>This module is UI-agnostic: it exposes only the {@link TenantWhatsAppService} backend
 * API and the webhook REST endpoint. Any UI (Vaadin, React, mobile, ...) can be built on top
 * by the consuming application.</p>
 */
@AutoConfiguration
@ConditionalOnProperty(name = "holon.tenant.whatsapp.enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(TenantWhatsAppProperties.class)
@EnableScheduling
@Import(TenantWhatsAppEntityScanRegistrar.class)
public class TenantWhatsAppAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(TenantWhatsAppAutoConfiguration.class);

    /**
     * Registers {@link WhatsAppConversationDatastoreHelper} and
     * {@link WhatsAppMessageDatastoreHelper} explicitly — neither is
     * {@code @Component}-scanned (they live in an internal package outside any consuming
     * application's own base package), so this module must construct them itself.
     */
    @Bean
    @ConditionalOnMissingBean(WhatsAppConversationDatastoreHelper.class)
    public WhatsAppConversationDatastoreHelper whatsAppConversationDatastoreHelper(Datastore datastore) {
        return new WhatsAppConversationDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(WhatsAppMessageDatastoreHelper.class)
    public WhatsAppMessageDatastoreHelper whatsAppMessageDatastoreHelper(Datastore datastore) {
        return new WhatsAppMessageDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean
    public ConversationWindowTracker conversationWindowTracker(
            WhatsAppConversationDatastoreHelper conversationDatastoreHelper,
            ObjectProvider<EntityManagerFactory> entityManagerFactoryProvider) {
        log.debug("Registering WhatsApp ConversationWindowTracker (Datastore-backed)");
        return new ConversationWindowTracker(conversationDatastoreHelper,
                tenantSource(entityManagerFactoryProvider.getIfAvailable()));
    }

    @Bean
    @ConditionalOnMissingBean(TenantWhatsAppService.class)
    public TenantWhatsAppService tenantWhatsAppService(
            ConversationWindowTracker tracker,
            WhatsAppMessageDatastoreHelper messageDatastoreHelper,
            TenantWhatsAppProperties properties,
            ObjectProvider<ObjectMapper> objectMapperProvider,
            ObjectProvider<TenantWhatsAppCredentialsProvider> credentialsProviderProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        log.info("Registering WhatsApp service (DatabaseTenantWhatsAppService)");
        // Use the application's Jackson 3 mapper if available, otherwise fall back to a default one.
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(() -> JsonMapper.builder().build());
        WhatsAppClientProvider clientProvider = new DefaultWhatsAppClientProvider(
                properties, credentialsProviderProvider.getIfAvailable());
        PlatformTransactionManager txManager = transactionManagerProvider.getIfAvailable();
        TransactionTemplate transactionTemplate = txManager != null ? new TransactionTemplate(txManager) : null;
        return new DatabaseTenantWhatsAppService(tracker, messageDatastoreHelper, properties,
                objectMapper, clientProvider, transactionTemplate);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "holon.tenant.whatsapp.webhook.enabled",
            havingValue = "true", matchIfMissing = true)
    public WhatsAppWebhookController whatsAppWebhookController(
            TenantWhatsAppService service,
            TenantWhatsAppProperties properties,
            ObjectProvider<ObjectMapper> objectMapperProvider,
            ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider) {
        log.debug("Registering WhatsApp webhook controller at /webhook/whatsapp");
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(() -> JsonMapper.builder().build());
        return new WhatsAppWebhookController(service, properties, objectMapper,
                tenantDetailsLoaderProvider.getIfAvailable());
    }

    /**
     * Supplies the tenants that the scheduled WhatsApp housekeeping job must iterate. Reads the
     * platform {@code tenant} table; the tracker wraps this call in
     * {@code TenantContext.callInPlatformScope(...)}. When no JPA {@code EntityManagerFactory}
     * is available the supplier is empty and the purge is a safe no-op (never platform-schema
     * data deletion).
     */
    private Supplier<List<TenantDetails>> tenantSource(EntityManagerFactory entityManagerFactory) {
        if (entityManagerFactory == null) {
            return List::of;
        }
        return () -> {
            EntityManager em = entityManagerFactory.createEntityManager();
            try {
                List<String> tenantIds = em
                        .createQuery("select t.tenantId from tenantdetails t", String.class)
                        .getResultList();
                return tenantIds.stream().map(id -> TenantDetails.builder(id).build()).toList();
            } finally {
                em.close();
            }
        };
    }
}
