# Platform capabilities

Everything the framework provides beyond tenant isolation, onboarding and the module basics.
Each capability names the module that owns it, the type you program against, and the property
that turns it off or tunes it. **Every capability fails closed by default** — a missing secret,
an unknown key or an unreachable store refuses the operation instead of silently allowing it.

> Added on the `feat/saas-platform-completeness` line of work. Public APIs are add-only; the
> pre-existing services, entities and tests are unchanged.

---

## 1. Identity & access

### Passwords (`tenant-signup`)

| Type | Purpose |
|---|---|
| `PasswordPolicy` | The single password-strength validator (min 8 / max 128). Applied by sign-up, reset and change. Do not write a second validator. |
| `PasswordResetService` | `requestReset` / `confirmReset` / `changePassword`. Tokens are single-use and stored as a SHA-256 digest only. |
| `PasswordResetSender` | SPI for delivering the raw token (mail, SMS, …). Without a bean the token is only returned to the caller. |
| `AccountCredentialsStore` | Additively extended with `findEncodedPassword` / `updatePassword` (defaults, so existing implementations keep compiling). |
| `PasswordChangedEvent` | Published after every successful change. The starter listens for it and revokes the user's live sessions — a password change that leaves old sessions alive is not a password change. |

Reset tokens live in the tenant schema; the credential row is application-owned in the platform
schema. They are deliberately **not** one distributed transaction: the token is consumed first, so
a later credential failure leaves the token burned (fail closed) rather than replayable.

### Email verification and login lockout (`tenant-users`)

- `EmailVerificationService` (`requestVerification` / `confirmVerification`), single-use hashed
  tokens; accepting an invitation marks the email verified.
- **Enforcement is on by default**: `EmailVerificationEnforcer` refuses an account whose email is
  not verified, and `TenantUserServiceRoleResolver` resolves **no role** for it, so an
  authentication path that skips the gate still grants nothing. The application calls the enforcer
  from its login path *after* the password check — checking earlier would turn the login form into
  an account-enumeration oracle — and a lookup that cannot be answered refuses authentication.
  Opt out explicitly with `holon.tenant.users.email-verification.required=false`; a startup
  warning fires when enforcement is on and no `EmailVerificationSender` bean exists, because then
  no account can ever verify.
- Lockout: `holon.tenant.users.lockout.max-attempts` and
  `holon.tenant.users.lockout.duration`. A locked user resolves **no role**, so it loses
  authorization immediately rather than at the next cache expiry.

### API keys / service accounts (`tenant-security`)

`TenantApiKeyService` issues keys shaped `hsk_<prefix>.<tenantId>.<secret>`; only the SHA-256
hash is stored. Keys carry scopes (plain permission strings), optional expiry, rotation and
revocation, and last-used tracking. `TenantApiKeyAuthenticationFilter` (order `-80`) accepts
`X-API-Key` or `Authorization: Bearer hsk_…` and installs a principal whose authorities are
exactly the key's scopes. Malformed, unknown, expired, revoked, inactive-tenant and cross-tenant
keys are all refused with 401.

### Sessions (`tenant-security`)

`TenantSessionRegistry` (register / find / isActive / touch / revoke / revokeAllForUser /
revokeAllForTenant) with in-memory and datastore implementations, `TenantSessionPolicy`
(30 min idle, 12 h absolute, 5 concurrent by default) and `TenantSessionFixationPolicy`.
`TenantSessionValidationFilter` (order `-70`) refuses revoked, expired or principal-switched
sessions. `TenantSessionRevocationHooks` revokes on password change, role change, user
suspension and — automatically, via `TenantStatusChangedEvent` — any transition away from ACTIVE.

### MFA (`tenant-security`)

`TenantMfaService` (enrol / confirm / verify / backup codes / per-tenant requirement) and
`MfaStepUpService` for step-up checks. TOTP is RFC 6238 over the JDK's `HmacSHA1` — no extra
dependency — and is tested against the RFC vectors.

