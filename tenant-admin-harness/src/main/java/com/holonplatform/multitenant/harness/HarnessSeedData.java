package com.holonplatform.multitenant.harness;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsRepository;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.admin.console.TenantSuspensionAttributes;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Tenants to look at, written once into an empty registry.
 *
 * <p>The registry is a file-backed database, so the seed only runs when it is empty: an operator
 * flow that suspended or terminated a tenant keeps its result across a dev-loop restart instead of
 * being reset behind the tests' back. The tenant users are seeded the same way, under their own
 * guard, so a restart never rewrites the counts the quota screens show.
 */
@Component
public class HarnessSeedData implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(HarnessSeedData.class);

	private final TenantDetailsRepository repository;
	private final TenantAuditService auditService;
	private final JdbcTemplate jdbc;

	public HarnessSeedData(TenantDetailsRepository repository, TenantAuditService auditService,
			JdbcTemplate jdbc) {
		this.repository = repository;
		this.auditService = auditService;
		this.jdbc = jdbc;
	}

	@Override
	public void run(ApplicationArguments args) {
		// The registry lives in the platform schema: written in platform scope, like every other
		// platform read and write in the framework.
		TenantContext.callInPlatformScope(() -> {
			if (repository.count() > 0) {
				log.info("Tenant registry already holds {} tenants: nothing seeded.", repository.count());
			} else {
				repository.saveAll(SEED);
				SEED.forEach(this::seedAudit);
				log.info("Seeded {} tenants into the registry.", SEED.size());
			}
			seedUsers();
			return null;
		});
	}

	/**
	 * The users the quota module counts, written straight into the table.
	 *
	 * <p>They are seeded rather than created through {@code TenantUserService} because the console
	 * only ever counts them, and the counts have to be the same on every start for the screens to
	 * assert on: {@code max_users} is answered by the platform's own provider, which reads the
	 * memberships of the tenant. {@code aperture} is deliberately at its plan's limit.
	 */
	private void seedUsers() {
		Integer existing = jdbc.queryForObject("select count(*) from tenant_users", Integer.class);
		if (existing != null && existing > 0) {
			log.info("Tenant users already seeded: {} rows.", existing);
			return;
		}
		SEED_USERS.forEach((tenantId, count) -> {
			for (int i = 1; i <= count; i++) {
				jdbc.update("insert into tenant_users (user_id, tenant_id, email, display_name, role, status,"
						+ " created_at, last_login_at, email_verified, failed_login_attempts, locked_until,"
						+ " attributes) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", tenantId + "-user-" + i, tenantId,
						"user" + i + "@" + tenantId + ".example", "User " + i,
						i == 1 ? "OWNER" : i <= 3 ? "ADMIN" : "MEMBER", "ACTIVE",
						Timestamp.from(CREATED.plus(Duration.ofMinutes(i))), Timestamp.from(LAST_LOGIN), true, 0, null,
						"{}");
			}
		});
		log.info("Seeded tenant users for {} tenants.", SEED_USERS.size());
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
			// A reversible suspension, recorded the way the console records one.
			withAttributes(
					tenant("hooli", "Hooli", TenantPlan.FREE, TenantStatus.SUSPENDED, "en-US", "America/Los_Angeles",
							"billing@hooli.example", List.of()),
					TenantSuspensionAttributes.REASON, "unpaid invoice for three months",
					TenantSuspensionAttributes.AT, "2026-12-01T09:30:00Z"),
			tenant("initech", "Initech", TenantPlan.STARTER, TenantStatus.ACTIVE, "en-US", "America/Chicago",
					"admin@initech.example", List.of("api")),
			tenant("massive", "Massive Dynamic", TenantPlan.ENTERPRISE, TenantStatus.ACTIVE, "en-US",
					"America/New_York", "ops@massive.example", List.of("analytics", "api", "audit", "sso")),
			tenant("piedpiper", "Pied Piper", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE, "en-US",
					"America/Los_Angeles", "team@piedpiper.example", List.of("analytics", "api")),
			// Terminated and tombstoned, with the retention deadline the reaper acts on.
			withAttributes(
					tenant("soylent", "Soylent Corp", TenantPlan.FREE, TenantStatus.DELETED, "en-US", "America/New_York",
							"ops@soylent.example", List.of()),
					TenantLifecycleAttributes.TOMBSTONE, "true", TenantLifecycleAttributes.STATE, "TERMINATED",
					TenantLifecycleAttributes.DISPOSITION, "DELETE", TenantLifecycleAttributes.STAGE, "TERMINATED",
					TenantLifecycleAttributes.RETENTION, "PT720H", TenantLifecycleAttributes.TERMINATED_AT,
					"2026-11-30T18:00:00Z", TenantLifecycleAttributes.PURGE_AFTER, "2026-12-30T18:00:00Z"),
			// The retention window has already elapsed. The harness keeps the offboarding reaper off,
			// so the row stays exactly as an operator finds it in a deployment whose reaper is behind.
			withAttributes(
					tenant("hitchhiker", "Hitchhiker Labs", TenantPlan.STARTER, TenantStatus.DELETED, "en-GB",
							"Europe/London", "ops@hitchhiker.example", List.of()),
					TenantLifecycleAttributes.TOMBSTONE, "true", TenantLifecycleAttributes.STATE, "TERMINATED",
					TenantLifecycleAttributes.DISPOSITION, "DELETE", TenantLifecycleAttributes.STAGE, "TERMINATED",
					TenantLifecycleAttributes.RETENTION, "PT720H", TenantLifecycleAttributes.TERMINATED_AT,
					"2026-10-01T09:00:00Z", TenantLifecycleAttributes.PURGE_AFTER, "2026-10-31T09:00:00Z"),
			// Offboarding completed: the data was anonymised and the record is kept as evidence.
			withAttributes(
					tenant("vandelay", "Vandelay Industries", TenantPlan.PROFESSIONAL, TenantStatus.DELETED, "en-US",
							"America/New_York", "ops@vandelay.example", List.of()),
					TenantLifecycleAttributes.TOMBSTONE, "true", TenantLifecycleAttributes.STATE, "TERMINATED",
					TenantLifecycleAttributes.DISPOSITION, "ANONYMISE", TenantLifecycleAttributes.STAGE, "COMPLETED",
					TenantLifecycleAttributes.RETENTION, "PT720H", TenantLifecycleAttributes.TERMINATED_AT,
					"2026-09-01T12:00:00Z", TenantLifecycleAttributes.PURGE_AFTER, "2026-10-01T12:00:00Z",
					TenantLifecycleAttributes.evidenceKey(1),
					"TERMINATED|2026-09-01T12:00:00Z|export=target/tenant-exports/vandelay.jsonl",
					TenantLifecycleAttributes.evidenceKey(2),
					"ANONYMISED|2026-10-01T12:05:00Z|participants=1;classes=TenantDataAnonymizer;uncovered=none"),
			tenant("stark", "Stark Industries", TenantPlan.ENTERPRISE, TenantStatus.ACTIVE, "en-US",
					"America/Los_Angeles", "platform@stark.example", List.of("analytics", "api", "audit", "sso")),
			// Offboarding is under way and the last attempt failed, so the termination can be resumed.
			// The lifecycle record is written here directly, exactly as the offboarding service
			// leaves it: a suspended tenant whose state is TERMINATING.
			withAttributes(
					tenant("umbrella", "Umbrella Health", TenantPlan.PROFESSIONAL, TenantStatus.SUSPENDED, "de-DE",
							"Europe/Berlin", "billing@umbrella.example", List.of("analytics", "audit")),
					TenantLifecycleAttributes.STATE, "TERMINATING", TenantLifecycleAttributes.STAGE, "EXPORTED",
					TenantLifecycleAttributes.FAILURE, "the export directory is not writable",
					TenantLifecycleAttributes.REQUESTED_AT, "2026-12-20T08:00:00Z",
					TenantLifecycleAttributes.SUSPENDED_AT, "2026-12-20T08:05:00Z"),
			tenant("wayne", "Wayne Enterprises", TenantPlan.ENTERPRISE, TenantStatus.PROVISIONING, "en-US",
					"America/New_York", "it@wayne.example", List.of("analytics", "api", "sso")));

	/** How many users each seeded tenant has; every other tenant has none. */
	private static final Map<String, Integer> SEED_USERS = Map.of("acme", 12, "aperture", 3, "initech", 7, "globex", 40);

	private static final Instant CREATED = Instant.parse("2026-01-15T09:00:00Z");

	private static final Instant LAST_LOGIN = Instant.parse("2026-12-18T08:15:00Z");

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

	/** The same tenant with the attributes a platform service would have recorded on it. */
	private static TenantDetails withAttributes(TenantDetails tenant, String... keysAndValues) {
		TenantDetails.Builder builder = tenant.toBuilder();
		for (int i = 0; i < keysAndValues.length; i += 2) {
			builder.attribute(keysAndValues[i], keysAndValues[i + 1]);
		}
		return builder.build();
	}

	private static TenantDetails tenant(String id, String name, TenantPlan plan, TenantStatus status, String locale,
			String timezone, String adminEmail, List<String> features) {
		TenantDetails.Builder builder = TenantDetails.builder(id).name(name).plan(plan).status(status)
				.locale(locale).timezone(timezone).attribute("adminEmail", adminEmail);
		features.forEach(builder::feature);
		return builder.build();
	}
}
