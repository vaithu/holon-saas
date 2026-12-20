package com.holonplatform.multitenant.harness;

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
// undefined and primary buttons render white on transparent. The enterprise brand is the console's.
@StyleSheet("context://brand-aura-enterprise.css")
@StyleSheet("context://app-shell.css")
public class TenantAdminHarnessApplication implements AppShellConfigurator {

	public static void main(String[] args) {
		SpringApplication.run(TenantAdminHarnessApplication.class, args);
	}
}
