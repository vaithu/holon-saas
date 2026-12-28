package com.holonplatform.multitenant.whatsapp.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantWhatsAppProperties} enforces at startup. Credentials are
 * deliberately not required — an application that has the module on its classpath without a
 * configured WABA still starts and fails when a message is sent — but a configuration that would
 * silently do the wrong thing is refused.
 */
class TenantWhatsAppPropertiesValidationTest {

    @Test
    void theShippedDefaultsAreValid() {
        assertThatCode(() -> new TenantWhatsAppProperties().validate()).doesNotThrowAnyException();
    }

    @Test
    void aBlankGraphApiVersionIsRejectedOnlyWhileTheModuleIsOn() {
        TenantWhatsAppProperties enabled = new TenantWhatsAppProperties();
        enabled.setApiVersion("  ");
        assertThatThrownBy(enabled::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.whatsapp.api-version");

        TenantWhatsAppProperties disabled = new TenantWhatsAppProperties();
        disabled.setEnabled(false);
        disabled.setApiVersion("");
        assertThatCode(disabled::validate).doesNotThrowAnyException();
    }

    @Test
    void aMarketingLimitMustBeUnlimitedOrALimit() {
        TenantWhatsAppProperties unlimited = new TenantWhatsAppProperties();
        unlimited.getPlanMarketingLimits().put("FREE", -1);
        assertThatCode(unlimited::validate).doesNotThrowAnyException();

        TenantWhatsAppProperties nonsense = new TenantWhatsAppProperties();
        nonsense.getPlanMarketingLimits().put("FREE", -2);
        assertThatThrownBy(nonsense::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.whatsapp.plan-marketing-limits.FREE");

        TenantWhatsAppProperties missing = new TenantWhatsAppProperties();
        missing.getPlanMarketingLimits().put("FREE", null);
        assertThatThrownBy(missing::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.whatsapp.plan-marketing-limits.FREE");
    }

    @Test
    void aBlankPlanKeyIsRejected() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        properties.getPlanMarketingLimits().put(" ", 10);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must not contain a null or blank key");
    }

    @Test
    void aPhoneNumberMappingMustNameATenant() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        Map<String, String> map = new LinkedHashMap<>();
        map.put("123456789012345", "  ");
        properties.getWebhook().setPhoneNumberTenantMap(map);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.whatsapp.webhook.phone-number-tenant-map.123456789012345");
    }

    @Test
    void aMissingNestedSectionIsRejected() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        properties.setWebhook(null);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.whatsapp.webhook");
    }
}