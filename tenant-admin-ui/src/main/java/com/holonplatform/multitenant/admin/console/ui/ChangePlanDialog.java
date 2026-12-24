package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.label;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.PlanChangeOutcome;
import com.holonplatform.multitenant.admin.console.PlanChangePreview;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.components.SingleSelect;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AlertDialog;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.vaadin.flow.data.provider.ListDataProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A plan change with the money shown before it is committed.
 *
 * <p>The platform refuses to prorate without a price for both plans, and returns a negative net
 * amount for a downgrade instead of inventing a refund. The dialog therefore shows the credit, the
 * charge and the net for the rest of the period, and can only be confirmed when the platform could
 * actually price the change. A refusal leaves the dialog open so the operator can pick another plan.
 */
final class ChangePlanDialog {

	private static final Logger log = LoggerFactory.getLogger(ChangePlanDialog.class);

	private ChangePlanDialog() {
	}

	static void open(TenantDetails tenant, TenantConsoleService service, Consumer<PlanChangeOutcome> onConfirm) {
		List<TenantPlan> others = Arrays.stream(TenantPlan.values()).filter(plan -> plan != tenant.getPlan()).toList();

		SingleSelect<TenantPlan> plans = Components.input.singleSimpleSelect(TenantPlan.class)
				.label("New plan")
				.dataSource(new ListDataProvider<>(others))
				.itemLabelGenerator(TenantsListView::label)
				.fullWidth()
				.build();

		KeyValueList preview = Components.keyValueList();

		AlertDialog dialog = Components.alertDialog()
				.title("Change plan of " + display(tenant))
				.description("The new plan applies at once, and the features the new plan does not include are "
						+ "withdrawn from the tenant.")
				.headerIcon(LucideIcon.ARROW_LEFT_RIGHT.create())
				.size(AlertDialog.Size.LG)
				.footerBackground(true)
				.fullScreenOnMobile(true)
				.bodyContent(plans.getComponent(), preview)
				.cancelText("Cancel")
				.confirmText("Change plan")
				.alertRole(false)
				.onConfirm(() -> {
					try {
						onConfirm.accept(service.changePlan(tenant.getTenantId(), plans.getValue()));
						return true;
					} catch (RuntimeException e) {
						// The dialog stays open: the operator can read the refusal and choose again. The refusal
						// is logged as well: the message is written for an operator, and a failure that leaves
						// the dialog open has to be explainable from the server.
						log.warn("Plan change of tenant '{}' to {} was refused", tenant.getTenantId(), plans.getValue(), e);
						TenantsListView.problem(TenantsListView.message(e));
						return false;
					}
				})
				.build();

		dialog.getActionButton().setEnabled(false);
		plans.addValueChangeListener(event -> {
			preview.clearItems();
			dialog.getActionButton().setEnabled(false);
			if (event.getValue() == null) {
				return;
			}
			Optional<PlanChangePreview> priced = service.previewPlanChange(tenant.getTenantId(), event.getValue());
			if (priced.isEmpty()) {
				preview.addItem("Cannot price this change",
						"The tenant has no subscription that can change plan, or a price is missing. The platform "
								+ "never guesses money, so the change cannot be confirmed here.");
				return;
			}
			PlanChangePreview proration = priced.get();
			preview.addItem("Current plan", label(proration.currentPlan()) + " · "
					+ UIUtils.formatMoney(proration.currentPrice(), proration.currency()));
			preview.addItem("New plan", label(proration.newPlan()) + " · "
					+ UIUtils.formatMoney(proration.newPrice(), proration.currency()));
			preview.addItem("Billing period", proration.periodStart() + " → " + proration.periodEnd());
			preview.addItem("Credit for the unused period",
					UIUtils.formatMoney(proration.credit(), proration.currency()));
			preview.addItem("Charge for the new plan",
					UIUtils.formatMoney(proration.charge(), proration.currency()));
			preview.addItem(proration.netDue().signum() < 0 ? "Credit owed to the tenant" : "Net due",
					UIUtils.formatMoney(proration.netDue(), proration.currency()));
			dialog.getActionButton().setEnabled(true);
		});
		dialog.open();
	}
}
