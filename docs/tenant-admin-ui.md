# Tenant administration console (`tenant-admin-ui`)

A reusable operator console for tenant administration: the tenant list, the tenant detail with its
lifecycle tabs, provisioning, suspension, offboarding and plan change, declared with the Iyen Vaadin
Flow screen builders.

The module ships **views only**. The application owns the shell — layout, navigation, branding,
authentication — and nothing is registered until the application names its layout.

| | |
|---|---|
| Artifact | `com.holon-platform.multi-tenancy:holon-multi-tenant-admin-ui` (version managed by the BOM) |
| UI framework | `holon-vaadin-flow` / `iyen-core` screen builders (`entityList`, `entityDetail`, `entityForm`) |
| Depends on | `tenant-core`, `tenant-admin`, `tenant-onboarding`; **optional**: `tenant-billing`, `tenant-audit` (+ `tenant-permissions`), `tenant-quotas` (+ `tenant-users`) |

## Adding it to an application

1. Add the dependency.
2. Set `holon.tenant.console.layout` to the application's own `RouterLayout`. Until then the module
   registers no route and no screen exists.
3. Add navigation entries for the console's routes (see [Shell](#the-shell)).

```properties
holon.tenant.console.layout=com.example.console.ConsoleLayout
holon.tenant.console.base-path=tenants
```

| Property | Default | Meaning |
|---|---|---|
| `holon.tenant.console.enabled` | `true` | Registers the routes at all; turn off to remove the screens without dropping the dependency |
| `holon.tenant.console.layout` | — | Fully-qualified name of the application's `RouterLayout`; every console view is routed into it |
| `holon.tenant.console.base-path` | `tenants` | Route prefix: `<base>`, `<base>/new`, `<base>/attention`, `<base>/retention`, `<base>/jobs`, `<base>/:id`, `<base>/:id/edit` |
| `holon.tenant.console.page-size` | `25` | Rows per page of the desktop list |
| `holon.tenant.console.plan-change-enabled` | `true` | Offers the plan-change action; the change is still authorized and still refused when billing cannot price it |
| `holon.tenant.console.audit-page-size` | `50` | How many of the newest audit entries the audit tab shows; the export always contains every entry |
| `holon.tenant.console.sign-in-enabled` | `false` | Adds the console's own operator sign-in: a sign-in view, a sign-out view and - when the application declares no `SecurityFilterChain` - a chain that requires an authenticated caller |
| `holon.tenant.console.sign-in-path` | `login` | Route of the sign-in view, registered outside the application's layout |
| `holon.tenant.console.sign-out-path` | `sign-out` | Route of the sign-out view |

## The shell

The views carry no `@Route`: the module registers them at Vaadin service init into the layout the
application named, which is what lets an application change the prefix without touching the views.

A `SideNavModel` built once as a static field is initialised before the module's routes exist, so
its entry names the configured prefix; entries built per layout instance (a bottom tab bar, for
example) may name the view classes.

```java
private static final SideNavModel MENU = SideNavModel.builder()
        .item("Overview", OverviewView.class, LucideIcon.HOME)
        .item("Tenants", "tenants", "vaadin:users")             // the console's route prefix
        .item("Attention", "tenants/attention", "vaadin:warning")
        .item("Retention", "tenants/retention", "vaadin:clock")
        .item("Jobs", "tenants/jobs", "vaadin:cog")
        .build();
```

For the stylesheet order and the shell components, follow the UI framework's demo module
(`DemoApplication` + `DemoMainLayout`): Aura base, shell theme, brand, app-shell utilities, then an
`AppLayout` with `MobileNative.install(this)`, a side nav and a bottom tab bar.

## What the screens do

