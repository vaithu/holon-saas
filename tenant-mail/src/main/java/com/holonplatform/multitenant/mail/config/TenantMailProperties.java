package com.holonplatform.multitenant.mail.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Configuration properties for multi-tenant mailbox automation, bound to {@code holon.tenant.mail}.
 */
@ConfigurationProperties(prefix = "holon.tenant.mail")
public class TenantMailProperties {

    /**
     * Whether multi-tenant mailbox automation is enabled.
     *
     * <p>Disabled by default so that adding the module to an application does not start reaching
     * out to mail servers until it has been configured deliberately.
     */
    private boolean enabled = false;

    /**
     * Whether the scheduled poller runs.
     *
     * <p>Turn this off on nodes that should only serve requests, while still being able to trigger
     * {@code TenantMailService.poll(...)} manually — for example from an admin screen.
     */
    private boolean schedulingEnabled = true;

    /**
     * Delay between the end of one polling cycle and the start of the next.
     *
     * <p>A fixed <em>delay</em> rather than a fixed rate: a slow cycle pushes the next one back
     * instead of queueing cycles up behind it.
     */
    private Duration pollInterval = Duration.ofMinutes(5);

    /**
     * Delay before the first polling cycle after startup, giving the application time to finish
     * initialising.
     */
    private Duration initialDelay = Duration.ofMinutes(1);

    /**
     * Maximum number of tenants polled in a single cycle, or 0 for no limit.
     *
     * <p>A guard rail for large deployments: it bounds how long one cycle can take, at the cost of
     * some tenants waiting for the next cycle. Pair it with a rotating {@code TenantMailSelector}
     * so the same tenants are not always the ones that get skipped.
     */
    private int maxTenantsPerCycle = 0;

    /**
     * Maximum number of per-tenant processors kept in memory.
     *
     * <p>Each cached entry may hold an authenticated mail client, so this bounds both memory and
     * open connections. The least recently used entry is evicted and closed when the limit is
     * exceeded; evicting only costs the next poll of that tenant a rebuild.
     */
    private int processorCacheSize = 200;

    /**
     * Feature key a tenant must carry to be polled, or empty to poll every active tenant.
     *
     * <p>Matches {@code TenantDetails.hasFeature(String)}, which is how a plan-based entitlement is
     * normally expressed.
     */
    private String requiredFeature = "";

    /**
     * Whether a tenant whose mailbox cannot be reached is evicted from the cache.
     *
     * <p>Defaults to true so that a revoked or rotated credential is picked up on the next cycle
     * rather than failing forever against a stale client.
     */
    private boolean evictOnFailure = true;

    /** Mailbox settings shared by every tenant, used by the default account resolver. */
    private final Shared shared = new Shared();

    /** Cross-node locking, which prevents two nodes polling the same mailbox at once. */
    private final Lock lock = new Lock();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isSchedulingEnabled() {
        return schedulingEnabled;
    }

    public void setSchedulingEnabled(boolean schedulingEnabled) {
        this.schedulingEnabled = schedulingEnabled;
    }

    public Duration getPollInterval() {
        return pollInterval;
    }

    public void setPollInterval(Duration pollInterval) {
        this.pollInterval = pollInterval;
    }

    public Duration getInitialDelay() {
        return initialDelay;
    }

    public void setInitialDelay(Duration initialDelay) {
        this.initialDelay = initialDelay;
    }

    public int getMaxTenantsPerCycle() {
        return maxTenantsPerCycle;
    }

    public void setMaxTenantsPerCycle(int maxTenantsPerCycle) {
        this.maxTenantsPerCycle = maxTenantsPerCycle;
    }

    public int getProcessorCacheSize() {
        return processorCacheSize;
    }

    public void setProcessorCacheSize(int processorCacheSize) {
        this.processorCacheSize = processorCacheSize;
    }

    public String getRequiredFeature() {
        return requiredFeature;
    }

    public void setRequiredFeature(String requiredFeature) {
        this.requiredFeature = requiredFeature;
    }

    public boolean isEvictOnFailure() {
        return evictOnFailure;
    }

    public void setEvictOnFailure(boolean evictOnFailure) {
        this.evictOnFailure = evictOnFailure;
    }

    public Shared getShared() {
        return shared;
    }

    public Lock getLock() {
        return lock;
    }

    /**
     * Cross-node mailbox locking.
     *
     * <p>Leave this disabled on a single-node deployment: the poller's own re-entrancy guard
     * already prevents overlapping cycles, and the lease table would only add writes. Enable it the
     * moment a second node is introduced, because from then on every node polls every tenant on its
     * own schedule and two nodes can fetch the same unprocessed message before either records it —
     * which means the customer receives two replies.
     */
    public static class Lock {

        /** Whether cross-node locking is enabled. */
        private boolean enabled = false;

        /**
         * How long a lease is held before it expires on its own.
         *
         * <p>Must comfortably exceed the time a single tenant's poll takes, because a poll that
         * outruns its lease allows another node to start on the same mailbox. It is also the
         * longest a tenant's mail can sit unprocessed after a node crashes mid-poll, so there is a
         * real trade-off: too short risks double processing, too long delays recovery.
         */
        private Duration leaseDuration = Duration.ofMinutes(15);

        /** Name of the lease table in the platform schema. */
        private String tableName = "tenant_mail_lock";

        /**
         * Identifies this node in the lease table, for diagnostics.
         *
         * <p>Defaults to the host name plus a random suffix, which distinguishes several instances
         * on one host and distinguishes a restarted node from the lease its predecessor left
         * behind. Set it explicitly only if the deployment has stable node identities worth seeing
         * in the table.
         */
        private String ownerId;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getLeaseDuration() {
            return leaseDuration;
        }

        public void setLeaseDuration(Duration leaseDuration) {
            this.leaseDuration = leaseDuration;
        }

        public String getTableName() {
            return tableName;
        }

        public void setTableName(String tableName) {
            this.tableName = tableName;
        }

        public String getOwnerId() {
            return ownerId;
        }

        public void setOwnerId(String ownerId) {
            this.ownerId = ownerId;
        }
    }

    /**
     * A single mailbox configuration applied to every tenant.
     *
     * <p>Appropriate when all tenants' mail arrives in one operational inbox and is separated by
     * recipient address or label. When each tenant has its own mailbox, supply a
     * {@code TenantMailAccountResolver} bean instead — typically backed by the tenant settings
     * module — and leave this empty.
     */
    public static class Shared {

        /** Mailbox address, normally the e-mail address of the automated inbox. */
        private String accountId;

        /** Spring resource URL of the provider credentials, for example a service account key. */
        private String credentialsLocation;

        /** Mailbox impersonated through domain-wide delegation; defaults to the account id. */
        private String delegatedUser;

        public String getAccountId() {
            return accountId;
        }

        public void setAccountId(String accountId) {
            this.accountId = accountId;
        }

        public String getCredentialsLocation() {
            return credentialsLocation;
        }

        public void setCredentialsLocation(String credentialsLocation) {
            this.credentialsLocation = credentialsLocation;
        }

        public String getDelegatedUser() {
            return delegatedUser;
        }

        public void setDelegatedUser(String delegatedUser) {
            this.delegatedUser = delegatedUser;
        }

        /**
         * @return whether a shared mailbox has been configured
         */
        public boolean isConfigured() {
            return accountId != null && !accountId.isBlank();
        }
    }
}
