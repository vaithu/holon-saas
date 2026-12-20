package com.holonplatform.multitenant.admin.console.internal;

import com.holonplatform.multitenant.audit.AuditExportService;
import com.holonplatform.multitenant.audit.AuditIntegrityService;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * The audit half of the console: the tenant's audit trail, chain verification and export.
 *
 * <p>Kept apart from {@link TenantConsoleAutoConfiguration} because {@code tenant-audit} is an
 * optional dependency: this class is only loaded when the audit types - and the system permission
 * scope the reads need - are on the classpath, so the console itself never has to resolve them.
 * Without them the console simply has no audit tab.
 */
@AutoConfiguration(afterName = { "com.holonplatform.multitenant.audit.config.TenantAuditAutoConfiguration",
		"com.holonplatform.multitenant.admin.console.internal.TenantConsoleAutoConfiguration" })
@ConditionalOnClass({ TenantAuditService.class, AuditIntegrityService.class, AuditExportService.class,
		SystemPermissionContext.class })
@ConditionalOnProperty(prefix = "holon.tenant.console", name = "enabled", havingValue = "true",
		matchIfMissing = true)
public class TenantConsoleAuditAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(AuditSupport.class)
	@ConditionalOnBean({ TenantAuditService.class, AuditIntegrityService.class, AuditExportService.class })
	public AuditSupport tenantAuditSupport(TenantAuditService auditService, AuditIntegrityService integrityService,
			AuditExportService exportService) {
		return new TenantAuditSupport(auditService, integrityService, exportService);
	}
}