| Screen | What it offers |
|---|---|
| List | Every tenant in display-name order, status and plan chips, search by name or id, per-row suspend / activate / terminate, "New tenant" |
| Detail | Identity, plan and features, preferences; tabs for provisioning, offboarding, subscription with its invoices (with billing), billing with the upgrade checkout, the payment method (create the provider customer, attach a tokenised method), the dunning case with "process due" and one panel per invoice (with billing and a payment gateway), audit with action and severity filters (with audit), quotas (with the quota module), features and attributes; suspend with a reason, activate, resume provisioning, change plan, cancel subscription, begin offboarding, resume termination, download export, terminate |
| New tenant | The six fields `TenantOnboardingService.onboard` takes; a duplicate id or a provisioning failure comes back as a save error |
| Edit tenant | The registry fields an operator may correct (name, locale, time zone, theme). The plan and the status are refused here: they are lifecycle state |
| Terminate | Reason, data disposition, retention, export format, and the tenant id typed to confirm. Not blocked by a missing export hand-off: the server path is shown instead |
| Needs attention | Every tenant that is not operating normally - provisioning, suspended or deleted - with what its own record says about it, when that was recorded, and the one action that applies: resume provisioning, activate, resume termination |
| Retention | Every tombstoned tenant, with when it was terminated, how long its data is kept, how far the disposition got, and the evidence offboarding recorded. Read-only |
| Scheduled jobs | Every job the platform ships, with the latest run it recorded: how it ended, when it started, how long it took, what it changed, and the run / not-clean / skip counters. Read-only |
| Receipt | The stored receipt of one settled invoice (`<base>/:id/receipts/:invoiceId`) with the invoice's own lines, a print action and a standalone HTML download. Read-only |
| Invoices | One tenant's invoices, newest first, one bounded page at a time with a pager (`<base>/:id/invoices`). No search and no sort, because the platform answers neither over invoices. Each row opens the invoice |
| Invoice | One invoice (`<base>/:id/invoices/:invoiceId`): its own facts and lines, the receipt a settled invoice was issued (link to the receipt route and the HTML download), and every refund recorded against it, with the refund action (with billing, a gateway and the refund ledger) |

The list declares no sortable column and no advanced filter panel on purpose. The console translates
a closed set of filters (the status and plan chips) and refuses anything else, and a Holon
`QuerySort` cannot be read back — a sort that was ignored would be a list that lies about its order.

The audit tab narrows the trail by **action or by severity, one at a time**: that is what the audit
module can answer, and it counts a severity but not an action. Severity is a short closed set, so it
is a chip row; an action is one of thirty-two, so it stays a select. Choosing one filter puts the
other control back to "all", the service refuses a combination rather than answering it from a page
whose size nobody knows, and the trail panel's header says "cannot be counted" instead of showing a
total it cannot compute. The names in the two filters come from the audit module itself, so the
screen never carries a copy of its enums.

The subscription tab shows the subscription, one bounded page of its invoices, and the cancellation.
It needs only `TenantBillingService`, so an application that keeps plan changes to tenant admins
(`holon.tenant.console.plan-change-enabled=false`) still gets the invoices. Cancellation runs in
the platform's `SystemPermissionContext` — the billing writes are guarded by a tenant-bound
permission an operator does not have — and is not offered for a subscription that is already
cancelled or expired, because those states are terminal.

The billing tab is where a plan is **bought** rather than switched. "Upgrade…" opens the
checkout: it prices the change with the platform's own proration, shows what the target plan allows
(its quota limits, read from the quota definitions) and raises an invoice — and the plan stays where
it is until that invoice is paid, so nobody gets the features and quotas of a plan nobody paid for.
"Pay" charges the tenant's stored method through `PaymentCollectionService` and is offered only
when a gateway is configured and a method is attached; a declined charge leaves the invoice open and
says why, and the dialog does not close on an unpaid outcome. What happens next is the platform's
own reaction, not a console action: the settled invoice publishes `InvoicePaidEvent`, the listener
applies the pending upgrade — switching plan and quotas — and issues the receipt, and the screen
reloads to show the new plan. An upgrade the platform could not apply stays visible as pending
instead of being reported as done, and no receipt is written for an upgrade that did not happen. A
downgrade is refused by the checkout with a pointer to the immediate plan change: there is nothing
to buy, and the console does not invent a negative invoice.

The receipt screen is a route of its own (`<base>/:id/receipts/:invoiceId`) because a dialog cannot
be printed without the screen behind it. It reads the stored receipt — `RCP-<invoiceId>`, written
once when the payment was verified — and the invoice's own lines; nothing is recomputed, because a
receipt that disagreed with its invoice would be worse than no receipt. Print prints the screen, and
the download is a standalone, fully escaped HTML document with its own print stylesheet, which is the
one to send to a customer.