### Per-tenant identity providers (`tenant-security`)

`TenantIdentityProvider` + `TenantIdentityProviderRegistry` + `TenantIdentityProviderService`
model a tenant's IdP (storing a *secret reference*, never a secret) and gate every read/write on
`TenantFeature.SSO`. This is the extension point for OIDC/SAML, not a client implementation.

### Default permissions and access-change audit (`tenant-permissions`, `tenant-audit`)

`DefaultPermissionProvisioner` seeds default role→permission grants when a tenant is activated,
with per-plan extras supplied through the `PlanPermissionDefaultsProvider` SPI (the framework
cannot invent an application's permission vocabulary, so no default adapter ships). Every
permission, role and membership mutation publishes `TenantAccessChangeEvent`;
`TenantAccessChangeAuditListener` in `tenant-audit` records it. Disable with
`holon.tenant.permissions.plan-provisioning-enabled=false`.

Identity configuration lives under `holon.tenant.identity.*` (`api-key`, `session`, `mfa`,
`identity-provider`, each with `store: auto|memory|datastore`); `api-key.enabled`,
`session.enabled` and `mfa.enabled` default to `true` and can be switched off.

---

## 2. Tenant lifecycle

### Plan / entitlement catalogue (`tenant-core`)

`PlanCatalogue` holds plans, features, quota values and rate limits in one place, with
per-tenant overrides (`TenantPlanOverride`). `DefaultPlanCatalogue.withTenantPlanDefaults()`
seeds one definition per `TenantPlan`. **A missing plan, quota key or rate-limit key resolves to
empty — never to "unlimited".**

### Offboarding (`tenant-admin`)

`TenantOffboardingService` drives an explicit, resumable state machine
(REQUESTED → SUSPENDING → TERMINATING → TERMINATED) with stages for data export
(`TenantDataExporter` SPI, JSONL and CSV implementations), disposition
(`DataDisposition.DELETE` — purge, schema drop, pool eviction, tombstone — or `ANONYMISE`),
retention window and tombstoning, so a re-created tenant id can never inherit old data. Export is
fail-closed unless `holon.tenant.lifecycle.export-required=false`, and an exporter only counts when it
reports `exportsTenantData()` — the built-in JSONL/CSV exporters answer `false` without a
`TenantDataExportSource` bean, so an export containing only the platform tenant registry row can no
longer be recorded as `EXPORTED`. Cache invalidation and status
events are published **after commit** only. `TenantOffboardingReaper` resumes interrupted runs
under a cluster-wide `JobLock`.

Every irreversible step needs a participant and fails closed without one: export
(`holon.tenant.lifecycle.export-required`), `ANONYMISE` (at least one `TenantDataAnonymizer`;
`holon.tenant.lifecycle.anonymise-required`) and `DELETE` (a `TenantDataPurger` that reports
`canPurge(tenantId)`, or a `TenantSchemaCleanup` that reports `canDropSchema()`;
`holon.tenant.lifecycle.purge-required`). A registered purger that reports `canPurge == false` is
skipped with a warning and does not count: a bean's presence says nothing about whether it can
erase this tenant's data. A missing participant records the failure on the lifecycle snapshot and
leaves the stage for the next reconciliation run — a tenant is never recorded as purged or
anonymised when nothing was. Each opt-out property exists for a deliberate, unsafe exception. A
`SCHEMA_DROPPED` lifecycle event is published only when a schema was really dropped.

### Row-level erasure and export of the framework's own tables

`TenantTableRegistry` (`tenant-core`) declares the tables whose rows belong to a tenant;
`FrameworkTenantTables` is the framework's own contribution, guarded by tests that parse the real
`V1*.sql` migrations, so a new framework table cannot be added without deciding how it is erased.
Reserved tables that hold no single tenant's data — the cluster-wide `job_locks`, plan-level
defaults, the unused V1 baseline tables — are excluded explicitly, with the reason.

`TenantTableDataAccess` (`tenant-core`, implemented by `SqlTenantTableDataAccess` in
`tenant-data`) reads and erases those rows per strategy. In a shared schema only
tenant-discriminated tables are read or deleted, always with a `WHERE tenant_id = ?` predicate; an
existing table with no tenant column is reported by `uncoveredTables(...)` and makes
`canErase(...)` false instead of being touched unfiltered. In schema-per-tenant and
database-per-tenant deployments the tenant connection is already scoped, so every existing table is
covered. Tables of modules the deployment does not use do not exist and are skipped; an
implementation that finds no table at all reports `canErase == false`, because a participant that
would erase nothing is not an erasure participant. Erasure runs in one transaction and is
idempotent. `tenant-admin` bridges this to `TenantDataPurger` (`canPurge` → `canErase`) and
to the built-in exporters, which write one dataset per framework table and therefore count as
exporting tenant data.

### Durable lifecycle evidence

`tenant_lifecycle_event` lives in the tenant schema and dies with it, so every offboarding
checkpoint also appends a compact `PHASE|timestamp|details` entry to the platform tenant record
(`_lifecycle.evidence.N`, most recent 20 kept, no personal data) **in the same transaction** as
the snapshot save: a stage is never recorded without the evidence of what happened, and the
evidence survives the tombstone scrub and the schema drop.
`TenantOffboardingService.evidence(tenantId)` returns the entries oldest-first.

The plain `TenantAdminService.delete(tenantId)` path is fail-closed too: purgers and the schema
cleanup run **before** the registry row is removed, inside the same platform-scope transaction, so
a participant failure rolls the delete back and the row survives for a retry. With no participant
at all the delete is refused unless
`holon.tenant.admin.delete-requires-erasure-participant=false` (unsafe — it leaves tenant data
behind). Prefer `TenantOffboardingService.terminate(...)`, which adds export, a retention window
and a tombstone.

### Stale provisioning recovery (`tenant-onboarding`)

`StaleProvisioningReaper` recovers tenants stranded in PROVISIONING (a crash between
PROVISIONING and ACTIVE used to strand them forever), and provisioning history is recorded per
tenant.

### Cross-instance cache invalidation

`TenantCacheInvalidationPublisher` (default: local Spring events, with a startup warning) plus
the Redis transport in `tenant-cache-redis`. Suspension and offboarding evict only after commit.

The authorization caches in `tenant-permissions` (`tenantUserResolution`,
`tenantPermissionEvaluation`) publish on `CacheInvalidationBroadcaster` and apply remote events, so
a role or membership change on one instance evicts the same entries on its siblings instead of
leaving them to expire. Delivery is best-effort by contract: a lost message leaves an entry that
its TTL reclaims, so the TTL remains the bound on staleness (30 s user resolution, 5 min permission
evaluation).

Tenant-wide and role-wide evictions are **prefix-scoped**: the new additive
`CacheInvalidationPrefixEvent` evicts only the affected tenant's or role's entries, so one
tenant's change no longer flushes every other tenant's cache on every instance. A broadcaster or
listener that predates the event degrades to a whole-cache clear, which is a safe superset. A
change to a base role also evicts the custom roles derived from it — otherwise a derived role could
stay authorised for up to the evaluation TTL after its base was revoked.

The Redis channel can be authenticated: with
`holon.tenant.cache.invalidation.secret` set, every message carries an HMAC-SHA256 signature over
the cache name, key/prefix and origin, and unsigned, malformed or tampered messages are dropped
(fail closed). Without a secret the channel stays unsigned for compatibility and a startup warning
says so. The signature authenticates the publisher; it does not prevent replay of a captured
message, which can only re-evict entries, never authorise new ones.

---

## 3. Billing & monetisation (`tenant-billing`)

| Capability | Type(s) |
|---|---|
| Payment provider | `PaymentGateway` SPI + a clearly labelled sandbox implementation. No `PaymentGateway` bean exists unless `holon.tenant.billing.payment.sandbox-enabled=true`; otherwise every charge returns `NOT_CONFIGURED`. |
| Webhooks | `PaymentWebhookService` — HMAC signature verification, persisted event-id de-duplication, safe to replay and out of order. Unverified or unknown events are refused; a blank secret refuses everything. |
| Trials & proration | `SubscriptionLifecycleService.startTrial` / `changePlan`, `ProrationCalculator`. |
| Dunning | `DunningService` + `DunningPolicy` — retry schedule (1d/3d/5d), grace period, suspension signal. |
| Renewal / expiry | `SubscriptionRenewalJob`, `DunningJob`, `UsageReconciliationJob` — each requires a `JobLock` bean and can be disabled with `holon.tenant.billing.<job>.enabled=false`. |
| Usage metering | `UsageMeteringService.record(...)`, `UsageInvoiceService.issueInvoice(tenantId, from, to)`; usage records carry an idempotency key. |
| Tax & numbering | `TaxCalculator` (explicit rounding mode), `InvoiceNumberGenerator` (gap-free sequence). |
| Pricing | `PlanPriceProvider` / `UsagePriceProvider` are application-supplied; their absence **fails** proration, renewal and usage invoicing instead of billing zero. |
| Upgrade checkout | `PlanUpgradeCheckoutService` (`quote`, `start`, `pendingUpgrade`, `findUpgrades`, `applyPending`) — an upgrade is invoiced first and applied only when its invoice is paid, so a tenant is never on a plan nobody paid for. The pending upgrade is a row keyed by the invoice id (`PENDING` → `APPLIED`, guarded update). It refuses a downgrade (net due ≤ 0), a second pending upgrade and anything it cannot price. |
| Refunds | `PaymentRefundService` — a refund is recorded (`paymentrefund`, id `RFD-<invoiceId>-<n>`, unique per invoice sequence and per tenant idempotency key) **before** the gateway is asked and completed with its answer, so a refund is visible, countable and bounded. It refuses an invoice that is not paid, has no receipt, or was settled without a provider charge; an amount that is not positive, carries more than two decimals, or exceeds what is still refundable (every refund that is not `FAILED` holds its amount, so a pending or unknown one cannot be refunded twice); and a request without an idempotency key. A replayed key returns the stored refund without calling the gateway. A refund returns money: it does not un-pay the invoice, rewrite the receipt or move the tenant back to an earlier plan. |
| Payment receipts | `PaymentReceiptService` — one immutable receipt per settled invoice, id `RCP-<invoiceId>`, idempotent, never updated. `InvoicePaidEvent` is published **after commit** whenever a call performs the `OPEN → PAID` transition (console payment, dunning retry, renewal, webhook, replay), and `InvoicePaidListener` applies the pending upgrade and issues the receipt; it fails soft, so a payment is never undone and an upgrade it could not apply stays `PENDING` with no receipt. |

The existing subscription/invoice ledger API is unchanged; `markPastDue`, `reactivate` and
`renewPeriod` were added as defaults.

---

## 4. Operations

- **Health & metrics** — Actuator health indicators for the quota store, the distributed lock, the
  tenant pool registry and tenant schema migration, plus Micrometer metrics for quota usage,
  rate-limit rejections, audit entries and open tenant pools. Per-tenant Hikari pool metrics
  already existed.
- **Tenant pool registry health** — `TenantPoolRegistryHealthIndicator` reports cached and open
  pools, the cache bound, evictions and budget rejections, and validates the platform pool **only
  if one already exists**: being polled never opens a pool as a side effect. It is `DOWN` when the
  platform pool cannot hand out a valid connection, or when the registry cannot report its state.
  `TenantMigrationHealthIndicator` reports migrated / failed / `SHARED`-skipped counts with the most
  recent success and failure; a failed tenant migration is reported as a **detail, not a `DOWN`** —
  it belongs to one tenant, and restarting the instance does not fix that tenant's schema.
- **Global connection budget (`tenant-data`)** — `holon.tenant.data.max-total-connections` is a hard
  cap, not a startup warning. The registry counts pools that are still *open* — including pools
  evicted while a connection was checked out — and evicts least-recently-used pools to stay within
  it; when every remaining pool is in use, the new pool is refused with
  `TenantConnectionBudgetExceededException` (a `TenantDataSourceCreationException`) instead of
  exhausting the database's `max_connections` and taking every tenant down with it. `0` or a
  negative value disables the budget. The cap is exact for pools the registry can close (HikariCP);
  with an application-supplied `TenantDataSourceProvider` it trusts `pool-max-size` as that
  provider's per-tenant maximum and logs a warning saying so. Gauges:
  `holon.tenant.datasource.pools.open`, `holon.tenant.datasource.budget.rejections`.
- **Audit hardening (`tenant-audit`)** — hash-chained entries with an integrity-verification API
  (tamper evidence), JSONL/CSV export, a working bulk erasure path, retention
  (`holon.tenant.audit.retention.enabled|interval-ms|period`, off by default) and a
  `CriticalAuditNotifier` SPI (logging default) for CRITICAL entries.
- **Operator console (`tenant-admin-ui`)** — the tenant administration screens as a reusable Vaadin
  Flow module: views only, routed into the application's own layout once
  `holon.tenant.console.layout` names it. List, detail with provisioning / offboarding / subscription /
  audit tabs, provisioning form, suspend and activate, terminate wizard, plan change with proration
  preview, audit trail with chain verification and export, and the operations, retention and
  scheduled-jobs screens. With `tenant-billing` and a payment gateway it also offers the upgrade
  checkout (invoice first, plan switched when the invoice is paid), payment of an open invoice and
  the printable receipt. With the refund ledger and a dunning service it also offers the invoice
  list and invoice screens, refunds, the payment-method token dialog and a dunning panel whose only
  action asks the platform to process what its own schedule says is due. Every call is authorized through a
  `TenantConsoleAuthorizer` (delegating to `TenantAdminAuthorizer`, denying everything when absent),
  and the framework's permit-everything `AccessPolicy` default is closed for the console's own
  permissions. See [`tenant-admin-ui.md`](tenant-admin-ui.md).
- **Atomic usage counters (`tenant-quotas`)** — a DB-backed ledger makes quota reserve/commit
  safe under concurrency and across instances, with a reconciliation job
  (`holon.tenant.quotas.reconciliation.enabled`). An app schema without `tenant_quota_usage`
  fails closed. **Admission never reads the per-JVM usage cache**: the reservation path resolves the
  live provider count, so a stale cache on one instance cannot seed the ledger below real usage or
  admit past the limit; the 30-second cache serves read-only checks (`checkQuota`, remaining,
  listings) only.
- **Rate limiting (`tenant-limits`)** — `RateLimitScope` TENANT / USER / IP via
  `@RateLimit(scope = …)`; an unresolved subject falls back to the tenant bucket, never to a
  bypass. `RateLimitExceptionHandler` turns a rejection into **429** with `Retry-After`,
  `X-RateLimit-Limit`, `X-RateLimit-Remaining` and `X-RateLimit-Reset`.
- **Cluster-safe jobs** — `com.holonplatform.multitenant.job.JobLock` with a JPA implementation
  (`JpaJobLock`, over the platform-schema `job_locks` table, which the framework creates — see
  the job-run record below) in `tenant-core` and a Redis
  implementation in `tenant-cache-redis` (`holon.tenant.job-lock.type`; `JDBC` is still accepted
  as a value and now resolves to the JPA lock). Every framework job takes the lock;
  `NoOpJobLock` is single-JVM only and exists so jobs work out of the box.
- **Job-run record (`tenant-core`)** — `JobRunRecorder` keeps one row per job in the platform-schema
  `tenant_job_run` table: when the latest
  run started and ended, how it ended (`SUCCESS` / `PARTIAL` / `FAILED`), what it changed, and the
  run / not-clean / skip counters. Every framework job records through it — the stale-provisioning
  reaper, the offboarding reaper, quota reconciliation, audit retention and the three billing jobs.
  Writing never breaks a job that has already finished its work, while reading propagates so a screen
  can say that the runs could not be read; a run that did not start because another instance held the
  lock is counted as a skip and never replaces the last executed run. Without JPA, or with
  `holon.tenant.job-runs.enabled=false`, the no-op recorder keeps every job running and records
  nothing. The console's scheduled jobs screen reads it.
  **Both platform tables are created by the framework**: `PlatformSchemaInitializer` (`tenant-data`)
  applies `classpath:db/platform-migration` to the platform schema at startup, in its own Flyway
  history table (`tenant_platform_schema_history`), so its versions cannot collide with the
  tenant-schema history or with an application's own scripts. An application that provisions the
  platform schema itself switches that off with
  `holon.tenant.data.platform-migration.enabled=false` and then owns `job_locks` and
  `tenant_job_run` (`FrameworkPlatformTableNames.ALL` is the exact list).
- **Shared-schema tenant tables (`tenant-data`)** — under
  `holon.tenant.data.schema-strategy=SHARED` every tenant's rows live in the platform schema, and
  the operator console reads them there in platform scope, so the framework applies its
  tenant-schema migrations to that one schema at startup: `SharedSchemaInitializer`, history table
  `tenant_shared_schema_history`, baselined at `0` so an already-populated schema still receives the
  scripts. It is registered for `SHARED` only (the other two strategies are provisioned per tenant by
  `TenantSchemaInitializer`), skips with a loud warning when the scripts are not on the classpath,
  and is switched off with `holon.tenant.data.shared-migration.enabled=false`. **It adds no
  isolation**: under `SHARED` the framework still injects no `tenant_id` predicate, so every query
  an application writes must scope itself to the current tenant.
- **Cache invalidation broadcast** — Redis transport in `tenant-cache-redis` for cross-instance
  invalidation.

---

## 5. Verification

```bash
mvn -B -ntp verify                 # unit suite (H2)
mvn -B -ntp -Ppostgres-it verify   # same reactor + real PostgreSQL via Testcontainers
```

The `postgres-it` profile adds the Testcontainers/PostgreSQL test dependencies to every module
and **fails the build at `validate` when no Docker daemon is reachable** — without that guard
the `@Testcontainers(disabledWithoutDocker = true)` tests would silently skip and a green build
would claim PostgreSQL coverage it never ran.

`.github/workflows/ci.yml` defines both jobs (`build` and `postgres`). Two caveats: each job first
runs `./tools/build-holon-forks.sh`, which needs `com.iyensoft:parent:2.1.0` to resolve — from the
runner's `~/.m2` or from a `settings.xml` supplied as the `MAVEN_SETTINGS` secret — and the
workflow has not been exercised on this branch, which has never been pushed. Until it runs, the
PostgreSQL profile is unverified here.

## 6. Known gaps

- `DATABASE_PER_TENANT` is supported only on top of an application-supplied
  `TenantDataSourceProvider` (startup fails closed without one). The framework does not provision
  or drop tenant databases, and a schema cleanup reports `canDropSchema() == false` under that
  strategy, so deletion and offboarding need an application purger to erase tenant data.
- `PlanCatalogue` is registered but **no framework enforcement path consults it**: quotas resolve
  from registered `QuotaDefinition`s, rate limits from `LimitDefinition`s and features from
  `TenantDetails`/`TenantPlan.defaultFeatures()`. Wiring it in needs product decisions (key naming
  and units, window semantics, precedence against application-registered definitions, missing-entry
  behaviour, and whether `TenantPlanOverride` affects enforcement).
- MFA step-up grants are per-JVM, and there is no TOTP replay protection within a time step.
- No real payment-provider adapter ships; `PaymentWebhookEventParser` and the price providers
  are application-supplied SPIs.
- The datastore-backed identity stores (API keys, sessions, MFA, IdP) have unit coverage through
  their in-memory twins only — no H2-backed integration test yet.
