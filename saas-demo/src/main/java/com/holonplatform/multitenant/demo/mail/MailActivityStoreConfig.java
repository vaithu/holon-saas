package com.holonplatform.multitenant.demo.mail;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.datastore.jdbc.JdbcDatastore;
import com.holonplatform.mail.store.DatastoreProcessedMessageStore;
import com.holonplatform.mail.store.ProcessedMessageStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/**
 * F29 — the owner-facing mail activity log, stored in each tenant's own schema.
 *
 * <h2>Why a JDBC Datastore and not the application's JPA one</h2>
 * <p>{@link DatastoreProcessedMessageStore} addresses its table through
 * {@code DataTarget.named("mail_activity")} and its columns through properties named
 * {@code account_id}, {@code message_id} and so on. A <em>JDBC</em> Datastore reads those as a
 * table and its columns, which is exactly what is wanted. A <em>JPA</em> Datastore reads the same
 * names as a JPA entity name and its attribute names, so serving the store from the demo's
 * Hibernate Datastore would require a hand-written adapter entity whose Java fields are literally
 * called {@code account_id} and {@code message_id}, with an {@code @IdClass} for the composite
 * key. That entity would exist purely to re-describe a table the framework already describes.
 *
 * <p>So the mail store gets a JDBC Datastore of its own. Note what this is <strong>not</strong>:
 * the instance is built inside this method and never exposed as a bean, so the application still
 * has exactly one {@code Datastore} bean — the JPA one — and every framework module that injects
 * {@code Datastore} by type continues to resolve unambiguously. Publishing a second one would
 * break them all.
 *
 * <h2>How the rows reach the right schema</h2>
 * <p>The injected {@link DataSource} is the framework's primary, tenant-aware one. It resolves the
 * schema per connection from whatever tenant is bound to the calling thread, and
 * {@code TenantMailService} binds that context around each tenant's poll. The store itself is
 * therefore completely tenant-unaware — it writes {@code mail_activity} and lands in
 * {@code tenant_acme.mail_activity} or {@code tenant_globex.mail_activity} according to who is
 * being polled.
 *
 * <p>This is also the reason the demo does not simply use an in-memory store: that would show the
 * same screen while proving nothing about isolation. The table is created in every tenant schema
 * by {@code V1.2__tenant_mail_tables.sql}.
 */
@Configuration(proxyBeanMethods = false)
public class MailActivityStoreConfig {

    /**
     * Builds the activity store.
     *
     * <p>{@code TenantMailAutoConfiguration} picks this up as an {@code ObjectProvider<
     * ProcessedMessageStore>} and hands it to every per-tenant processor it builds. One instance
     * serves all tenants precisely because it holds no tenant state.
     *
     * @param dataSource the primary, tenant-aware DataSource
     * @return the store
     */
    @Bean
    public ProcessedMessageStore mailActivityStore(DataSource dataSource) {
        final Datastore datastore = JdbcDatastore.builder()
                .dataSource(dataSource)
                .build();
        return new DatastoreProcessedMessageStore(datastore,
                DatastoreProcessedMessageStore.DEFAULT_TABLE_NAME);
    }
}
