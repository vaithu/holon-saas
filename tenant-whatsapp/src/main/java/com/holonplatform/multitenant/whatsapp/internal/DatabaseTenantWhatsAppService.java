package com.holonplatform.multitenant.whatsapp.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.whatsapp.TenantWhatsAppService;
import com.holonplatform.multitenant.whatsapp.WhatsAppBusinessMessage;
import com.holonplatform.multitenant.whatsapp.WhatsAppBusinessSendResult;
import com.holonplatform.multitenant.whatsapp.WhatsAppConversation;
import com.holonplatform.multitenant.whatsapp.WhatsAppConversationType;
import com.holonplatform.multitenant.whatsapp.WhatsAppDeliveryStatus;
import com.holonplatform.multitenant.whatsapp.WhatsAppMessage;
import com.holonplatform.multitenant.whatsapp.WhatsAppMessageType;
import com.holonplatform.multitenant.whatsapp.WhatsAppTemplate;
import com.holonplatform.multitenant.whatsapp.WhatsAppUsageStats;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppClientProvider;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppCloudApiClient;
import com.holonplatform.multitenant.whatsapp.config.TenantWhatsAppProperties;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppConversationWindowClosedException;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppException;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppQuotaExceededException;
import com.holonplatform.multitenant.whatsapp.service.ConversationWindowTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Database-backed {@link TenantWhatsAppService} implementation.
 *
 * <p>
 * The message log ({@link WhatsAppMessage}) and the 24-hour conversation window state
 * ({@link WhatsAppConversation}, via {@link ConversationWindowTracker}) are persisted via Holon
 * Datastore, so neither message history nor active conversation windows are lost across a
 * service restart.
 * </p>
 *
 * <p><strong>Do not annotate with {@code @Service}</strong> — this class is created exclusively
 * by {@link com.holonplatform.multitenant.whatsapp.config.TenantWhatsAppAutoConfiguration} via a
 * {@code @Bean} method, which ensures that the Jackson {@code ObjectMapper} is already available
 * when the constructor runs.</p>
 *
 * <h3>Fail-closed behaviour</h3>
 * <ul>
 *   <li>Every tenant-scoped public method validates the supplied {@code tenantId} against
 *       {@link TenantContext#requireMatchingTenant(String)}; a mismatch throws
 *       {@link com.holonplatform.multitenant.exception.TenantMismatchException}.</li>
 *   <li>Send operations resolve the Cloud API client first and throw
 *       {@link com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException}
 *       when the module (or tenant, in DEDICATED mode) has no usable credentials.</li>
 *   <li>{@link #sendTextMessage} and {@link #sendMediaMessage} require an open 24-hour service
 *       window and throw {@link WhatsAppConversationWindowClosedException} otherwise; they never
 *       log a placeholder or persist a {@code QUEUED} no-op.</li>
 * </ul>
 *
 * <h3>Transactions and network I/O</h3>
 * <p>Outbound Meta Cloud API calls are executed <em>outside</em> any database transaction. The
 * service uses a {@link TransactionOperations} (a Spring {@code TransactionTemplate}) only around
 * the persistence phases, so a connection and tenant schema are never pinned across HTTP I/O.</p>
 *
 * <h3>Marketing quota enforcement</h3>
 * <p>The current month's marketing usage is derived from the persisted message log (counting
 * non-failed {@link WhatsAppConversationType#MARKETING} rows). The plan is read from the tenant
 * bound to the current operation (which {@code requireMatchingTenant} has verified to be the
 * operation's tenant); if no tenant is bound the conservative {@link TenantPlan#FREE} limit
 * applies. Limits come from {@code holon.tenant.whatsapp.plan-marketing-limits} with
 * {@code -1} meaning unlimited. As before, check-then-insert is not atomic under extreme
 * concurrency.</p>
 */
public class DatabaseTenantWhatsAppService implements TenantWhatsAppService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseTenantWhatsAppService.class);

    private final ConversationWindowTracker windowTracker;
    private final WhatsAppMessageDatastoreHelper messageDatastoreHelper;
    private final TenantWhatsAppProperties properties;
    private final ObjectMapper objectMapper;
    private final WhatsAppClientProvider clientProvider;
    private final TransactionOperations transactions;

    /**
     * Backwards-compatible constructor: resolves the client from
     * {@code holon.tenant.whatsapp.shared.*} (SHARED mode) and runs persistence operations
     * without an explicit transaction template.
     */
    public DatabaseTenantWhatsAppService(ConversationWindowTracker windowTracker,
                                          WhatsAppMessageDatastoreHelper messageDatastoreHelper,
                                          TenantWhatsAppProperties properties,
                                          ObjectMapper objectMapper) {
        this(windowTracker, messageDatastoreHelper, properties, objectMapper,
                new DefaultWhatsAppClientProvider(properties, null), null);
    }

    public DatabaseTenantWhatsAppService(ConversationWindowTracker windowTracker,
                                          WhatsAppMessageDatastoreHelper messageDatastoreHelper,
                                          TenantWhatsAppProperties properties,
                                          ObjectMapper objectMapper,
                                          WhatsAppClientProvider clientProvider,
                                          TransactionOperations transactions) {
        this.windowTracker = Objects.requireNonNull(windowTracker, "windowTracker must not be null");
        this.messageDatastoreHelper = Objects.requireNonNull(messageDatastoreHelper,
                "messageDatastoreHelper must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clientProvider = Objects.requireNonNull(clientProvider, "clientProvider must not be null");
        this.transactions = transactions;
    }

    // ─── Sending ──────────────────────────────────────────────────────────────

    @Override
    public WhatsAppMessage sendTextMessage(String tenantId, String to, String text) {
        String tid = resolveTenantId(tenantId);
        // Fail closed before touching any state: no credentials → explicit exception.
        WhatsAppCloudApiClient client = clientProvider.clientFor(tid);

        boolean hasFreeWindow = inTransaction(() -> windowTracker.hasOpenFreeWindow(tid, to));
        if (!hasFreeWindow) {
            throw new WhatsAppConversationWindowClosedException(tid, to);
        }

        WhatsAppMessage.Builder builder = WhatsAppMessage.builder()
                .tenantId(tid)
                .to(to)
                .type(WhatsAppMessageType.TEXT)
                .conversationType(WhatsAppConversationType.SERVICE)
                .content(text)
                .freeConversation(true);

        return executeAndPersist(tid, to, builder, WhatsAppConversationType.SERVICE,
                () -> client.sendText(to, text));
    }

    @Override
    public WhatsAppMessage sendTemplateMessage(String tenantId, String to,
                                               String templateName, String language,
                                               Map<String, String> params) {
        String tid = resolveTenantId(tenantId);
        WhatsAppCloudApiClient client = clientProvider.clientFor(tid);
        Map<String, String> safeParams = params != null ? params : Map.of();

        // Resolve the template category to determine cost (remote fetch, outside any transaction).
        WhatsAppConversationType category = resolveTemplateCategory(tid, templateName, client);

        // Enforce marketing quota BEFORE sending.
        if (category == WhatsAppConversationType.MARKETING) {
            inTransaction(() -> {
                enforceMarketingQuota(tid);
                return null;
            });
        }

        WhatsAppMessage.Builder builder = WhatsAppMessage.builder()
                .tenantId(tid)
                .to(to)
                .type(WhatsAppMessageType.TEMPLATE)
                .conversationType(category)
                .templateName(templateName)
                .templateParams(safeParams)
                .content("[Template: " + templateName + "]")
                .freeConversation(category.isFree());

        return executeAndPersist(tid, to, builder, category, () -> {
            List<String> paramValues = new ArrayList<>(safeParams.values());
            return client.sendTemplate(to, templateName, language, paramValues);
        });
    }

    @Override
    public WhatsAppMessage sendMediaMessage(String tenantId, String to,
                                            WhatsAppMessageType mediaType,
                                            String mediaUrl, String caption) {
        String tid = resolveTenantId(tenantId);
        WhatsAppCloudApiClient client = clientProvider.clientFor(tid);

        boolean hasFreeWindow = inTransaction(() -> windowTracker.hasOpenFreeWindow(tid, to));
        if (!hasFreeWindow) {
            throw new WhatsAppConversationWindowClosedException(tid, to);
        }

        WhatsAppMessage.Builder builder = WhatsAppMessage.builder()
                .tenantId(tid)
                .to(to)
                .type(mediaType)
                .conversationType(WhatsAppConversationType.SERVICE)
                .content(caption != null ? caption : mediaUrl)
                .freeConversation(true);

        return executeAndPersist(tid, to, builder, WhatsAppConversationType.SERVICE,
                () -> client.sendMedia(to, mediaType.name().toLowerCase(), mediaUrl, caption));
    }

    // ─── Business document sending ────────────────────────────────────────────

    @Override
    public WhatsAppBusinessSendResult sendBusinessMessage(String tenantId,
                                                          WhatsAppBusinessMessage message) {
        String tid = resolveTenantId(tenantId);
        Objects.requireNonNull(message, "message");

        String to = message.to();
        boolean hasFreeWindow = inTransaction(() -> windowTracker.hasOpenFreeWindow(tid, to));

        WhatsAppMessage notification;

        if (hasFreeWindow) {
            // Free service window open → send a plain-text summary (no template slot consumed)
            String text = buildBusinessTextSummary(message);
            notification = sendTextMessage(tid, to, text);
        } else {
            // No open window → send the appropriate UTILITY template (free)
            String templateName = resolveBusinessTemplateName(message);
            Map<String, String> params = buildBusinessTemplateParams(message);
            notification = sendTemplateMessage(tid, to, templateName,
                    message.language(), params);
        }

        // Optionally attach the PDF document. Media messages require an open service window;
        // a UTILITY template just opened one, a charged template window does not allow media.
        WhatsAppMessage attachmentMsg = null;
        boolean windowOpenForMedia = message.documentUrl() != null && !message.documentUrl().isBlank()
                && inTransaction(() -> windowTracker.hasOpenFreeWindow(tid, to));
        if (windowOpenForMedia) {
            String caption = buildDocumentCaption(message);
            attachmentMsg = sendMediaMessage(tid, to,
                    WhatsAppMessageType.DOCUMENT, message.documentUrl(), caption);
        } else if (message.documentUrl() != null && !message.documentUrl().isBlank()) {
            log.warn("Skipping document attachment for tenant {} / {}: no free 24-hour service window is open",
                    tid, to);
        }

        return WhatsAppBusinessSendResult.of(notification, attachmentMsg);
    }

    // ─── Business message helpers ─────────────────────────────────────────────

    private String resolveBusinessTemplateName(WhatsAppBusinessMessage message) {
        if (message.templateName() != null && !message.templateName().isBlank()) {
            return message.templateName();
        }
        String name = message.messageType().getDefaultTemplateName();
        if (name == null) {
            throw new IllegalArgumentException(
                    "CUSTOM WhatsAppBusinessMessage must supply a templateName()");
        }
        return name;
    }

    private Map<String, String> buildBusinessTemplateParams(WhatsAppBusinessMessage message) {
        Map<String, String> params = new LinkedHashMap<>();
        // Standard positional params used by the seeded UTILITY templates:
        // {{1}} reference number, {{2}} amount, {{3}} currency, {{4}} date, {{5}} URL (optional)
        if (message.referenceNumber() != null)
            params.put("1", message.referenceNumber());
        if (message.amount() != null)
            params.put("2", message.amount().toPlainString());
        if (message.currency() != null)
            params.put("3", message.currency());
        if (message.dueDate() != null)
            params.put("4", message.dueDate().format(DateTimeFormatter.ISO_LOCAL_DATE));
        if (message.documentUrl() != null && !message.documentUrl().isBlank())
            params.put("5", message.documentUrl());
        // Merge any extra caller-supplied params (they can override)
        params.putAll(message.extraParams());
        return params;
    }

    private String buildBusinessTextSummary(WhatsAppBusinessMessage message) {
        // Used when a free 24-hour service window is open
        String ref  = Objects.toString(message.referenceNumber(), "");
        String amt  = message.amount() != null
                ? message.amount().toPlainString() + " " + Objects.toString(message.currency(), "")
                : "";
        String date = message.dueDate() != null
                ? message.dueDate().format(DateTimeFormatter.ofPattern("MMM d, yyyy"))
                : "";
        return switch (message.messageType()) {
            case INVOICE ->
                    "📄 Invoice " + ref + " for " + amt + " is ready. Due: " + date
                    + (message.documentUrl() != null ? "\n🔗 " + message.documentUrl() : "");
            case QUOTATION ->
                    "📋 Quotation " + ref + " for " + amt + " is attached. Valid until: " + date
                    + (message.documentUrl() != null ? "\n🔗 " + message.documentUrl() : "");
            case PAYMENT_REMINDER ->
                    "🔔 Reminder: Invoice " + ref + " for " + amt + " is due on " + date + ".";
            case PAYMENT_OVERDUE ->
                    "⚠️ OVERDUE: Invoice " + ref + " for " + amt + " was due on " + date
                    + ". Please settle at your earliest convenience.";
            case CUSTOM ->
                    "📢 " + Objects.toString(message.referenceNumber(), "")
                    + (amt.isBlank() ? "" : " – " + amt);
        };
    }

    private String buildDocumentCaption(WhatsAppBusinessMessage message) {
        return switch (message.messageType()) {
            case INVOICE          -> "Invoice " + Objects.toString(message.referenceNumber(), "");
            case QUOTATION        -> "Quotation " + Objects.toString(message.referenceNumber(), "");
            case PAYMENT_REMINDER -> "Invoice " + Objects.toString(message.referenceNumber(), "") + " (Payment reminder)";
            case PAYMENT_OVERDUE  -> "Invoice " + Objects.toString(message.referenceNumber(), "") + " (Overdue)";
            case CUSTOM           -> Objects.toString(message.referenceNumber(), "Document");
        };
    }

    // ─── Window queries ────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public boolean hasOpenServiceWindow(String tenantId, String customerPhone) {
        String tid = resolveTenantId(tenantId);
        return windowTracker.hasOpenFreeWindow(tid, customerPhone);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<WhatsAppConversation> getConversationWindow(String tenantId, String customerPhone) {
        String tid = resolveTenantId(tenantId);
        return windowTracker.getWindow(tid, customerPhone);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<WhatsAppMessage> getMessageStatus(String tenantId, String localId) {
        String tid = resolveTenantId(tenantId);
        return messageDatastoreHelper.findByLocalId(localId)
                .filter(m -> tid.equals(m.tenantId()));
    }

    // ─── Message history ──────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<WhatsAppMessage> listMessages(String tenantId, int offset, int limit) {
        String tid = resolveTenantId(tenantId);
        // findByTenantId already returns newest-first (createdAt desc)
        List<WhatsAppMessage> all = messageDatastoreHelper.findByTenantId(tid);
        int from = Math.min(offset, all.size());
        int to   = Math.min(offset + limit, all.size());
        return all.subList(from, to);
    }

    @Override
    @Transactional(readOnly = true)
    public long countMessages(String tenantId) {
        String tid = resolveTenantId(tenantId);
        return messageDatastoreHelper.countByTenantId(tid);
    }

    @Override
    @Transactional(readOnly = true)
    public List<WhatsAppMessage> listMessagesByPhone(String tenantId, String customerPhone) {
        String tid = resolveTenantId(tenantId);
        return messageDatastoreHelper.findByTenantIdAndPhone(tid, customerPhone);
    }

    // ─── Templates ────────────────────────────────────────────────────────────

    @Override
    public List<WhatsAppTemplate> listTemplates(String tenantId) {
        String tid = resolveTenantId(tenantId);
        WhatsAppCloudApiClient client = clientProvider.clientFor(tid);
        return listTemplates(tid, client);
    }

    private List<WhatsAppTemplate> listTemplates(String tenantId, WhatsAppCloudApiClient client) {
        List<WhatsAppTemplate> live = client.fetchTemplates();
        return live != null ? live : List.of();
    }

    // ─── Usage stats ──────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public WhatsAppUsageStats getUsageStats(String tenantId, YearMonth yearMonth) {
        String tid = resolveTenantId(tenantId);
        List<WhatsAppMessage> inPeriod = messagesInMonth(tid, yearMonth);

        long freeCount = inPeriod.stream().filter(WhatsAppMessage::freeConversation).count();
        long chargedCount = inPeriod.size() - freeCount;

        Map<WhatsAppConversationType, Long> byType = inPeriod.stream()
                .collect(Collectors.groupingBy(WhatsAppMessage::conversationType, Collectors.counting()));

        // Rough cost estimate: MARKETING ≈ $0.025/conv, AUTHENTICATION ≈ $0.03/msg
        double costEstimate = byType.getOrDefault(WhatsAppConversationType.MARKETING, 0L) * 0.025
                + byType.getOrDefault(WhatsAppConversationType.AUTHENTICATION, 0L) * 0.03;

        int openWindows = windowTracker.openWindowsForTenant(tid).size();

        return WhatsAppUsageStats.builder(tid, yearMonth)
                .totalMessages(inPeriod.size())
                .freeMessages(freeCount)
                .chargedMessages(chargedCount)
                .openWindows(openWindows)
                .estimatedCostUsd(costEstimate)
                .count(WhatsAppConversationType.SERVICE,
                        byType.getOrDefault(WhatsAppConversationType.SERVICE, 0L))
                .count(WhatsAppConversationType.UTILITY,
                        byType.getOrDefault(WhatsAppConversationType.UTILITY, 0L))
                .count(WhatsAppConversationType.AUTHENTICATION,
                        byType.getOrDefault(WhatsAppConversationType.AUTHENTICATION, 0L))
                .count(WhatsAppConversationType.MARKETING,
                        byType.getOrDefault(WhatsAppConversationType.MARKETING, 0L))
                .build();
    }

    // ─── Webhook processing ───────────────────────────────────────────────────

    /**
     * Processes a Meta webhook payload. Processing is idempotent: inbound messages are keyed by
     * the Meta message id and a redelivered id is skipped; status updates are no-ops when the
     * message already has that status (or a later one). Parse and processing failures are
     * propagated as {@link WhatsAppException} instead of being swallowed.
     */
    @Override
    @Transactional
    public void processWebhookPayload(String tenantId, String payload) {
        String tid = resolveTenantId(tenantId);
        Map<String, Object> root;
        try {
            root = objectMapper.readValue(payload, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new WhatsAppException(
                    "Failed to parse WhatsApp webhook payload for tenant " + tid + ": " + e.getMessage(), e);
        }
        if (root == null) {
            return;
        }
        List<?> entries = asList(root.get("entry"), "entry");
        if (entries == null) return;

        for (Object entry : entries) {
            Map<?, ?> entryMap = asMap(entry, "entry");
            List<?> changes = asList(entryMap.get("changes"), "changes");
            if (changes == null) continue;
            for (Object change : changes) {
                processChange(tid, asMap(change, "change"));
            }
        }
    }

    // ─── Internal helpers ─────────────────────────────────────────────────────

    private void processChange(String tenantId, Map<?, ?> change) {
        Map<?, ?> value = asMap(change.get("value"), "value");
        if (value == null) return;

        Map<?, ?> metadata = asMap(value.get("metadata"), "metadata");
        String businessPhone = metadata != null ? stringValue(metadata.get("display_phone_number")) : null;
        if (businessPhone == null && metadata != null) {
            businessPhone = stringValue(metadata.get("phone_number_id"));
        }
        if (businessPhone == null) {
            businessPhone = "unknown";
        }

        // Process inbound messages (opens a free service window). Idempotent on Meta message id.
        List<?> messages = asList(value.get("messages"), "messages");
        if (messages != null) {
            for (Object msg : messages) {
                Map<?, ?> m = asMap(msg, "message");
                if (m == null) continue;
                String metaMessageId = stringValue(m.get("id"));
                String from = stringValue(m.get("from"));
                if (metaMessageId == null || from == null) {
                    continue;
                }
                if (messageDatastoreHelper.findByMessageId(tenantId, metaMessageId).isPresent()) {
                    log.debug("Duplicate WhatsApp webhook message {} for tenant {} – skipped",
                            metaMessageId, tenantId);
                    continue;
                }
                WhatsAppMessage inbound = WhatsAppMessage.builder()
                        .tenantId(tenantId)
                        .messageId(metaMessageId)
                        .from(from)
                        .to(businessPhone)
                        .type(inboundMessageType(stringValue(m.get("type"))))
                        .conversationType(WhatsAppConversationType.SERVICE)
                        .content(extractInboundContent(m))
                        .status(WhatsAppDeliveryStatus.DELIVERED)
                        .freeConversation(true)
                        .build();
                messageDatastoreHelper.save(inbound);
                windowTracker.registerInboundMessage(tenantId, from);
                log.debug("Inbound message {} from {} – service window opened for tenant {}",
                        metaMessageId, from, tenantId);
            }
        }

        // Process delivery status updates
        List<?> statuses = asList(value.get("statuses"), "statuses");
        if (statuses != null) {
            for (Object s : statuses) {
                Map<?, ?> statusMap = asMap(s, "status");
                if (statusMap == null) continue;
                String metaId = stringValue(statusMap.get("id"));
                String statusStr = stringValue(statusMap.get("status"));
                if (metaId != null && statusStr != null) {
                    updateDeliveryStatus(tenantId, metaId, statusStr);
                }
            }
        }
    }

    private void updateDeliveryStatus(String tenantId, String metaMessageId, String statusStr) {
        WhatsAppDeliveryStatus newStatus = switch (statusStr.toLowerCase()) {
            case "sent" -> WhatsAppDeliveryStatus.SENT;
            case "delivered" -> WhatsAppDeliveryStatus.DELIVERED;
            case "read" -> WhatsAppDeliveryStatus.READ;
            case "failed" -> WhatsAppDeliveryStatus.FAILED;
            default -> WhatsAppDeliveryStatus.PENDING;
        };

        Instant now = Instant.now();
        messageDatastoreHelper.findByMessageId(tenantId, metaMessageId).ifPresent(m -> {
            if (m.status() == newStatus || m.status() == WhatsAppDeliveryStatus.READ) {
                return; // already applied / terminal status — keep webhook idempotent
            }
            WhatsAppMessage.Builder updated = m.toBuilder().status(newStatus);
            if (newStatus == WhatsAppDeliveryStatus.DELIVERED) {
                if (m.deliveredAt() == null) {
                    updated.deliveredAt(now);
                }
            } else if (newStatus == WhatsAppDeliveryStatus.READ) {
                if (m.deliveredAt() == null) {
                    updated.deliveredAt(now);
                }
                updated.readAt(now);
            }
            messageDatastoreHelper.save(updated.build());
        });
    }

    private WhatsAppMessage executeAndPersist(String tenantId, String to,
                                               WhatsAppMessage.Builder builder,
                                               WhatsAppConversationType convType,
                                               Supplier<String> apiCall) {
        // Network call happens OUTSIDE any database transaction.
        String metaId = null;
        WhatsAppDeliveryStatus finalStatus;
        String errorCode = null, errorMessage = null;
        try {
            metaId = apiCall.get();
            if (metaId == null) {
                finalStatus = WhatsAppDeliveryStatus.FAILED;
                errorCode = "SEND_ERROR";
                errorMessage = "Meta Cloud API returned no message id";
            } else {
                finalStatus = WhatsAppDeliveryStatus.SENT;
            }
        } catch (Exception e) {
            log.error("WhatsApp send failed for tenant {}: {}", tenantId, e.getMessage());
            finalStatus = WhatsAppDeliveryStatus.FAILED;
            errorCode = "SEND_ERROR";
            errorMessage = e.getMessage();
        }

        WhatsAppMessage message = builder
                .messageId(metaId)
                .status(finalStatus)
                .sentAt(finalStatus == WhatsAppDeliveryStatus.SENT ? Instant.now() : null)
                .errorCode(errorCode)
                .errorMessage(errorMessage)
                .build();

        WhatsAppDeliveryStatus persistedStatus = finalStatus;
        return inTransaction(() -> {
            messageDatastoreHelper.save(message);
            if (persistedStatus != WhatsAppDeliveryStatus.FAILED) {
                if (convType == WhatsAppConversationType.SERVICE) {
                    windowTracker.recordOutboundMessage(tenantId, to);
                } else {
                    windowTracker.registerOutboundTemplate(tenantId, to, convType);
                }
            }
            return message;
        });
    }

    /**
     * Enforces the plan-based monthly marketing quota by counting non-failed MARKETING
     * messages already persisted for the operation's tenant this month. The plan is taken from
     * the bound {@link TenantContext} only when it belongs to the operation's tenant (guaranteed
     * by {@link #resolveTenantId(String)}); otherwise the conservative FREE plan applies.
     */
    private void enforceMarketingQuota(String tenantId) {
        TenantPlan plan = TenantContext.get()
                .filter(td -> tenantId.equals(td.tenantId()))
                .map(TenantDetails::plan)
                .orElse(TenantPlan.FREE);

        int limit = resolveMarketingLimit(plan);
        if (limit < 0 || limit == Integer.MAX_VALUE) return;

        long current = messagesInMonth(tenantId, YearMonth.now()).stream()
                .filter(m -> m.conversationType() == WhatsAppConversationType.MARKETING)
                .filter(m -> m.status() != WhatsAppDeliveryStatus.FAILED)
                .count();

        if (current >= limit) {
            throw new WhatsAppQuotaExceededException(tenantId, limit, (int) current);
        }
    }

    private int resolveMarketingLimit(TenantPlan plan) {
        Map<String, Integer> configured = properties.getPlanMarketingLimits();
        if (configured != null) {
            Integer value = configured.get(plan.name());
            if (value != null) {
                return value;
            }
        }
        return switch (plan) {
            case FREE -> 50;
            case STARTER -> 200;
            case PROFESSIONAL -> 2000;
            case ENTERPRISE -> -1;
        };
    }

    /** Returns all messages persisted for a tenant within the given calendar month (UTC). */
    private List<WhatsAppMessage> messagesInMonth(String tenantId, YearMonth yearMonth) {
        Instant monthStart = yearMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant monthEnd = yearMonth.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return messageDatastoreHelper.findByTenantIdAndCreatedAtBetween(tenantId, monthStart, monthEnd);
    }

    private WhatsAppConversationType resolveTemplateCategory(String tenantId, String templateName,
                                                             WhatsAppCloudApiClient client) {
        return listTemplates(tenantId, client).stream()
                .filter(t -> t.name().equalsIgnoreCase(templateName))
                .map(WhatsAppTemplate::category)
                .findFirst()
                .orElse(WhatsAppConversationType.UTILITY); // default to free if unknown
    }

    /**
     * Validates the caller-supplied tenant id against the bound context and returns the tenant
     * id to use for the operation. When a tenant is bound it is authoritative; otherwise the
     * validated argument is used.
     */
    private String resolveTenantId(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);
        return TenantContext.currentTenantId().orElse(tenantId);
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactions == null) {
            return action.get();
        }
        return transactions.execute(status -> action.get());
    }

    // ─── Webhook payload parsing helpers ──────────────────────────────────────

    private static List<?> asList(Object value, String field) {
        if (value == null) return null;
        if (value instanceof List<?> list) return list;
        throw new WhatsAppException("Malformed WhatsApp webhook payload: '" + field + "' is not a list");
    }

    private static Map<?, ?> asMap(Object value, String field) {
        if (value == null) return null;
        if (value instanceof Map<?, ?> map) return map;
        throw new WhatsAppException("Malformed WhatsApp webhook payload: '" + field + "' is not an object");
    }

    private static String stringValue(Object value) {
        return value != null ? value.toString() : null;
    }

    private static WhatsAppMessageType inboundMessageType(String type) {
        if (type == null) return WhatsAppMessageType.TEXT;
        return switch (type.toLowerCase()) {
            case "image" -> WhatsAppMessageType.IMAGE;
            case "document" -> WhatsAppMessageType.DOCUMENT;
            case "audio" -> WhatsAppMessageType.AUDIO;
            case "video" -> WhatsAppMessageType.VIDEO;
            case "sticker" -> WhatsAppMessageType.STICKER;
            case "location" -> WhatsAppMessageType.LOCATION;
            case "contacts" -> WhatsAppMessageType.CONTACTS;
            case "interactive" -> WhatsAppMessageType.INTERACTIVE;
            case "reaction" -> WhatsAppMessageType.REACTION;
            default -> WhatsAppMessageType.TEXT;
        };
    }

    private static String extractInboundContent(Map<?, ?> message) {
        String type = stringValue(message.get("type"));
        if (type == null) return null;
        Map<?, ?> payload = asMap(message.get(type), type);
        if (payload == null) return null;
        String body = stringValue(payload.get("body"));
        if (body != null) return body;
        String caption = stringValue(payload.get("caption"));
        if (caption != null) return caption;
        return stringValue(payload.get("id"));
    }
}
