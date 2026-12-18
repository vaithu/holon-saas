package com.holonplatform.multitenant.settings;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.exception.TenantContextException;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.settings.internal.DatabaseTenantSettingsService;
import com.holonplatform.multitenant.settings.internal.TenantPlanSettingDefaultDatastoreHelper;
import com.holonplatform.multitenant.settings.internal.TenantSettingOverrideDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DatabaseTenantSettingsServiceTest {

    private TenantSettingOverrideDatastoreHelper overrideHelper;
    private TenantPlanSettingDefaultDatastoreHelper planDefaultHelper;
    private DatabaseTenantSettingsService service;

    private static final TenantSetting CUSTOM = TenantSetting.of("sales.currency", "USD", "Currency");

    @BeforeEach
    void setUp() {
        overrideHelper = mock(TenantSettingOverrideDatastoreHelper.class);
        planDefaultHelper = mock(TenantPlanSettingDefaultDatastoreHelper.class);
        service = new DatabaseTenantSettingsService(overrideHelper, planDefaultHelper);
        // Every tenant-scoped method now refuses a caller-supplied tenant id when nothing is
        // bound, so the default state of a test is the tenant it acts on. Tests that need a
        // different (or no) binding set it themselves.
        TenantContext.set(TenantDetails.builder("acme").plan(TenantPlan.PROFESSIONAL)
                .status(TenantStatus.ACTIVE).build());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static TenantSettingOverride override(String tenant, String key, String value) {
        return TenantSettingOverride.builder(tenant, key).settingValue(value).build();
    }

    private static TenantPlanSettingDefault planDefault(TenantPlan plan, String key, String value) {
        return TenantPlanSettingDefault.builder(plan, key).settingValue(value).build();
    }

    @Test
    @DisplayName("precedence: tenant override beats plan default and global default")
    void precedenceOverrideWins() {
        when(overrideHelper.findByTenantIdAndKey("acme", CUSTOM.key()))
                .thenReturn(Optional.of(override("acme", CUSTOM.key(), "EUR")));
        when(planDefaultHelper.findByPlanAndKey(TenantPlan.PROFESSIONAL, CUSTOM.key()))
                .thenReturn(Optional.of(planDefault(TenantPlan.PROFESSIONAL, CUSTOM.key(), "GBP")));

        assertThat(service.get("acme", TenantPlan.PROFESSIONAL, CUSTOM)).contains("EUR");
    }

    @Test
    @DisplayName("precedence: plan default is used when no tenant override exists")
    void precedencePlanDefaultWinsOverGlobal() {
        when(overrideHelper.findByTenantIdAndKey("acme", CUSTOM.key())).thenReturn(Optional.empty());
        when(planDefaultHelper.findByPlanAndKey(TenantPlan.PROFESSIONAL, CUSTOM.key()))
                .thenReturn(Optional.of(planDefault(TenantPlan.PROFESSIONAL, CUSTOM.key(), "GBP")));

        assertThat(service.get("acme", TenantPlan.PROFESSIONAL, CUSTOM)).contains("GBP");
    }

    @Test
    @DisplayName("precedence: global default is used when neither override nor plan default exists")
    void precedenceGlobalDefaultWinsWhenOthersAbsent() {
        when(overrideHelper.findByTenantIdAndKey("acme", CUSTOM.key())).thenReturn(Optional.empty());
        when(planDefaultHelper.findByPlanAndKey(TenantPlan.PROFESSIONAL, CUSTOM.key()))
                .thenReturn(Optional.empty());

        assertThat(service.get("acme", TenantPlan.PROFESSIONAL, CUSTOM)).contains("USD");
    }

    @Test
    @DisplayName("two-argument get resolves the plan from the bound TenantContext")
    void twoArgGetUsesBoundPlan() {
        TenantContext.set(TenantDetails.builder("acme").plan(TenantPlan.PROFESSIONAL)
                .status(TenantStatus.ACTIVE).build());
        when(overrideHelper.findByTenantIdAndKey("acme", CUSTOM.key())).thenReturn(Optional.empty());
        when(planDefaultHelper.findByPlanAndKey(TenantPlan.PROFESSIONAL, CUSTOM.key()))
                .thenReturn(Optional.of(planDefault(TenantPlan.PROFESSIONAL, CUSTOM.key(), "GBP")));

        TenantSettingsService iface = service;
        assertThat(iface.get("acme", CUSTOM)).contains("GBP");
    }

    @Test
    @DisplayName("two-argument get without a bound tenant fails closed")
    void twoArgGetWithoutContextFailsClosed() {
        TenantContext.clear();
        // It used to fall back to the global default here, which meant a caller that had lost its
        // tenant context silently read settings through a caller-supplied id. The guard now
        // refuses before any data is touched.
        assertThatThrownBy(() -> service.get("acme", CUSTOM))
                .isInstanceOf(TenantContextException.class);
        verifyNoInteractions(planDefaultHelper);
        verifyNoInteractions(overrideHelper);
    }

    @Test
    @DisplayName("tenant-scoped reads reject a mismatched bound tenant")
    void mismatchRejected() {
        TenantContext.set(TenantDetails.builder("other").plan(TenantPlan.FREE)
                .status(TenantStatus.ACTIVE).build());
        assertThatThrownBy(() -> service.get("acme", CUSTOM))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.getAll("acme"))
                .isInstanceOf(TenantMismatchException.class);
    }

    @Test
    @DisplayName("set rejects an unknown key")
    void setRejectsUnknownKey() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.set("acme", "not.a.real.key", "value"))
                .withMessageContaining("Unknown setting key");
        verifyNoInteractions(overrideHelper);
    }

    @Test
    @DisplayName("typed set registers the definition and uses the race-safe upsert")
    void typedSetRegistersAndUpserts() {
        service.set("acme", CUSTOM, "EUR");
        verify(overrideHelper).upsert("acme", CUSTOM.key(), "EUR");
        verify(overrideHelper, never()).save(any());
    }

    @Test
    @DisplayName("set with null value removes the override")
    void setNullDeletesOverride() {
        service.set("acme", TenantSettingKeys.LOGO_URL, null);
        verify(overrideHelper).deleteByTenantIdAndKey("acme", TenantSettingKeys.LOGO_URL.key());
        verify(overrideHelper, never()).upsert(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("plan default set uses upsert and validates the key")
    void setPlanDefaultUpsertsAndValidates() {
        service.setPlanDefault(TenantPlan.STARTER, TenantSettingKeys.MAX_UPLOAD_MB.key(), "25");
        verify(planDefaultHelper).upsert(eq(TenantPlan.STARTER), eq(TenantSettingKeys.MAX_UPLOAD_MB.key()), eq("25"));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.setPlanDefault(TenantPlan.STARTER, "unknown.key", "1"));
    }

    @Test
    @DisplayName("clearAll is tenant-scoped and deletes through the helper")
    void clearAllDeletes() {
        service.clearAll("acme");
        verify(overrideHelper).deleteByTenantId("acme");
    }

    @Test
    @DisplayName("write methods are annotated with @RequiresPermission")
    void writeMethodsArePermissionAnnotated() throws Exception {
        assertThat(DatabaseTenantSettingsService.class
                .getMethod("set", String.class, String.class, String.class)
                .isAnnotationPresent(RequiresPermission.class)).isTrue();
        assertThat(DatabaseTenantSettingsService.class
                .getMethod("set", String.class, TenantSetting.class, String.class)
                .isAnnotationPresent(RequiresPermission.class)).isTrue();
        assertThat(DatabaseTenantSettingsService.class
                .getMethod("setPlanDefault", TenantPlan.class, String.class, String.class)
                .isAnnotationPresent(RequiresPermission.class)).isTrue();
        assertThat(DatabaseTenantSettingsService.class
                .getMethod("clearAll", String.class)
                .isAnnotationPresent(RequiresPermission.class)).isTrue();
    }

    @Test
    @DisplayName("framework keys are known at startup")
    void frameworkKeysAreKnown() {
        assertThat(TenantSettingKeys.isKnown(TenantSettingKeys.MAX_UPLOAD_MB.key())).isTrue();
        assertThat(TenantSettingKeys.isKnown("application.custom")).isFalse();
        assertThat(TenantSettingKeys.knownKeys()).isNotEmpty();
    }
}
