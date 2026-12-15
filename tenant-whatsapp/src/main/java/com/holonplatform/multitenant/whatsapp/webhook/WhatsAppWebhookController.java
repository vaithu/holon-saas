package com.holonplatform.multitenant.whatsapp.webhook;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.whatsapp.TenantWhatsAppService;
import com.holonplatform.multitenant.whatsapp.config.TenantWhatsAppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * Handles incoming Meta Platform webhook callbacks for WhatsApp Business.
 *
 * <h3>Endpoint: {@code /webhook/whatsapp}</h3>
 * <ul>
 *   <li>{@code GET}  – Meta verification challenge (one-time setup)</li>
 *   <li>{@code POST} – Real-time message &amp; status update notifications</li>
 * </ul>
 *
 * <h3>Security</h3>
 * <ul>
 *   <li>The {@code X-Hub-Signature-256} HMAC-SHA256 signature is <strong>always</strong>
 *       required. When {@code holon.tenant.whatsapp.webhook.app-secret} is unset the webhook
 *       fails closed and rejects the request (HTTP 403).</li>
 *   <li>The webhook verification token has no default; GET verification fails closed when
 *       {@code holon.tenant.whatsapp.webhook.verify-token} is unset.</li>
 *   <li>The tenant is resolved from the payload's
 *       {@code entry[].changes[].value.metadata.phone_number_id} via the configured
 *       {@code holon.tenant.whatsapp.webhook.phone-number-tenant-map}. A caller-supplied
 *       {@code tenantId} query parameter (or path variable) is only honoured when
 *       {@code holon.tenant.whatsapp.webhook.allow-tenant-id-query-param=true} (legacy
 *       fallback, off by default) or when it matches the configured mapping.</li>
 * </ul>
 *
 * <p>The resolved tenant is bound to {@link TenantContext} for the duration of webhook
 * processing, so the service operates on that tenant's schema. Processing failures are
 * surfaced as HTTP 500 (so Meta retries) instead of being silently acknowledged.</p>
 *
 * <h3>Cost benefit of webhook processing</h3>
 * <p>Every inbound user message received here <em>opens a free 24-hour service window</em>
 * via {@link com.holonplatform.multitenant.whatsapp.service.ConversationWindowTracker}.
 * This allows the application to reply without paying for a new conversation – the single
 * most important technique for reducing WhatsApp API costs.</p>
 *
 * <h3>Configuring webhooks in Meta Business Manager</h3>
 * <pre>
 *   Callback URL : https://&lt;your-domain&gt;/webhook/whatsapp
 *   Verify token : ${holon.tenant.whatsapp.webhook.verify-token}
 *   Subscribe to: messages
 * </pre>
 *
 * <p>The webhook path must be excluded from tenant-context resolution (for example via
 * {@code holon.tenant.ignored-paths=/webhook/whatsapp/**}); the controller resolves and binds
 * the tenant itself.</p>
 */
@RestController
@RequestMapping("/webhook/whatsapp")
@ConditionalOnProperty(name = "holon.tenant.whatsapp.webhook.enabled", havingValue = "true", matchIfMissing = true)
public class WhatsAppWebhookController {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppWebhookController.class);

    private final TenantWhatsAppService whatsAppService;
    private final TenantWhatsAppProperties properties;
    private final ObjectMapper objectMapper;
    /** Optional: loads the full tenant details for the resolved tenant. */
    private final TenantDetailsLoader tenantDetailsLoader;

    public WhatsAppWebhookController(TenantWhatsAppService whatsAppService,
                                      TenantWhatsAppProperties properties) {
        this(whatsAppService, properties, null, null);
    }

    public WhatsAppWebhookController(TenantWhatsAppService whatsAppService,
                                      TenantWhatsAppProperties properties,
                                      ObjectMapper objectMapper,
                                      TenantDetailsLoader tenantDetailsLoader) {
        this.whatsAppService = whatsAppService;
        this.properties = properties;
        this.objectMapper = objectMapper != null ? objectMapper : JsonMapper.builder().build();
        this.tenantDetailsLoader = tenantDetailsLoader;
    }

    // ─── GET – Meta verification challenge ───────────────────────────────────

    /**
     * Meta calls this once during webhook setup to verify the endpoint.
     * Responds with the challenge value only when a verify token is configured and matches.
     */
    @GetMapping
    public ResponseEntity<String> verify(
            @RequestParam("hub.mode") String mode,
            @RequestParam("hub.verify_token") String token,
            @RequestParam("hub.challenge") String challenge) {

        if ("subscribe".equals(mode) && matchesVerifyToken(token)) {
            log.info("WhatsApp webhook verified successfully");
            return ResponseEntity.ok(challenge);
        }
        log.warn("WhatsApp webhook verification failed – invalid verify_token or verify-token not configured");
        return ResponseEntity.status(403).body("Forbidden");
    }

    // ─── POST – incoming events ───────────────────────────────────────────────

    /**
     * Receives inbound messages and delivery status updates from Meta.
     *
     * <p>The signature is verified before anything else; requests with a missing/invalid
     * signature, or any request when the app secret is not configured, are rejected with
     * HTTP 403.</p>
     */
    @PostMapping
    public ResponseEntity<Void> receive(@RequestBody String payload,
                                         @RequestParam(value = "tenantId", required = false)
                                         String tenantIdParam,
                                         @RequestHeader(value = "X-Hub-Signature-256", required = false)
                                         String signatureHeader) {
        return handle(payload, tenantIdParam, signatureHeader);
    }

    // ─── Tenant-specific endpoint (legacy / DEDICATED mode) ──────────────────

    @GetMapping("/{tenantId}")
    public ResponseEntity<String> verifyTenant(
            @PathVariable String tenantId,
            @RequestParam("hub.mode") String mode,
            @RequestParam("hub.verify_token") String token,
            @RequestParam("hub.challenge") String challenge) {
        return verify(mode, token, challenge);
    }

    @PostMapping("/{tenantId}")
    public ResponseEntity<Void> receiveTenant(@PathVariable String tenantId,
                                               @RequestBody String payload,
                                               @RequestHeader(value = "X-Hub-Signature-256", required = false)
                                               String signatureHeader) {
        return handle(payload, tenantId, signatureHeader);
    }

    // ─── Core handling ────────────────────────────────────────────────────────

    private ResponseEntity<Void> handle(String payload, String tenantHint, String signatureHeader) {
        // ── Security: verify Meta HMAC-SHA256 signature (fail closed) ─────────
        if (!isValidSignature(payload, signatureHeader)) {
            log.warn("WhatsApp webhook POST rejected — invalid or missing X-Hub-Signature-256 " +
                    "(or app-secret not configured)");
            return ResponseEntity.status(403).build();
        }

        String phoneNumberId;
        try {
            phoneNumberId = extractPhoneNumberId(payload);
        } catch (Exception e) {
            log.warn("WhatsApp webhook POST rejected — unreadable payload: {}", e.getMessage());
            return ResponseEntity.badRequest().build();
        }

        String tenantId = resolveTenantId(phoneNumberId, tenantHint);
        if (tenantId == null) {
            return ResponseEntity.badRequest().build();
        }

        TenantDetails tenantDetails;
        try {
            tenantDetails = resolveTenantDetails(tenantId);
        } catch (Exception e) {
            log.warn("WhatsApp webhook rejected — unable to resolve tenant '{}': {}", tenantId, e.getMessage());
            return ResponseEntity.status(403).build();
        }

        log.debug("WhatsApp webhook event for tenant '{}': {}…",
                tenantId, payload.length() > 120 ? payload.substring(0, 120) : payload);

        try {
            TenantContextTemplate.run(tenantDetails, () -> whatsAppService.processWebhookPayload(tenantId, payload));
        } catch (Exception e) {
            log.error("WhatsApp webhook processing failed for tenant '{}': {}", tenantId, e.getMessage(), e);
            return ResponseEntity.status(500).build();
        }
        return ResponseEntity.ok().build();
    }

    /**
     * Resolves the tenant from the payload's phone-number-id mapping, with an optional
     * explicitly-enabled legacy caller-supplied hint and a configured default fallback.
     *
     * @return the tenant id, or {@code null} when it cannot be safely resolved
     */
    private String resolveTenantId(String phoneNumberId, String tenantHint) {
        TenantWhatsAppProperties.WebhookConfig webhook = properties.getWebhook();
        Map<String, String> mapping = webhook != null ? webhook.getPhoneNumberTenantMap() : null;
        String mapped = (phoneNumberId != null && mapping != null) ? mapping.get(phoneNumberId) : null;

        if (mapped != null && !mapped.isBlank()) {
            if (tenantHint != null && !tenantHint.isBlank() && !mapped.equals(tenantHint)) {
                log.warn("WhatsApp webhook rejected — tenant hint '{}' does not match phone-number-id mapping '{}'",
                        tenantHint, mapped);
                return null;
            }
            return mapped;
        }

        boolean legacyAllowed = webhook != null && webhook.isAllowTenantIdQueryParam();
        if (legacyAllowed && tenantHint != null && !tenantHint.isBlank()) {
            return tenantHint;
        }

        String defaultTenantId = properties.getDefaultTenantId();
        if (defaultTenantId != null && !defaultTenantId.isBlank()) {
            return defaultTenantId;
        }

        log.warn("WhatsApp webhook rejected — no tenant mapping for phone-number-id '{}' and no default tenant configured",
                phoneNumberId);
        return null;
    }

    private TenantDetails resolveTenantDetails(String tenantId) {
        if (tenantDetailsLoader == null) {
            // Minimal details are sufficient to route the datasource to the tenant's schema.
            return TenantDetails.builder(tenantId).build();
        }
        return TenantContext.callInPlatformScope(() -> tenantDetailsLoader.load(tenantId));
    }

    private String extractPhoneNumberId(String payload) {
        Map<String, Object> root = objectMapper.readValue(payload,
                new tools.jackson.core.type.TypeReference<Map<String, Object>>() {});
        if (root == null) return null;
        Object entriesValue = root.get("entry");
        if (!(entriesValue instanceof List<?> entries) || entries.isEmpty()) return null;
        Object entryValue = entries.getFirst();
        if (!(entryValue instanceof Map<?, ?> entry)) return null;
        Object changesValue = entry.get("changes");
        if (!(changesValue instanceof List<?> changes) || changes.isEmpty()) return null;
        Object changeValue = changes.getFirst();
        if (!(changeValue instanceof Map<?, ?> change)) return null;
        Object valueValue = change.get("value");
        if (!(valueValue instanceof Map<?, ?> value)) return null;
        Object metadataValue = value.get("metadata");
        if (!(metadataValue instanceof Map<?, ?> metadata)) return null;
        Object phoneNumberId = metadata.get("phone_number_id");
        return phoneNumberId != null ? phoneNumberId.toString() : null;
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private boolean matchesVerifyToken(String token) {
        String expected = properties.getWebhook() != null ? properties.getWebhook().getVerifyToken() : null;
        if (expected == null || expected.isBlank() || token == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Verifies the {@code X-Hub-Signature-256} header using a constant-time HMAC comparison.
     *
     * <p>Fails closed: if {@code appSecret} is not configured (blank/null), {@code false} is
     * returned and the request is rejected. There is no development mode that skips
     * verification.</p>
     *
     * <p>Uses {@link MessageDigest#isEqual} for constant-time comparison to prevent
     * timing-oracle attacks that could allow an attacker to brute-force the secret.</p>
     */
    private boolean isValidSignature(String payload, String signatureHeader) {
        String appSecret = properties.getWebhook() != null ? properties.getWebhook().getAppSecret() : null;

        if (appSecret == null || appSecret.isBlank()) {
            log.warn("WhatsApp webhook app-secret is not configured — rejecting request (fail closed)");
            return false;
        }

        if (signatureHeader == null || signatureHeader.isBlank()) {
            log.warn("WhatsApp webhook missing X-Hub-Signature-256 header — rejecting request");
            return false;
        }

        try {
            // Compute expected: HMAC-SHA256(appSecret, rawBody)
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expectedBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));

            // Convert to lowercase hex string (same format as sha256=...)
            StringBuilder hex = new StringBuilder(expectedBytes.length * 2);
            for (byte b : expectedBytes) {
                hex.append(String.format("%02x", b));
            }
            String expected = "sha256=" + hex;

            // Constant-time comparison — prevents timing-oracle attacks
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.getBytes(StandardCharsets.UTF_8));

        } catch (Exception e) {
            log.warn("Failed to verify WhatsApp webhook signature: {}", e.getMessage());
            return false;
        }
    }
}