The invoice screens are routes of their own: `<base>/:id/invoices` lists the tenant's invoices and
`<base>/:id/invoices/:invoiceId` shows one. The list is deliberately **not** an `entityList`: that
component offers a search box, sortable columns and row positions, and the platform answers none of
them for invoices — it reads a bounded page and counts them. A list that offered a search it could
not honour would be lying about what it shows, so the screen pages newest-first, says which rows of
how many it is showing, and offers no search and no sort. The invoice screen shows the invoice's own
facts and lines, the receipt a settled invoice was issued (with a link to the receipt route and the
HTML download), and every refund recorded against it.

Refunds are recorded by the platform (`PaymentRefundService`) before the gateway is asked and
completed with its answer, so a screen that reloads after a refund shows it. "Refund…" shows what was
paid, what is still refundable and one request key generated when the dialog opens — a retried click
replays that request instead of making a second refund. A refund returns money: it does not un-pay
the invoice, does not rewrite the receipt and does not move the tenant back to an earlier plan, and
the screen says so. An invoice that is not settled, or one settled outside the platform, has no
provider charge to refund, so the action is disabled and the reason is on the dialog; an amount above
what is still refundable is refused by the platform in its own words and the dialog stays open.

The payment method panel offers the two steps a tenant needs before anything can be charged:
"Create billing customer" (the provider customer a method is attached to) and "Attach payment
method…", where an operator pastes the token a client-side tokenizer produced. The console never sees
card data and the platform stores only the provider's own references; the last four digits and the
expiry are what the provider returned with the token, kept so an operator can recognise the method.

The dunning panel reads the tenant's dunning case — state, attempts, when the next retry is due, when
grace ends, what the last attempt said — and offers one action, "Process due", which asks the platform
to do what its own schedule says is due at this instant. Nothing is forced: a retry that has not come
due and a grace period that has not run out are both left alone, and the screen reports "nothing was
due" rather than pretending it retried something.

The quotas tab shows what each registered quota reports for the tenant right now, against the limit
its plan sets. It is **read-only** and lives on the detail screen rather than in a screen of its own:
usage is a property of one tenant, and a separate screen would only repeat the tenant list. The
adapter reads one definition at a time instead of calling the module's `getAllQuotas`, which answers
every definition in one call and fails as a whole when a single one has no limit for the tenant's
plan - one misconfigured quota would otherwise turn into an empty screen. A quota the platform
cannot answer is a row that says so: `Not configured` when the plan has no limit for it, `Unreadable`
when a usage provider fails. The state follows the platform's own verdict (`exceeded` means usage
reached the limit); there is no invented "near limit" warning, and the tab adds no history - usage
over time needs the billing module. Reading a quota runs in the platform's `SystemPermissionContext`,
because a usage provider may read tenant data through a permission-guarded service (the module's own
`max_users` provider counts through `TenantUserService`) and an operator holds no tenant-bound
permission; the console has authorized the operator through its own authorizer first.

The operations screen (`<base>/attention`) is the answer to "what should I look at?". It is an
`entityList` over a projection of the registry row (`TenantAttention`), so the screen knows nothing
about how lifecycle state is stored, and the rows are read in the same declared order as the tenant
list. Each row states why the tenant is not operating normally and offers at most one action; a row
whose recorded lifecycle values cannot be parsed says so and offers none, rather than guessing a
state. The banner says what the screen cannot show: it cannot say when a stuck tenant will be
recovered - the scheduled jobs screen shows when a job last ran, and nothing records when one runs
next. The route is static and registered before the detail route, so `attention` is never read as a
tenant id.

The retention screen (`<base>/retention`) answers the question a data-retention review starts from:
whose data is still held, until when, and how far the disposition got. It is an `entityList` over a
projection of the registry row (`TenantRetention`) and is **read-only**: the disposition of a
tenant's data is applied by the offboarding reaper, and a console that could run it from a row would
make an irreversible step a click. The rows are the tenants carrying the tombstone marker, which is
what survives the tombstone scrub - the attention list is defined by registry status instead. A row
states what its record says in one sentence and how far the disposition got (`Retention running`,
`Retention elapsed`, `Disposition applied`, `Completed`, `Failed`, `Unknown`); a record whose values
cannot be parsed is reported as unreadable rather than guessed. "Evidence…" opens the recorded
`PHASE|timestamp|details` entries verbatim, including the tables a purge could not cover. The banner
says what the screen cannot show: when the reaper will next run, whether the export file written at
termination still exists, and anything the platform never recorded.

