package com.holonplatform.multitenant.whatsapp.config;

import com.holonplatform.multitenant.config.ConfigurationChecks;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Configuration properties for the WhatsApp integration module.
 *
 * <h3>Minimal production setup (SHARED mode)</h3>
 * <pre>
 * holon.tenant.whatsapp.shared.access-token=EAAG...
 * holon.tenant.whatsapp.shared.phone-number-id=123456789012345
 * holon.tenant.whatsapp.shared.waba-id=987654321098765
 * holon.tenant.whatsapp.webhook.verify-token=my-secret-verify-token
 * holon.tenant.whatsapp.webhook.app-secret=${WHATSAPP_APP_SECRET}
 * holon.tenant.whatsapp.webhook.phone-number-tenant-map.123456789012345=acme
 * </pre>
 *
 * <h3>DEDICATED mode (per-tenant credentials)</h3>
 * <p>Implement {@link com.holonplatform.multitenant.whatsapp.spi.TenantWhatsAppCredentialsProvider}
 * and expose it as a Spring bean. When {@code mode=DEDICATED} the auto-configuration resolves the
 * Cloud API client per tenant from that provider and fails with
 * {@link com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException} when the
 * tenant has no credentials.</p>
 *
 * <h3>Plan-based marketing quotas</h3>
 * Override the default limits per plan (use {@code -1} for unlimited):
 * <pre>
 * holon.tenant.whatsapp.plan-marketing-limits.FREE=50
 * holon.tenant.whatsapp.plan-marketing-limits.STARTER=200
 * holon.tenant.whatsapp.plan-marketing-limits.PROFESSIONAL=2000
 * holon.tenant.whatsapp.plan-marketing-limits.ENTERPRISE=-1
 * </pre>
 */
@ConfigurationProperties(prefix = "holon.tenant.whatsapp")
public class TenantWhatsAppProperties implements InitializingBean {

    /** Whether the WhatsApp integration is enabled. Default: {@code true}. */
    private boolean enabled = true;

    /** API Graph version to use. Default: {@code v21.0}. */
    private String apiVersion = "v21.0";

    /**
     * Deployment mode: SHARED (one WABA for all tenants) or DEDICATED
     * (each tenant has its own WABA configured via a credentials provider).
     */
    private Mode mode = Mode.SHARED;

    /** Shared WABA credentials (used in SHARED mode). */
    private SharedCredentials shared = new SharedCredentials();

    /** Webhook configuration. */
    private WebhookConfig webhook = new WebhookConfig();

    /**
     * Fallback tenantId to associate inbound webhooks with when no phone-number-id mapping
     * matches (typically in SHARED mode with a single tenant).
     */
    private String defaultTenantId;

    /**
     * Per-plan monthly marketing conversation limits.
     * Marketing is the only charged conversation type (UTILITY is free).
     * Use {@code -1} for unlimited.
     */
    private Map<String, Integer> planMarketingLimits = new LinkedHashMap<>(Map.of(
            "FREE", 50,
            "STARTER", 200,
            "PROFESSIONAL", 2000,
            "ENTERPRISE", -1
    ));

