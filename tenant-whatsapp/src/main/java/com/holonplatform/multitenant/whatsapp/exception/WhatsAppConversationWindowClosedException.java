package com.holonplatform.multitenant.whatsapp.exception;

/**
 * Thrown when a text or media message is sent to a customer while no free 24-hour service
 * window is open for that recipient.
 *
 * <p>Meta rejects free-form messages outside an open customer service window. Use
 * {@link com.holonplatform.multitenant.whatsapp.TenantWhatsAppService#sendTemplateMessage}
 * (preferably a UTILITY template) to start a new conversation instead.</p>
 */
public class WhatsAppConversationWindowClosedException extends WhatsAppException {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final String recipient;

    public WhatsAppConversationWindowClosedException(String tenantId, String recipient) {
        super("No open 24-hour WhatsApp conversation window for tenant '%s' and recipient '%s'. "
                + "Use sendTemplateMessage(...) to start a new conversation."
                .formatted(tenantId, recipient));
        this.tenantId = tenantId;
        this.recipient = recipient;
    }

    public String getTenantId() { return tenantId; }
    public String getRecipient() { return recipient; }
}