The scheduled jobs screen (`<base>/jobs`) answers the question the other two screens have to leave
open: when did a job last run, and how did it end. It is an `entityList` over what the platform
recorded (`JobRunSummary`), so the screen knows nothing about how a run is stored. Every job the
console knows about is listed whether or not it ran here - a job with no recorded run says so, and a
deployment with no job-run store says that instead, because "nothing is recorded" and "nothing ran"
are different answers. A row shows the last outcome (`Succeeded`, `Partial`, `Failed`, `No run
recorded`), when the run started and how long it took, how many units it changed, how many runs were
recorded, how many of them did not complete cleanly, and how often the job did not start because
another instance held its lock. The screen declares no filter and no sortable column, and the
service refuses both rather than answering from a list that would then be lying about what it shows;
a recorder that cannot be read is reported by the list itself instead of becoming an empty screen.
The banner says what the screen cannot show: when a job runs next, and any run before the latest one
- only the latest run per job is kept, and a skip never replaces it. The route is static and
registered before the detail route, so `jobs` is never read as a tenant id.

Every view is composed from the UI framework's own components and shipped CSS - detail panels with
header details and actions, key-value lists, chip groups, input builders, alerts and the
confirmation dialog - and adds no stylesheet of its own. Each list states in its panel header what
it is showing and what it cannot count, and each irreversible decision runs through the framework's
confirmation dialog with its action disabled until the decision is complete.

An operator action reports its outcome on the screen it was started from. A success reloads that
screen so the row and the tabs show the new state, and because a notification belongs to the page it
was opened on, the confirmation waits in the session and is opened on the screen the reload builds:
an operator reads "Acme Corporation suspended" on the fresh page instead of never seeing it. A
refusal writes nothing, so it is shown where the operator is and the screen is left alone; it is
also logged with its stack trace, because the message is written for an operator and the trace is
what explains it on the server.

## Authorization

- Every console call asks `TenantConsoleAuthorizer` first. The default delegates to the platform's
  `TenantAdminAuthorizer`; with no authorizer bean at all the console **denies everything** and
  logs how to fix it.
- The framework's `AccessPolicy` permits everything until an application installs one. The module
  installs one that answers the console's own permissions (`tenants:READ`, `tenants:SUSPEND`, …)
  from the console authorizer and passes every other permission to the policy the application had
  installed.
- The platform services authorize again. That is not redundant: an application may replace the
  console authorizer without replacing the platform one.
- Audit reads, chain verification and export are permission-guarded in the tenant's own context.
  A platform operator has no tenant-bound permissions, so the console — having authorized the
  operator itself — enters the platform's `SystemPermissionContext` for those calls only.

## Operator sign-in

Off by default. An application that authenticates operators its own way - SSO, a gateway in front of
the console, its own login view - must not find a second sign-in screen on its classpath, so the
console adds one only when `holon.tenant.console.sign-in-enabled=true`.

What it adds:

- a sign-in view built from the framework's `SignInPage`, registered **outside** the application's
  layout (a sign-in page inside the operator shell would show the navigation of a console the caller
  has not been admitted to yet);
- a sign-out view, so an application does not have to build a sign-out control into its own shell;
- an operator account source: the application's Spring Security `UserDetailsService`, unless the
  application declares a `TenantConsoleOperatorAccountService` of its own;
- a `PasswordEncoder` check against the account's encoded password, and a session established through
  the application's `SecurityContextRepository`;
- a `SecurityFilterChain` that requires an authenticated caller - **only when the application declares
  none**, because an application's own chain always wins.

What it does not decide: authorization. Signing in never grants the console. A signed-in caller who
may not administer tenants is refused by the console authorizer exactly as before, and the platform's
`TenantAdminAuthorizer` still requires its role (`holon.tenant.admin.required-role`, default
`PLATFORM_ADMIN`). The chain the module contributes authenticates; it never authorizes, and it leaves
Vaadin's annotation-driven navigation access control off - the console carries no security annotations
because it authorizes through its own authorizer, and the layout its views are routed into belongs to
the application.

The principal it establishes is a plain Spring `User` with no tenant: an operator administers the
control plane, and a tenant-bound principal would route the registry queries to a tenant schema where
no registry exists. Every refusal - unknown identifier, wrong password, disabled account - answers the
same way, and an unknown identifier still costs a password verification, so the sign-in form cannot be
used to find out which operator accounts exist.

## Extension points

