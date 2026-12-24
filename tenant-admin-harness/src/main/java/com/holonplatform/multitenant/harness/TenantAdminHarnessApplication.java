package com.holonplatform.multitenant.harness;

import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import com.iyensoft.vaadin.flow.utils.responsive.MobileNative;
import com.vaadin.flow.component.dependency.StyleSheet;
import com.vaadin.flow.component.page.AppShellConfigurator;
import com.vaadin.flow.component.page.Viewport;
import com.vaadin.flow.theme.aura.Aura;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point of the tenant administration harness.
 *
 * <p>This application exists to be run, not shipped: the Vaadin dev loop owns its process and
 * Playwright verifies the console screens against it. It supplies what a real platform console
 * application would supply — above all the shell — and hosts the console module's views.
 *
 * <p>Stylesheet order mirrors the framework demo: the Aura base first, then the framework's shell
 * theme tokens, then the shell utility classes.
 */
@SpringBootApplication
@Viewport(MobileNative.VIEWPORT)
@StyleSheet(Aura.STYLESHEET)
@StyleSheet("context://vaadin-shell-theme.css")
// The shell theme derives its palette from a brand file; without one every --brand-* token is
// undefined and primary buttons render white on transparent. Acme is the framework's own business
// brand: a cool grey canvas, hairlines, one blue accent and compact type, which is what an operator
// console wants. (The enterprise brand the harness used before was removed from the framework.)
@StyleSheet("context://brand-aura-acme.css")
@StyleSheet("context://app-shell.css")
public class TenantAdminHarnessApplication implements AppShellConfigurator {

	static {
		// The platform's rule that keeps computed getters (Subscription#isAccessible(),
		// Invoice#isPaid()) out of Holon's bean property model has to be in place before anything
		// introspects an entity: Holon caches a class's property set the first time it sees it, and
		// registering the rule afterwards is too late for that class. The rule is declared as a
		// service as well, which is what covers the introspector instances a request thread uses;
		// calling it here still fixes the one this application starts with.
		TenantCoreBeanPropertyFix.ensureRegistered();
	}

	public static void main(String[] args) {
		SpringApplication.run(TenantAdminHarnessApplication.class, args);
	}
}
