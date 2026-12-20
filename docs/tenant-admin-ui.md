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
| Depends on | `tenant-core`, `tenant-admin`, `tenant-onboarding`; **optional**: `tenant-billing`, `tenant-audit` (+ `tenant-permissions`) |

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
| `holon.tenant.console.base-path` | `tenants` | Route prefix: `<base>`, `<base>/new`, `<base>/:id`, `<base>/:id/edit` |
| `holon.tenant.console.page-size` | `25` | Rows per page of the desktop list |
| `holon.tenant.console.plan-change-enabled` | `true` | Offers the plan-change action; the change is still authorized and still refused when billing cannot price it |
| `holon.tenant.console.audit-page-size` | `50` | How many of the newest audit entries the audit tab shows; the export always contains every entry |

## The shell

The views carry no `@Route`: the module registers them at Vaadin service init into the layout the
application named, which is what lets an application change the prefix without touching the views.

A `SideNavModel` built once as a static field is initialised before the module's routes exist, so
its entry names the configured prefix; entries built per layout instance (a bottom tab bar, for
example) may name the view classes.

```java
private static final SideNavModel MENU = SideNavModel.builder()
        .item("Overview", OverviewView.class, VaadinIcon.HOME)
        .item("Tenants", "tenants", "vaadin:users")   // the console's route prefix
        .build();
```

For the stylesheet order and the shell components, follow the UI framework's demo module
(`DemoApplication` + `DemoMainLayout`): Aura base, shell theme, brand, app-shell utilities, then an
`AppLayout` with `MobileNative.install(this)`, a side nav and a bottom tab bar.

## What the screens do

| Screen | What it offers |
|---|---|
| List | Every tenant in display-name order, status and plan chips, search by name or id, per-row suspend / activate / terminate, "New tenant" |
| Detail | Identity, plan and features, preferences; tabs for provisioning, offboarding, subscription (with billing), audit (with audit), features and attributes; suspend with a reason, activate, resume provisioning, change plan, begin offboarding, resume termination, download export, terminate |
| New tenant | The six fields `TenantOnboardingService.onboard` takes; a duplicate id or a provisioning failure comes back as a save error |
| Edit tenant | The registry fields an operator may correct (name, locale, time zone, theme). The plan and the status are refused here: they are lifecycle state |
| Terminate | Reason, data disposition, retention, export format, and the tenant id typed to confirm. Not blocked by a missing export hand-off: the server path is shown instead |

The list declares no sortable column and no advanced filter panel on purpose. The console translates
a closed set of filters (the status and plan chips) and refuses anything else, and a Holon
`QuerySort` cannot be read back — a sort that was ignored would be a list that lies about its order.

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

## Extension points

| SPI | Purpose | Default |
|---|---|---|
| `TenantConsoleAuthorizer` | Who may see and do what | delegates to `TenantAdminAuthorizer`; denies everything when absent |
| `TenantConsoleExportHandler` | How an operator downloads the offboarding export | none — the console shows the server path the platform wrote |
| `TenantConsoleService` | The whole console backend | `DefaultTenantConsoleService` over the platform services |

Every bean backs off when the application declares its own.

## What the host application has to provide

- A JPA `EntityManagerFactory`, `TenantAdminService`, `TenantOnboardingService` and
  `TenantOffboardingService`; the console service is only created when all of them exist.
- `holon.tenant.required=false` for a platform console. The framework's `TenantContextFilter`
  otherwise answers every request without a tenant identifier — which is every console request —
  with HTTP 400.
- For the audit tab: `tenant-audit` **and** `tenant-permissions` on the classpath, and the audit
  tables (`audit_entries`, `tenant_audit_chain_head`) where the tenant's data lives.
- With `tenant-permissions` on the classpath the application must also satisfy that module: a
  `TenantUserRoleResolver` bean (only `tenant-users` contributes one) and the permission tables
  (`tenant_permissions`, `tenant_permission_overrides`, `tenant_custom_roles`). Without a resolver
  the module's `PermissionAspect` bean cannot be created and **the application does not start** —
  which is what happens to any application that adds `tenant-audit` without `tenant-users`.

## Known limits

- The audit tab shows one bounded page of the newest entries and says so; the export is what contains
  everything. An export is materialised in memory before it is served.
- On a phone the audit trail is the framework's listing, so its five columns scroll sideways inside
  the panel rather than collapsing into rows; the page itself never overflows.
- Plan change needs billing on the classpath and a price for both plans; the platform never guesses
  money, so an unpriceable change cannot be confirmed.
- The list is not sortable and the audit trail has no filters: both are deliberate, see above.

## Verifying a change

```bash
mvn -pl tenant-admin-ui test                       # module tests: translation, authorization, audit adapter
cd tenant-admin-harness && .vaadin/vaadin-dev start # the dev harness, owned by the Vaadin dev-loop daemon
npx playwright test e2e                            # desktop and phone screens, plus the operator flows
```

The harness is development-only: it supplies a shell, a platform schema on H2, seed data and an
**unauthenticated** authorizer, and is never a template for a deployment.