| SPI | Purpose | Default |
|---|---|---|
| `TenantConsoleAuthorizer` | Who may see and do what | delegates to `TenantAdminAuthorizer`; denies everything when absent |
| `TenantConsoleExportHandler` | How an operator downloads the offboarding export | none — the console shows the server path the platform wrote |
| `TenantConsoleService` | The whole console backend | `DefaultTenantConsoleService` over the platform services |
| `TenantConsoleOperatorAccountService` | Where operator accounts live | adapts the application's `UserDetailsService`; refuses to start when there is none |
| `TenantConsoleSignInService` | How an operator is signed in and out | password verification against the account's encoded password, session through the application's `SecurityContextRepository` |

Every bean backs off when the application declares its own.

## What the host application has to provide

- A JPA `EntityManagerFactory`, `TenantAdminService`, `TenantOnboardingService` and
  `TenantOffboardingService`; the console service is only created when all of them exist.
- `holon.tenant.required=false` for a platform console. The framework's `TenantContextFilter`
  otherwise answers every request without a tenant identifier — which is every console request —
  with HTTP 400.
- For the console's own sign-in: a `PasswordEncoder` bean, and either a `UserDetailsService` bean or
  a `TenantConsoleOperatorAccountService` bean. Spring Security (`spring-security-config`,
  `spring-security-web`) and `vaadin-spring` have to be on the classpath.
- For the audit tab: `tenant-audit` **and** `tenant-permissions` on the classpath, and the audit
  tables (`audit_entries`, `tenant_audit_chain_head`) where the tenant's data lives.
- With `tenant-permissions` on the classpath the application must also satisfy that module: a
  `TenantUserRoleResolver` bean (only `tenant-users` contributes one) and the permission tables
  (`tenant_permissions`, `tenant_permission_overrides`, `tenant_custom_roles`). Without a resolver
  the module's `PermissionAspect` bean cannot be created and **the application does not start** —
  which is what happens to any application that adds `tenant-audit` without `tenant-users`.
- Under `SHARED` — the only strategy the console works under — the framework creates those tenant
  tables in the shared schema at startup (`SharedSchemaInitializer`, history table
  `tenant_shared_schema_history`), so nothing has to be written by hand. The scripts ship in
  `tenant-onboarding`: without it on the classpath the framework logs a warning and creates nothing,
  and the screens that read tenant data fail when opened. An application that keeps those tables
  somewhere else sets `holon.tenant.data.shared-migration.enabled=false` and owns them.

## Known limits

- **The console reads tenant data in platform scope, so it works under the `SHARED` schema
  strategy only.** Every tenant-bound call — audit, billing, quotas, payment method, refunds,
  dunning, plan change — enters `SystemPermissionContext.callAsSystem(...)` and the console's own
  actions run inside `TenantContext.callInPlatformScope(...)`; neither binds a tenant, and the
  platform services accept a caller-supplied id in platform scope. The tenant-aware DataSource
  therefore hands out the platform connection. Under `SHARED` that connection reads the same schema
  the tenant tables live in, which is why the harness and the e2e suite work. Under
  `SCHEMA_PER_TENANT` (and `DATABASE_PER_TENANT`) it reads the platform schema, where
  `audit_entries`, `tenant_billing_invoice`, `tenant_quota_usage` and the rest do not exist, so the
  screens that read tenant data fail when opened; the registry reads and the lifecycle actions,
  which are platform-side, keep working. This is a real limitation, found by reading the call paths
  — the console has never been run under `SCHEMA_PER_TENANT`. Fixing it means binding the tenant
  around each tenant-bound call (`TenantContext.runInTenantScope(tenantId, …)`), which changes how
  every platform service is called from here and is not done yet.
- The audit tab shows one bounded page of the newest entries and says so; the export is what contains
  everything. An export is materialised in memory before it is served.
- On a phone the audit trail is the framework's listing, so its five columns scroll sideways inside
  the panel rather than collapsing into rows; the page itself never overflows.
- On a phone the attention and retention rows carry the framework's row anatomy, so a long sentence
  is cut at the row's width; the full text is in the row's tooltip and on the desktop screen. The
  retention row's value is the deadline date alone for the same reason.
- Plan change needs billing on the classpath and a price for both plans; the platform never guesses
  money, so an unpriceable change cannot be confirmed.
- The list is not sortable: that is deliberate, see above. The audit trail filters by action or by
  severity, never by both, because the audit module answers one at a time.
