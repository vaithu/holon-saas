package com.holonplatform.multitenant.harness.ui.views;

import com.holonplatform.multitenant.harness.ui.HarnessLayout;
import com.holonplatform.vaadin.flow.components.CssClasses;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;

/**
 * Placeholder home screen: the shell's own route, alongside the console module's screens.
 *
 * <p>It proves the two things the harness exists for: a view routed into the application's layout
 * renders, and the dev loop can make an edit to it live. It is not a console screen and is not
 * built from the framework's screen builders on purpose — the console screens come from the module.
 */
@PageTitle("Overview — Tenant console")
@Route(value = "", layout = HarnessLayout.class)
public final class OverviewView extends Div {

	public OverviewView() {
		addClassName(CssClasses.CLASS_APP_VIEW);
		add(new H1("Tenant console"), new Paragraph("Harness shell is up. Console screens land here."));
	}
}