    // ── Getters / setters ─────────────────────────────────────────────────────

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getApiVersion() { return apiVersion; }
    public void setApiVersion(String apiVersion) { this.apiVersion = apiVersion; }

    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }

    public SharedCredentials getShared() { return shared; }
    public void setShared(SharedCredentials shared) { this.shared = shared; }

    public WebhookConfig getWebhook() { return webhook; }
    public void setWebhook(WebhookConfig webhook) { this.webhook = webhook; }

    public String getDefaultTenantId() { return defaultTenantId; }
    public void setDefaultTenantId(String defaultTenantId) { this.defaultTenantId = defaultTenantId; }

    public Map<String, Integer> getPlanMarketingLimits() { return planMarketingLimits; }
    public void setPlanMarketingLimits(Map<String, Integer> v) { this.planMarketingLimits = v; }

    /**
     * Fails startup when a bound value cannot work.
     *
     * <p>Credentials are deliberately not required: the module is on the classpath with
     * {@code enabled=true} by default and an application that has not configured a WABA still
     * starts — it fails when a message is actually sent, which is the documented behaviour. What is
     * checked here is the configuration that would silently do the wrong thing: a blank Graph API
     * version, a blank plan or phone-number key, a marketing limit that is neither unlimited
     * ({@code -1}) nor a limit, and a phone-number mapping that names no tenant.
     */
    public void validate() {
        ConfigurationChecks.requireNotNull(mode, "holon.tenant.whatsapp.mode");
        ConfigurationChecks.requireNotNull(shared, "holon.tenant.whatsapp.shared");
        ConfigurationChecks.requireNotNull(webhook, "holon.tenant.whatsapp.webhook");
        if (enabled) {
            ConfigurationChecks.requireNotBlank(apiVersion, "holon.tenant.whatsapp.api-version");
        }
        ConfigurationChecks.requireNoBlankKeys(planMarketingLimits, "holon.tenant.whatsapp.plan-marketing-limits");
        planMarketingLimits.forEach((plan, limit) -> ConfigurationChecks.require(
                limit != null && limit.intValue() >= -1,
                "holon.tenant.whatsapp.plan-marketing-limits." + plan,
                "must be -1 (unlimited) or a limit of 0 or more", limit));
        ConfigurationChecks.requireNoBlankKeys(webhook.getPhoneNumberTenantMap(),
                "holon.tenant.whatsapp.webhook.phone-number-tenant-map");
        webhook.getPhoneNumberTenantMap().forEach((phoneNumberId, tenantId) -> ConfigurationChecks.require(
                tenantId != null && !tenantId.isBlank(),
                "holon.tenant.whatsapp.webhook.phone-number-tenant-map." + phoneNumberId,
                "must name the owning tenant", tenantId));
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    // ── Nested types ──────────────────────────────────────────────────────────

    public enum Mode { SHARED, DEDICATED }

    public static class SharedCredentials {
        /** Meta System User permanent access token. */
        private String accessToken;
        /** Phone Number ID from the Meta App Dashboard. */
        private String phoneNumberId;
        /** WhatsApp Business Account (WABA) ID. */
        private String wabaId;

        public String getAccessToken() { return accessToken; }
        public void setAccessToken(String v) { this.accessToken = v; }
        public String getPhoneNumberId() { return phoneNumberId; }
        public void setPhoneNumberId(String v) { this.phoneNumberId = v; }
        public String getWabaId() { return wabaId; }
        public void setWabaId(String v) { this.wabaId = v; }
    }

    public static class WebhookConfig {
        /**
         * Token you set in the Meta App Dashboard → Webhooks.
         * Must match the {@code hub.verify_token} parameter Meta sends during setup.
         * There is no default: when unset, webhook verification is rejected.
         */
        private String verifyToken;

        /**
         * Meta App Secret used to verify the {@code X-Hub-Signature-256} header on
         * every incoming webhook POST request. Found in:
         * Meta for Developers → App → Settings → Basic → App Secret.
         *
         * <p>Signature verification is mandatory: when this property is blank/unset every
         * incoming webhook POST is rejected with HTTP 403. There is no "skip verification"
         * mode.</p>
         *
         * <p><strong>Never commit the real app secret to source control.</strong>
         * Inject it via an environment variable:
         * {@code holon.tenant.whatsapp.webhook.app-secret=${WHATSAPP_APP_SECRET}}</p>
         */
        private String appSecret;

        /**
         * Mapping from Meta {@code phone_number_id} (found in the webhook payload at
         * {@code entry[].changes[].value.metadata.phone_number_id}) to the owning tenant id.
         * This is the primary and safe way to resolve the tenant for an inbound webhook.
         */
        private Map<String, String> phoneNumberTenantMap = new LinkedHashMap<>();

        /**
         * Legacy fallback: when {@code true}, a caller-supplied {@code tenantId} query
         * parameter (or path variable) is accepted when no phone-number-id mapping matches.
         * Off by default because it is caller-controlled; enable only for backwards
         * compatibility with single-tenant deployments.
         */
        private boolean allowTenantIdQueryParam = false;

        /** Whether to enable the webhook controller. Default: {@code true}. */
        private boolean enabled = true;

        public String getVerifyToken() { return verifyToken; }
        public void setVerifyToken(String v) { this.verifyToken = v; }
        public String getAppSecret() { return appSecret; }
        public void setAppSecret(String v) { this.appSecret = v; }
        public Map<String, String> getPhoneNumberTenantMap() { return phoneNumberTenantMap; }
        public void setPhoneNumberTenantMap(Map<String, String> v) { this.phoneNumberTenantMap = v; }
        public boolean isAllowTenantIdQueryParam() { return allowTenantIdQueryParam; }
        public void setAllowTenantIdQueryParam(boolean v) { this.allowTenantIdQueryParam = v; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
    }
}
