package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.label;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.PlanChangePreview;
import com.holonplatform.multitenant.admin.console.QuotaLimitSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.console.UpgradeCheckoutOutcome;
import com.holonplatform.multitenant.admin.console.UpgradePreview;
import com.holonplatform.vaadin.flow.components.SingleSelect;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.AlertDialog;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.data.provider.ListDataProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The upgrade checkout: pick a plan, see what it costs and what it changes, and raise the invoice.
 *
 * <p>Nothing is switched here. The plan, the features and the quotas change when the invoice this
 * dialog raises is paid - which is why the dialog says so, and why the quotas of the target plan are
 * shown next to the money: they are what the tenant will get, not what it has.
 *
 * <p>The confirm button is enabled only when the platform priced the change <em>and</em> the
 * checkout will sell it. A downgrade is priced and refused with a sentence saying where to make
 * that change instead; a change that cannot be priced at all says why nothing was offered.
 */
final class UpgradeCheckoutDialog {

	private static final Logger log = LoggerFactory.getLogger(UpgradeCheckoutDialog.class);

	private UpgradeCheckoutDialog() {
	}

	static void open(TenantDetails tenant, TenantConsoleService service, Consumer<UpgradeCheckoutOutcome> onStarted) {
		List<TenantPlan> others = Arrays.stream(TenantPlan.values()).filter(plan -> plan != tenant.getPlan()).toList();

		SingleSelect<TenantPlan> plans = Components.input.singleSimpleSelect(TenantPlan.class)
				.label("Plan to upgrade to")
				.dataSource(new ListDataProvider<>(others))
				.itemLabelGenerator(TenantsListView::label)
				.fullWidth()
				.build();

		KeyValueList money = Components.keyValueList();
		KeyValueList quotas = Components.keyValueList();
		Component notice = Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("Nothing changes until the invoice is paid")
				.description("This raises an invoice for the prorated difference. When that invoice is paid, the "
						+ "platform switches the plan, the features and the quotas together and issues the receipt. "
						+ "Until then the tenant stays on " + label(tenant.getPlan()) + ".")
				.build();

		AlertDialog dialog = Components.alertDialog()
				.title("Upgrade " + display(tenant))
				.description("The upgrade is bought before it is applied.")
				.headerIcon(LucideIcon.ARROW_UP_RIGHT.create())
				.size(AlertDialog.Size.LG)
				.footerBackground(true)
				.fullScreenOnMobile(true)
				.bodyContent(plans.getComponent(), notice, money, quotas)
				.cancelText("Cancel")
				.confirmText("Raise invoice")
				.alertRole(false)
				.onConfirm(() -> {
					try {
						onStarted.accept(service.startUpgrade(tenant.getTenantId(), plans.getValue()));
						return true;
					} catch (RuntimeException e) {
						// The dialog stays open: the operator can read the refusal and choose again. It is
						// logged as well, because a refusal an operator only sees has to be explainable from
						// the server.
						log.warn("Upgrade checkout for tenant '{}' to {} was refused", tenant.getTenantId(),
								plans.getValue(), e);
						TenantsListView.problem(TenantsListView.message(e));
						return false;
					}
				})
				.build();

		dialog.getActionButton().setEnabled(false);
		plans.addValueChangeListener(event -> {
			money.clearItems();
			quotas.clearItems();
			dialog.getActionButton().setEnabled(false);
			TenantPlan plan = event.getValue();
			if (plan == null) {
				return;
			}
			Optional<UpgradePreview> quoted = service.previewUpgrade(tenant.getTenantId(), plan);
			if (quoted.isEmpty()) {
				money.addItem("Cannot price this upgrade",
						"The tenant has no subscription that can change plan, a price is missing, or the billing "
								+ "period has ended. The platform never guesses money, so no invoice can be raised here.");
				return;
			}
			UpgradePreview preview = quoted.get();
			PlanChangePreview proration = preview.proration();
			money.addItem("Current plan", label(proration.currentPlan()) + " · "
					+ UIUtils.formatMoney(proration.currentPrice(), proration.currency()));
			money.addItem("New plan", label(proration.newPlan()) + " · "
					+ UIUtils.formatMoney(proration.newPrice(), proration.currency()));
			money.addItem("Billing period", proration.periodStart() + " → " + proration.periodEnd());
			money.addItem("Credit for the unused period", UIUtils.formatMoney(proration.credit(), proration.currency()));
			money.addItem("Charge for the new plan", UIUtils.formatMoney(proration.charge(), proration.currency()));
			money.addItem("Invoice amount", UIUtils.formatMoney(proration.netDue(), proration.currency()));
			if (!preview.payable()) {
				money.addItem("Not sold here", preview.refusal());
			}

			// What the plan says the quotas become - read from the quota definitions themselves, so a
			// plan that configures no limit for a quota is shown as the gap it is.
			List<QuotaLimitSummary> limits = service.planQuotaLimits(plan);
			if (limits.isEmpty()) {
				quotas.addItem("Quotas", "This application registered none");
			}
			for (QuotaLimitSummary limit : limits) {
				quotas.addItem(limit.getLabel(), limit.getLimitText());
			}
			dialog.getActionButton().setEnabled(preview.payable());
		});
		dialog.open();
	}
}
