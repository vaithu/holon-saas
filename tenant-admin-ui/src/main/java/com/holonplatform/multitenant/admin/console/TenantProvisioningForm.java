package com.holonplatform.multitenant.admin.console;

import com.holonplatform.multitenant.TenantPlan;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * What the "New tenant" screen collects: the six fields of
 * {@link com.holonplatform.multitenant.onboarding.TenantOnboardingRequest}.
 *
 * <p>It is a form model, not an entity: provisioning goes through the onboarding service, which
 * takes a request and owns the whole sequence (registry row, schema, migrations, activation), so
 * the screen must not bind to the registry entity it will eventually create.
 */
public class TenantProvisioningForm {

	@NotBlank
	private String tenantId;

	private String name;

	@NotNull
	private TenantPlan plan = TenantPlan.FREE;

	private String adminEmail;

	private String locale;

	private String timezone;

	public String getTenantId() {
		return tenantId;
	}

	public void setTenantId(String tenantId) {
		this.tenantId = tenantId;
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public TenantPlan getPlan() {
		return plan;
	}

	public void setPlan(TenantPlan plan) {
		this.plan = plan;
	}

	public String getAdminEmail() {
		return adminEmail;
	}

	public void setAdminEmail(String adminEmail) {
		this.adminEmail = adminEmail;
	}

	public String getLocale() {
		return locale;
	}

	public void setLocale(String locale) {
		this.locale = locale;
	}

	public String getTimezone() {
		return timezone;
	}

	public void setTimezone(String timezone) {
		this.timezone = timezone;
	}
}
