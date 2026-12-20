package com.holonplatform.multitenant.harness;

import java.util.List;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsRepository;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.TenantAuditService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Tenants to look at, written once into an empty registry.
 *
 * <p>The registry is a file-backed database, so the seed only runs when it is empty: an operator
 * flow that suspended or terminated a tenant keeps its result across a dev-loop restart instead of
 * being reset behind the tests' back.
 */
@Component
public class HarnessSeedData implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(HarnessSeedData.class);

	private final TenantDetailsRepository repository;
	private final TenantAuditService auditService;

	public HarnessSeedData(TenantDetailsRepository repository, TenantAuditService auditService) {
		this.repository = repository;
		this.auditService = auditService;
	}

	@Override
	public void run(ApplicationArguments args) {
		// The registry lives in the platform schema: written in platform scope, like every other
		// platform read and write in the framework.
		TenantContext.callInPlatformScope(() -> {
			if (repository.count() > 0) {
				log.info("Tenant registry already holds {} tenants: nothing seeded.", repository.count());
				return null;
			}
			repository.saveAll(SEED);
			SEED.forEach(this::seedAudit);
			log.info("Seeded {} tenants into the registry.", SEED.size());
			return null;
		});
	}

	private static final List<TenantDetails> SEED = List.of(
			tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE, "en-US",
					"America/New_York", "ops@acme.example", List.of("analytics", "api", "audit")),
			tenant("aperture", "Aperture Science", TenantPlan.FREE, TenantStatus.ACTIVE, "en-US", "America/Denver",
					"admin@aperture.example", List.of()),
			tenant("cyberdyne", "Cyberdyne Systems", TenantPlan.PROFESSIONAL, TenantStatus.PROVISIONING, "ja-JP",
					"Asia/Tokyo", "it@cyberdyne.example", List.of("api")),
			tenant("globex", "Globex Inc", TenantPlan.ENTERPRISE, TenantStatus.ACTIVE, "en-GB", "Europe/London",
					"platform@globex.example", List.of("analytics", "api", "audit", "sso")),
			tenant("hooli", "Hooli", TenantPlan.FREE, TenantStatus.SUSPENDED, "en-US", "America/Los_Angeles",
					"billing@hooli.example", List.of()),
			tenant("initech", "Initech", TenantPlan.STARTER, TenantStatus.ACTIVE, "en-US", "America/Chicago",
					"admin@initech.example", List.of("api")),
			tenant("massive", "Massive Dynamic", TenantPlan.ENTERPRISE, TenantStatus.ACTIVE, "en-US",
					"America/New_York", "ops@massive.example", List.of("analytics", "api", "audit", "sso")),
			tenant("piedpiper", "Pied Piper", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE, "en-US",
					"America/Los_Angeles", "team@piedpiper.example", List.of("analytics", "api")),
			tenant("soylent", "Soylent Corp", TenantPlan.FREE, TenantStatus.DELETED, "en-US", "America/New_York",
					"ops@soylent.example", List.of()),
			tenant("stark", "Stark Industries", TenantPlan.ENTERPRISE, TenantStatus.ACTIVE, "en-US",
					"America/Los_Angeles", "platform@stark.example", List.of("analytics", "api", "audit", "sso")),
			tenant("umbrella", "Umbrella Health", TenantPlan.PROFESSIONAL, TenantStatus.SUSPENDED, "de-DE",
					"Europe/Berlin", "billing@umbrella.example", List.of("analytics", "audit")),
			tenant("wayne", "Wayne Enterprises", TenantPlan.ENTERPRISE, TenantStatus.PROVISIONING, "en-US",
					"America/New_York", "it@wayne.example", List.of("analytics", "api", "sso")));

	/**
	 * A short trail for the tenant, written through the audit module so the entries are hashed and
	 * chained exactly as they are in a deployment - the console's "Verify chain" has something real
	 * to verify. Each write needs the tenant bound: the audit service refuses a mismatched one.
	 */
	private void seedAudit(TenantDetails tenant) {
		String id = tenant.getTenantId();
		TenantContextTemplate.run(tenant, () -> {
			auditService.log(AuditEntry.builder(id, AuditAction.TENANT_ONBOARDED).actor("system")
					.resourceType("Tenant").resourceId(id)
					.description("Tenant provisioned and activated").severity(AuditSeverity.INFO).build());
			auditService.log(AuditEntry.builder(id, AuditAction.LOGIN).actor("ops@" + id + ".example")
					.resourceType("Session").resourceId(id).ipAddress("10.0.0.7")
					.description("Operator signed in").severity(AuditSeverity.INFO).build());
			if (tenant.getStatus() == TenantStatus.SUSPENDED) {
				auditService.log(AuditEntry.builder(id, AuditAction.TENANT_SUSPENDED).actor("ops@platform.example")
						.resourceType("Tenant").resourceId(id)
						.description("Suspended for an unpaid invoice").severity(AuditSeverity.WARNING).build());
			}
			if (tenant.getStatus() == TenantStatus.DELETED) {
				auditService.log(AuditEntry.builder(id, AuditAction.TENANT_DELETED).actor("ops@platform.example")
						.resourceType("Tenant").resourceId(id).description("Terminated after retention")
						.severity(AuditSeverity.CRITICAL).build());
			}
		});
	}

	private static TenantDetails tenant(String id, String name, TenantPlan plan, TenantStatus status, String locale,
			String timezone, String adminEmail, List<String> features) {
		TenantDetails.Builder builder = TenantDetails.builder(id).name(name).plan(plan).status(status)
				.locale(locale).timezone(timezone).attribute("adminEmail", adminEmail);
		features.forEach(builder::feature);
		return builder.build();
	}
}
