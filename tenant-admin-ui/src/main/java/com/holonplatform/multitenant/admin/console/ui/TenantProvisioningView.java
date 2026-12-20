package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.console.TenantProvisioningForm;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.iyensoft.vaadin.flow.components.EntityFormDefinition;
import com.iyensoft.vaadin.flow.components.EntityFormMode;
import com.iyensoft.vaadin.flow.components.builders.EntityFormBuilder;
import com.iyensoft.vaadin.flow.internal.components.entity.EntityFormView;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.router.PageTitle;

/**
 * "New tenant": the six fields the onboarding service takes, and nothing else.
 *
 * <p>The form binds to a form model rather than to the registry entity, because provisioning is
 * not a row insert: the onboarding service validates the id, writes the tenant as
 * {@code PROVISIONING}, creates its schema, runs the migrations and activates it. A duplicate id
 * and a provisioning failure come back as a save error, so the operator sees why nothing was
 * created.
 */
@PageTitle("New tenant — Tenant console")
public final class TenantProvisioningView extends EntityFormView<TenantProvisioningForm> {

	private final TenantConsoleService service;

	public TenantProvisioningView(TenantConsoleService service) {
		this.service = service;
	}

	@Override
	protected EntityFormDefinition<TenantProvisioningForm> defineShared() {
		return EntityFormDefinition.of(TenantProvisioningForm.class, TenantProvisioningForm::new, this::declare)
				.resource(TenantConsoleService.RESOURCE)
				// A provisioning form is a screen of its own, not a sheet over the list.
				.mode(EntityFormMode.PAGE)
				.pages(TenantProvisioningView.class, null)
				.save(this::save);
	}

	private void declare(EntityFormBuilder<TenantProvisioningForm> form) {
		form.entityLabel("tenant")
				.returnToList("Tenants", TenantsListView.class)
				.navigateToDetail(TenantDetailView.class, TenantProvisioningForm::getTenantId)
				.stepProgressLabel("Tenant")
				.entityNameProperty("name")
				.initialValues(values -> {
					values.setPlan(TenantPlan.FREE);
					values.setLocale("en-US");
					values.setTimezone("UTC");
				})
				.formStep("Identity", "Who the tenant is",
						step -> step.avatar().fields("tenantId", "name", "adminEmail"))
				.formStep("Plan", "What the tenant subscribes to", step -> step.fields("plan"))
				.formStep("Preferences", "Locale and time zone", step -> step
						.fields("locale", "timezone")
						.choices("locale", List.of("en-US", "en-GB", "de-DE", "ja-JP"))
						.choices("timezone", List.of("UTC", "America/New_York", "America/Los_Angeles",
								"Europe/London", "Europe/Berlin", "Asia/Tokyo"))
						.label("timezone", "Time zone"));
	}

	private String save(TenantProvisioningForm form) {
		try {
			TenantOnboardingResult result = service.provision(form);
			if (!result.success()) {
				return "Provisioning failed: " + result.errorMessage();
			}
			if (result.hasListenerFailures()) {
				// The tenant is active; what failed is a listener of the completion event, which the
				// operator has to know about rather than discover later.
				Notification.show("The tenant is active, but " + result.listenerFailures().size()
						+ " completion listener(s) failed.", 8000, Notification.Position.MIDDLE);
			}
			return null;
		} catch (RuntimeException e) {
			return TenantsListView.message(e);
		}
	}
}
