package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.iyensoft.vaadin.flow.components.EntityFormDefinition;
import com.iyensoft.vaadin.flow.components.EntityFormMode;
import com.iyensoft.vaadin.flow.components.builders.EntityFormBuilder;
import com.iyensoft.vaadin.flow.internal.components.entity.EntityFormView;
import com.vaadin.flow.router.PageTitle;

/**
 * "Edit tenant": the registry fields an operator may correct.
 *
 * <p>The plan and the status are deliberately absent: they are lifecycle state, changed by the
 * suspend, activate, change-plan and terminate actions, each of which also publishes the events
 * and invalidates the caches that keep the rest of the platform in step. The console service
 * refuses an edit that changes either, so the form cannot be used to bypass those actions.
 */
@PageTitle("Edit tenant — Tenant console")
public final class TenantEditView extends EntityFormView<TenantDetails> {

	private final TenantConsoleService service;

	public TenantEditView(TenantConsoleService service) {
		this.service = service;
	}

	@Override
	protected EntityFormDefinition<TenantDetails> defineShared() {
		return EntityFormDefinition.of(TenantDetails.class, TenantDetails::new, this::declare)
				.resource(TenantConsoleService.RESOURCE)
				.mode(EntityFormMode.PAGE)
				.load(service::findById)
				// "New" belongs to the provisioning screen: it is a different form, over a different
				// model, backed by a different service call.
				.pages(TenantProvisioningView.class, TenantEditView.class)
				.save(this::save);
	}

	private void declare(EntityFormBuilder<TenantDetails> form) {
		form.entityLabel("tenant")
				.returnToList("Tenants", TenantsListView.class)
				.navigateToDetail(TenantDetailView.class, TenantDetails::getTenantId)
				.stepProgressLabel("Tenant")
				.entityNameProperty("name")
				.formStep("Identity", "Who the tenant is",
						step -> step.avatar().fields("tenantId", "name").readOnly("tenantId"))
				.formStep("Preferences", "Locale, time zone and theme", step -> step
						.fields("locale", "timezone", "theme")
						.choices("locale", List.of("en-US", "en-GB", "de-DE", "ja-JP"))
						.choices("timezone", List.of("UTC", "America/New_York", "America/Los_Angeles",
								"Europe/London", "Europe/Berlin", "Asia/Tokyo"))
						.label("timezone", "Time zone"));
	}

	private String save(TenantDetails tenant) {
		try {
			service.update(tenant);
			return null;
		} catch (RuntimeException e) {
			return TenantsListView.message(e);
		}
	}
}
