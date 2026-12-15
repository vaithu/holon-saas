package com.holonplatform.multitenant.settings.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.settings.TenantPlanSettingDefault;
import com.holonplatform.multitenant.settings.TenantSetting;
import com.holonplatform.multitenant.settings.TenantSettingKeys;
import com.holonplatform.multitenant.settings.TenantSettingOverride;
import com.holonplatform.multitenant.settings.TenantSettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Database-backed {@link TenantSettingsService} implementation using Holon Datastore.
 *
 * <p>Persists tenant-level overrides via {@link TenantSettingOverrideDatastoreHelper} and
 * plan-level defaults via {@link TenantPlanSettingDefaultDatastoreHelper}, implementing the
 * three-tier inheritance chain: tenant override → plan default → global default.</p>
 *
 * <h2>Plan resolution</h2>
 * <p>The two-argument {@link #get(String, TenantSetting)} resolves the plan from the
 * {@link TenantContext} bound to the current thread when it matches {@code tenantId}. Callers
 * that already hold the plan can use {@link #get(String, TenantPlan, TenantSetting)} directly.</p>
 *
 * <h2>Key validation</h2>
 * <p>Writes through the String-key API require a known key. Framework keys from
 * {@link TenantSettingKeys} are known from startup; application keys become known when passed as
 * a {@link TenantSetting} definition (which self-registers) or via
 * {@link #registerSetting(TenantSetting)}. Unknown keys are rejected with
 * {@link IllegalArgumentException} instead of silently storing unreachable rows.</p>
 *
 * <h2>Authorization</h2>
 * <p>Tenant-scoped methods call {@link TenantContext#requireMatchingTenant(String)} and the
 * mutating methods are annotated with {@link RequiresPermission}
 * ({@code SETTINGS_MANAGE} or {@code ADMIN} for tenant overrides, {@code ADMIN} for plan
 * defaults). Removing the permission check requires the application to disable the
 * {@code PermissionAspect} (or supply its own service implementation).</p>
 *
 * <h2>Race safety</h2>
 * <p>Writes use the datastore helpers' update-then-insert upsert rather than find-then-save, so
 * concurrent writes for the same (tenant, key) or (plan, key) cannot create duplicate rows that
 * violate the unique constraint.</p>
 */
@Service
public class DatabaseTenantSettingsService implements TenantSettingsService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseTenantSettingsService.class);

    private final TenantSettingOverrideDatastoreHelper overrideHelper;
    private final TenantPlanSettingDefaultDatastoreHelper planDefaultHelper;
    private final Set<String> knownKeys = ConcurrentHashMap.newKeySet();

    public DatabaseTenantSettingsService(TenantSettingOverrideDatastoreHelper overrideHelper,
            TenantPlanSettingDefaultDatastoreHelper planDefaultHelper) {
        this.overrideHelper = Objects.requireNonNull(overrideHelper, "overrideHelper must not be null");
        this.planDefaultHelper = Objects.requireNonNull(planDefaultHelper, "planDefaultHelper must not be null");
        this.knownKeys.addAll(TenantSettingKeys.knownKeys());
    }

    // ── Read ──────────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Optional<String> get(String tenantId, TenantSetting setting) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(setting, "setting must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        registerSetting(setting);

        TenantPlan plan = TenantContext.get()
                .filter(tenant -> tenantId.equals(tenant.tenantId()))
                .map(TenantDetails::plan)
                .orElse(null);
        return get(tenantId, plan, setting);
    }

    /**
     * Plan-aware resolution — resolves tenant override → plan default → global default.
     *
     * @param tenantId the tenant
     * @param plan     the tenant's current plan (pass null to skip plan tier)
     * @param setting  setting definition
     * @return resolved value, or empty if nowhere found
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<String> get(String tenantId, TenantPlan plan, TenantSetting setting) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(setting, "setting must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        registerSetting(setting);

        // 1. Tenant override
        Optional<String> tenantValue = overrideHelper.findByTenantIdAndKey(tenantId, setting.key())
                .map(TenantSettingOverride::getSettingValue);
        if (tenantValue.isPresent()) {
            return tenantValue;
        }

        // 2. Plan default
        if (plan != null) {
            Optional<String> planValue = planDefaultHelper.findByPlanAndKey(plan, setting.key())
                    .map(TenantPlanSettingDefault::getSettingValue);
            if (planValue.isPresent()) {
                return planValue;
            }
        }

        // 3. Global default
        return setting.getDefaultValue();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> getAll(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        Map<String, String> result = new HashMap<>();
        for (TenantSettingOverride override : overrideHelper.findAllByTenantId(tenantId)) {
            result.put(override.getSettingKey(), override.getSettingValue());
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> getPlanDefaults(TenantPlan plan) {
        Objects.requireNonNull(plan, "plan must not be null");
        Map<String, String> result = new HashMap<>();
        for (TenantPlanSettingDefault planDefault : planDefaultHelper.findAllByPlan(plan)) {
            result.put(planDefault.getSettingKey(), planDefault.getSettingValue());
        }
        return result;
    }

    // ── Write ─────────────────────────────────────────────────────────────────

    /**
     * Overrides the interface's default convenience method so that it, too, runs inside a
     * transaction and is authorized.
     *
     * <p>Without this override the default method is the one the proxy intercepts, and it
     * carries no {@code @Transactional}; its call to {@link #set(String, String, String)} is
     * then a plain self-invocation that never reaches the proxy. Removing an override — which
     * issues a bulk delete — consequently failed with {@code TransactionRequiredException}.
     */
    @Override
    @Transactional
    @RequiresPermission({"SETTINGS_MANAGE", "ADMIN"})
    public void set(String tenantId, TenantSetting setting, String value) {
        Objects.requireNonNull(setting, "setting must not be null");
        registerSetting(setting);
        set(tenantId, setting.key(), value);
    }

    @Override
    @Transactional
    @RequiresPermission({"SETTINGS_MANAGE", "ADMIN"})
    public void set(String tenantId, String key, String value) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(key, "key must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        requireKnownKey(key);
        if (value == null) {
            overrideHelper.deleteByTenantIdAndKey(tenantId, key);
            log.debug("Removed setting '{}' for tenant '{}'", key, tenantId);
        } else {
            overrideHelper.upsert(tenantId, key, value);
            log.debug("Set '{}' = '{}' for tenant '{}'", key, value, tenantId);
        }
    }

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public void setPlanDefault(TenantPlan plan, String key, String value) {
        Objects.requireNonNull(plan, "plan must not be null");
        Objects.requireNonNull(key, "key must not be null");
        requireKnownKey(key);
        if (value == null) {
            planDefaultHelper.deleteByPlanAndKey(plan, key);
        } else {
            planDefaultHelper.upsert(plan, key, value);
        }
    }

    @Override
    @Transactional
    @RequiresPermission({"SETTINGS_MANAGE", "ADMIN"})
    public void clearAll(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        overrideHelper.deleteByTenantId(tenantId);
        log.info("Cleared all settings for tenant '{}'", tenantId);
    }

    @Override
    public void registerSetting(TenantSetting setting) {
        Objects.requireNonNull(setting, "setting must not be null");
        knownKeys.add(setting.key());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void requireKnownKey(String key) {
        if (!knownKeys.contains(key)) {
            throw new IllegalArgumentException("Unknown setting key '" + key
                    + "' — declare it with a TenantSetting definition and register it first");
        }
    }
}