- The subscription tab, the cancellation and the plan change are wired into the development harness
  and covered by the e2e suite (they are no longer gated). Two defects were found and fixed while
  verifying them. Reading a subscription used to fail with
  `UnknownPathException: Could not resolve attribute 'accessible' of Subscription`: Holon keeps one
  bean introspector per class loader, and the platform's rule that keeps computed getters
  (`isTrialing()`, `isAccessible()`) out of the bean model was registered only on the introspector
  of the class loader the application starts with — it is now declared as a `ServiceLoader` service
  in `tenant-core`. And every read or write of the billing **metering** entities failed with
  `UnknownEntityException: Could not resolve root entity 'invoicenumbersequence'`: they declared
  prefixed `@Entity(name = "billing…")` values, while Holon's bean datastore builds its query root
  from the class name and Hibernate registers an entity only under the name declared on it. The
  metering entities in `tenant-billing` now carry the name that path resolves, pinned by
  `BillingEntityNamesTest`; `Subscription` and `Invoice` were never affected only because their
  declared names coincided with the default. The harness runs billing with its three scheduled jobs
  off, no payment gateway, no webhook provider and a development `PlanPriceProvider` — none of that
  is a template for a deployment.
- The billing tab needs a `PaymentCollectionService` with a configured gateway: without one, Pay
  is not offered and the panel says why. The payment method is the one the gateway holds for the
  tenant — the console shows its type, last four digits and expiry, and never its reference. A
  receipt exists for every settled invoice, including one settled by the dunning job or a webhook,
  so a receipt can be found for an invoice the console never paid. A refund needs the provider
  charge the money came from, so an invoice settled outside the platform — or for a zero amount —
  cannot be refunded from here, and the screen says so instead of offering an action that would be
  refused. The refund ledger is read per invoice: there is no tenant-wide refund list yet.
- The upgrade invoice carries two lines — the charge for the new plan and the negated credit for the
  unused part of the old one — and no tax, because the immediate prorated plan change applies none
  either. The lines are written once and never changed, so an invoice raised before a price change
  keeps the amounts it was raised with.
- The quotas tab reports what the quota module says at the moment it is opened: usage is served
  from the module's short-lived cache, a quota with no usage provider reads zero, and a shared
  admission ledger can drift until the reconciliation job repairs it. The tab says so in its banner
  rather than presenting the numbers as exact.
- The scheduled jobs screen keeps only the latest run of each job, because that is what the platform
  records: there is no history, and no next-run time. On a phone the row carries the framework's row
  anatomy: the second line leads with when the run started and is cut at the row's width, and the
  amount is how long the run took rather than when it started, because a full timestamp is wider
  than the amount area. The full text is on the desktop screen.
- The sign-in form's identifier field is the framework's email field, so an operator account is
  identified by an email address. A deep link into the console lands on the console list after
  signing in, not on the record that was asked for.
- Reaching the sign-out view is an ordinary navigation, so a third-party page can end an operator's
  session by linking to it. Nothing is granted by it; an application that would rather not allow it
  leaves the route unused and posts to Spring Security's `/logout` from its shell.

## Verifying a change

```bash
mvn -pl tenant-admin-ui test                       # module tests: translation, authorization, audit adapter
cd tenant-admin-harness && .vaadin/vaadin-dev start # the dev harness, owned by the Vaadin dev-loop daemon
npx playwright test e2e                            # desktop and phone screens, plus the operator flows
npx playwright test e2e/billing-checkout.spec.ts  # upgrade checkout, payment, plan switch, receipt
npx playwright test e2e/billing-operations.spec.ts # payment method, invoice routes, refunds, dunning
```

The harness is development-only: it supplies a shell, a platform schema on H2, seed data and an
**unauthenticated** authorizer, and is never a template for a deployment.

The sign-in tests run against the same harness with the console's sign-in switched on:

```bash
# in tenant-admin-harness/src/main/resources/application.properties
holon.tenant.console.sign-in-enabled=true
.vaadin/vaadin-dev apply && .vaadin/vaadin-dev start
HARNESS_SIGNIN=1 npx playwright test e2e/signin.spec.ts
```

They cover an anonymous caller being sent to the sign-in page, a wrong password staying there, an
operator reaching the console, sign-out ending the session, and a signed-in caller who may not
administer tenants being refused. The harness's operator is `operator@holon.test` / `operator-secret`
and its member is `member@holon.test` / `member-secret`; both are fixed in-memory development
credentials.
