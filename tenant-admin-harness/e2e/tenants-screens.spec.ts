import { expect, test } from '@playwright/test';

/**
 * The tenant administration console, driven against the real module: its views, its service and a
 * real tenant registry. The application is owned by the Vaadin dev loop daemon, so these tests only
 * drive it; screenshots go to target/harness-shots.
 */

const IOS_UA =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1';
const OUT = 'target/harness-shots';

async function noOverflow(page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
}

/**
 * Opens a screen with the dev-mode banner and toolbar removed: they sit on top of the phone header and
 * the bottom tab bar, so a screenshot that keeps them hides the UI it is meant to show. The overlay
 * re-attaches itself, so it is removed every time it appears.
 */
async function open(page, path) {
  await page.addInitScript(() => {
    const remove = () => document.querySelectorAll('vaadin-dev-tools').forEach((element) => element.remove());
    new MutationObserver(remove).observe(document, { childList: true, subtree: true });
    remove();
  });
  await page.goto(path, { waitUntil: 'domcontentloaded' });
}

/**
 * Text in the audit trail rather than in the filter that offers the same names: the action filter
 * lists every action the audit module records, so a plain text lookup finds its hidden options
 * first.
 */
function trail(page, text) {
  return page.locator(`:not(vaadin-select-item):text-is("${text}")`).first();
}

async function shot(page, name) {
  await page.waitForTimeout(600);
  await noOverflow(page);
  await page.screenshot({ path: `${OUT}/${name}.png` });
}

/**
 * The row-action trigger of the row that shows this tenant.
 *
 * <p>The grid's cells are slotted children of the grid rather than cells of a row element, so a
 * row cannot be located by its text. The row is walked instead: from the cell that shows the
 * tenant's name to the first cell that carries an actions trigger.
 */
async function rowActions(page, tenant) {
  const target = await page.evaluate((name) => {
    const cells = [...document.querySelectorAll('vaadin-grid-cell-content')].filter((cell) =>
      (cell.getAttribute('slot') || '').startsWith('vaadin-grid-cell-content-'),
    );
    const start = cells.findIndex((cell) => cell.textContent.includes(name));
    for (let i = Math.max(start, 0); i < cells.length; i++) {
      const trigger = cells[i].querySelector('[aria-label="More actions"]');
      if (trigger) {
        return trigger.getAttribute('popovertarget');
      }
    }
    return null;
  }, tenant);
  expect(target).not.toBeNull();
  return page.locator(`[popovertarget="${target}"]`);
}

test.describe('tenants desktop', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('list', async ({ page }) => {
    await open(page, '/tenants');
    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 60_000 });
    await shot(page, 'tenants-desktop-list');
  });

  test('a status chip narrows the list to that status', async ({ page }) => {
    await open(page, '/tenants');
    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('button', { name: 'Suspended', exact: true }).first().click();
    await expect(page.getByText('Hooli').first()).toBeVisible();
    await expect(page.getByText('Acme Corporation')).toHaveCount(0);
  });

  test('detail', async ({ page }) => {
    await open(page, '/tenants/acme');
    await expect(page.getByText('ops@acme.example').first()).toBeVisible({ timeout: 60_000 });
    await shot(page, 'tenants-desktop-detail');
  });

  test('new tenant form', async ({ page }) => {
    await open(page, '/tenants/new');
    await expect(page.getByText('Identity').first()).toBeVisible({ timeout: 60_000 });
    await shot(page, 'tenants-desktop-form');
  });

  test('audit tab lists the trail, verifies the chain and offers the export', async ({ page }) => {
    await open(page, '/tenants/acme');
    await expect(page.getByText('ops@acme.example').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('tab', { name: 'Audit' }).click();
    await expect(trail(page, 'TENANT_ONBOARDED')).toBeVisible();
    await expect(page.getByText('Not verified yet').first()).toBeVisible();

    await page.getByRole('button', { name: 'Verify chain' }).click();
    await expect(page.getByText('The chain is valid').first()).toBeVisible();
    await shot(page, 'tenants-desktop-audit');

    await page.getByRole('button', { name: 'Export…' }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Export', exact: true }).click();
    await expect(page.getByRole('link', { name: 'Download the export' })).toBeVisible();
  });

  test('quotas tab reports every quota, including the ones the platform cannot answer', async ({ page }) => {
    await open(page, '/tenants/acme');
    await expect(page.getByText('ops@acme.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Quotas' }).click();

    await expect(page.getByText('What this shows').first()).toBeVisible();
    // The platform's own user count, next to the fixed development usage of the other keys.
    await expect(page.getByText('12 of 50 used; 38 left.').first()).toBeVisible();
    await expect(page.getByText('12480 of 50000 used; 37520 left.').first()).toBeVisible();
    await expect(page.getByText('7 of 50 used; 43 left.').first()).toBeVisible();
    // A quota with no usage provider reads zero, and the console says what the platform said.
    await expect(page.getByText('0 of 25 used; 25 left.').first()).toBeVisible();
    // A quota with no limit for this tenant's plan is reported as such, not left out.
    await expect(page.getByText('No limit is configured for the PROFESSIONAL plan.').first()).toBeVisible();
    await shot(page, 'quotas-desktop');
  });

  test('a tenant at its limit is reported as at the limit', async ({ page }) => {
    await open(page, '/tenants/aperture');
    await expect(page.getByText('admin@aperture.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Quotas' }).click();

    await expect(page.getByText('3 of 3 used; the limit is reached.').first()).toBeVisible();
    await expect(page.getByText('2 of 2 used; the limit is reached.').first()).toBeVisible();
    await shot(page, 'quotas-desktop-at-limit');
  });

  test('a plan with no limit is reported as unlimited', async ({ page }) => {
    await open(page, '/tenants/globex');
    await expect(page.getByText('platform@globex.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Quotas' }).click();

    await expect(page.getByText('250000 used; the plan sets no limit.').first()).toBeVisible();
    await expect(page.getByText('40 used; the plan sets no limit.').first()).toBeVisible();
    await shot(page, 'quotas-desktop-unlimited');
  });

  test('audit tab narrows the trail with one filter at a time', async ({ page }) => {
    await open(page, '/tenants/hooli');
    await expect(page.getByText('billing@hooli.example').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('tab', { name: 'Audit' }).click();
    await expect(trail(page, 'TENANT_SUSPENDED')).toBeVisible();

    // Severity is a chip row and an action is a select: the audit module's own sets, one at a time.
    const actions = page.locator('vaadin-select');
    await expect(actions).toHaveCount(1);

    await page.getByRole('button', { name: 'WARNING', exact: true }).click();
    await expect(page.getByText(/entry · WARNING/)).toBeVisible();
    await shot(page, 'tenants-desktop-audit-severity');

    // Choosing an action clears the severity: a combination would be a page nobody can count.
    await actions.first().click();
    await page.getByRole('option', { name: 'LOGIN', exact: true }).click();
    await expect(page.getByText(/cannot be counted/)).toBeVisible();
    await expect(trail(page, 'Operator signed in')).toBeVisible();
    await expect(page.getByRole('button', { name: 'All severities', exact: true })).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    await shot(page, 'tenants-desktop-audit-action');
  });

  test('subscription tab lists the invoices and cancels the subscription', async ({ page }) => {
    await open(page, '/tenants/massive');
    await expect(page.getByText('ops@massive.example').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('tab', { name: 'Subscription' }).click();
    await expect(page.getByText('2 invoices').first()).toBeVisible();
    await expect(trail(page, 'inv-massive-1')).toBeVisible();
    await shot(page, 'tenants-desktop-subscription');

    // A cancelled subscription is terminal, and the registry is a file that survives a restart, so
    // a second run finds the action already gone.
    const cancel = page.getByRole('button', { name: 'Cancel subscription' }).first();
    if (await cancel.isEnabled()) {
      await cancel.click();
      const dialog = page.getByRole('alertdialog');
      await expect(dialog.getByText(/cannot be resumed/)).toBeVisible();
      await dialog.getByRole('button', { name: 'Cancel subscription', exact: true }).click();
      // The action reloads the screen it was started from, so the confirmation waits in the session
      // and is opened on the screen the reload builds: the operator reads the message on the fresh page.
      await expect(dialog).toHaveCount(0, { timeout: 30_000 });
      await expect(page.getByText(/subscription cancelled/).first()).toBeVisible({ timeout: 30_000 });
      await shot(page, 'tenants-desktop-subscription-cancelled-notice');
      await page.getByRole('tab', { name: 'Subscription' }).click();
      await expect(page.getByText('CANCELLED', { exact: true }).first()).toBeVisible({ timeout: 30_000 });
      await expect(page.getByRole('button', { name: 'Cancel subscription' }).first()).toBeDisabled();
      await shot(page, 'tenants-desktop-subscription-cancelled');
    } else {
      await expect(page.getByText('CANCELLED', { exact: true }).first()).toBeVisible();
    }
  });

  test('a plan change is priced before it is committed', async ({ page }) => {
    await open(page, '/tenants/piedpiper');
    await expect(page.getByText('team@piedpiper.example').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('button', { name: 'Change plan' }).first().click();
    // The plan-change dialog is not an alert: it stays open on a refusal so the operator can choose
    // again, so it carries the plain dialog role.
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText(/The new plan applies at once/)).toBeVisible();

    // The registry is a file that survives a restart, so the tenant may already have been moved by
    // an earlier run. The dialog never offers the plan the tenant is on, so the change always goes
    // to the other of the two paid plans.
    await dialog.locator('vaadin-select').first().click();
    const enterprise = page.getByRole('option', { name: 'Enterprise', exact: true });
    const target = (await enterprise.count()) > 0 ? 'Enterprise' : 'Professional';
    await page.getByRole('option', { name: target, exact: true }).first().click();

    // The money is shown before anything is written, and only a priced change can be confirmed.
    await expect(dialog.getByText('Credit for the unused period')).toBeVisible();
    await expect(dialog.getByText('Charge for the new plan')).toBeVisible();
    await expect(dialog.getByText(/^(Net due|Credit owed to the tenant)$/)).toBeVisible();
    const confirm = dialog.getByRole('button', { name: 'Change plan', exact: true });
    await expect(confirm).toBeEnabled();
    await shot(page, 'tenants-desktop-plan-change');

    await confirm.click();
    await expect(dialog).toHaveCount(0, { timeout: 30_000 });

    // The confirmation survives the reload: it is opened on the screen the reload builds.
    await expect(page.getByText(/moved to/).first()).toBeVisible({ timeout: 30_000 });
    await shot(page, 'tenants-desktop-plan-changed-notice');

    // The subscription carries the new plan, and the registry follows it: billing publishes the plan
    // change and the onboarding module copies it onto the tenant record.
    await page.getByRole('tab', { name: 'Subscription' }).click();
    await expect(page.getByText(target, { exact: true }).filter({ visible: true }).first())
      .toBeVisible({ timeout: 30_000 });
    await expect(page.getByText(/^\d+ invoices?$/).filter({ visible: true }).first()).toBeVisible();
    await shot(page, 'tenants-desktop-plan-changed');
  });

  test('termination cannot be confirmed until the reason and the tenant id are given', async ({ page }) => {
    await open(page, '/tenants/stark');
    await expect(page.getByText('Stark Industries').first()).toBeVisible({ timeout: 60_000 });
    // The secondary actions live behind the header's overflow button ("···"), which the framework
    // renders inside the detail header and which opens a context menu. It is located by the header it
    // belongs to, because the master list's rows carry a trigger with the same label.
    await page.locator('.entity-detail__header [aria-label="More actions"]:visible').first().click();
    await page.getByRole('menuitem', { name: /Terminate/ }).first().click();

    const dialog = page.getByRole('alertdialog');
    await expect(dialog.getByText(/cannot be undone/)).toBeVisible();
    const confirm = dialog.getByRole('button', { name: 'Terminate', exact: true });
    await expect(confirm).toBeDisabled();

    // Vaadin commits a text field's value on change, so each field is left before the guard is read.
    await dialog.getByLabel('Reason').fill('contract ended');
    await dialog.getByLabel('Reason').press('Tab');
    await expect(confirm).toBeDisabled();
    await dialog.getByLabel('Type stark to confirm').fill('stark');
    await dialog.getByLabel('Type stark to confirm').press('Tab');
    await expect(confirm).toBeEnabled();
    await shot(page, 'tenants-desktop-terminate');

    // The wizard is left without terminating anything: this test proves the guard, not the workflow.
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await expect(dialog).toHaveCount(0);
  });

  test('a row action confirms what it did on the reloaded list', async ({ page }) => {
    await open(page, '/tenants');
    await expect(page.getByText('Aperture Science').first()).toBeVisible({ timeout: 60_000 });

    // Suspend and then activate again, so the tenant is left as the seed has it and both
    // confirmations are read: the list is reloaded, and the message is opened on the list the
    // reload builds rather than lost with the page it was asked for on.
    await (await rowActions(page, 'Aperture Science')).click();
    await page.getByRole('menuitem', { name: /Suspend/ }).first().click();

    const dialog = page.getByRole('alertdialog');
    await expect(dialog.getByText(/lose access at once/)).toBeVisible();
    const confirm = dialog.getByRole('button', { name: 'Suspend', exact: true });
    await expect(confirm).toBeDisabled();
    await dialog.getByLabel('Reason').fill('checking the confirmation');
    await dialog.getByLabel('Reason').press('Tab');
    await expect(confirm).toBeEnabled();
    await confirm.click();

    await expect(dialog).toHaveCount(0, { timeout: 30_000 });
    await expect(page.getByText(/Aperture Science suspended/).first()).toBeVisible({ timeout: 30_000 });
    await shot(page, 'tenants-desktop-row-action-notice');

    await (await rowActions(page, 'Aperture Science')).click();
    await page.getByRole('menuitem', { name: /Activate/ }).first().click();
    await expect(page.getByText(/Aperture Science activated/).first()).toBeVisible({ timeout: 30_000 });
  });
});

test.describe('tenants phone', () => {
  test.use({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    deviceScaleFactor: 2,
    userAgent: IOS_UA,
  });

  test('list', async ({ page }) => {
    await open(page, '/tenants');
    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 60_000 });
    await shot(page, 'tenants-phone-list');
  });

  test('detail', async ({ page }) => {
    await open(page, '/tenants/acme');
    await expect(page.getByText('ops@acme.example').first()).toBeVisible({ timeout: 60_000 });
    await shot(page, 'tenants-phone-detail');
  });

  test('new tenant form', async ({ page }) => {
    await open(page, '/tenants/new');
    await expect(page.getByText('Identity').first()).toBeVisible({ timeout: 60_000 });
    await shot(page, 'tenants-phone-form');
  });

  test('audit tab', async ({ page }) => {
    await open(page, '/tenants/acme');
    await expect(page.getByText('ops@acme.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Audit' }).click();
    await expect(trail(page, 'TENANT_ONBOARDED')).toBeVisible();
    await shot(page, 'tenants-phone-audit');
  });

  test('quotas tab on a phone', async ({ page }) => {
    await open(page, '/tenants/acme');
    await expect(page.getByText('ops@acme.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Quotas' }).click();
    await expect(page.getByText('12 of 50 used; 38 left.').first()).toBeVisible();
    await shot(page, 'quotas-phone');
  });

  test('subscription tab on a phone', async ({ page }) => {
    await open(page, '/tenants/acme');
    await expect(page.getByText('ops@acme.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Subscription' }).click();
    await expect(page.getByText('2 invoices').first()).toBeVisible();
    await shot(page, 'tenants-phone-subscription');
  });

  test('audit filters on a phone', async ({ page }) => {
    await open(page, '/tenants/hooli');
    await expect(page.getByText('billing@hooli.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Audit' }).click();
    await expect(trail(page, 'TENANT_SUSPENDED')).toBeVisible();

    await page.getByRole('button', { name: 'WARNING', exact: true }).click();
    await expect(page.getByText(/entry · WARNING/)).toBeVisible();
    await shot(page, 'tenants-phone-audit-filter');
  });
});

// The operations screen: a static route under the console's prefix, so it also proves that the
// detail route's ":id" parameter does not swallow it.
test.describe('operations desktop', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('every tenant that is not operating normally, with what its record says', async ({ page }) => {
    await open(page, '/tenants/attention');
    await expect(page.getByText('What this screen shows').first()).toBeVisible({ timeout: 60_000 });

    // The rows the seed leaves in a state an operator has to look at. Cyberdyne is left out on
    // purpose: the flow tests below resume its provisioning, so a second run would not find it here.
    await expect(page.getByText('Hooli').first()).toBeVisible();
    await expect(page.getByText('Umbrella Health').first()).toBeVisible();
    await expect(page.getByText('Soylent Corp').first()).toBeVisible();
    await expect(page.getByText('Wayne Enterprises').first()).toBeVisible();

    // What each record says, and when it was recorded.
    await expect(page.getByText('Suspended: unpaid invoice for three months').first()).toBeVisible();
    await expect(page.getByText('2026-12-01 09:30 UTC').first()).toBeVisible();
    await expect(page.getByText(/Offboarding is under way: TERMINATING, stage EXPORTED/).first()).toBeVisible();
    await expect(page.getByText(/Terminated and tombstoned; its data is purged after/).first()).toBeVisible();
    await expect(page.getByText('Provisioning has not finished: the tenant cannot be used yet.').first())
      .toBeVisible();

    // An operating tenant is not on this screen, whatever the tenant list shows.
    await expect(page.getByText('Acme Corporation')).toHaveCount(0);

    await shot(page, 'attention-desktop');
  });

  test('the operations screen is reachable from the navigation', async ({ page }) => {
    await open(page, '/tenants');
    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('link', { name: 'Attention' }).first().click();
    await expect(page).toHaveURL(/\/tenants\/attention$/, { timeout: 30_000 });
    await expect(page.getByText('What this screen shows').first()).toBeVisible();
  });
});

test.describe('operations phone', () => {
  test.use({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    deviceScaleFactor: 2,
    userAgent: IOS_UA,
  });

  test('the operations screen on a phone', async ({ page }) => {
    await open(page, '/tenants/attention');
    await expect(page.getByText('Umbrella Health').first()).toBeVisible({ timeout: 60_000 });
    await expect(page.getByText(/Offboarding is under way/).first()).toBeVisible();
    await shot(page, 'attention-phone');
  });
});

// The retention screen: a second static route under the console's prefix.
test.describe('retention desktop', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('every tombstoned tenant, with what its record says about the data', async ({ page }) => {
    await open(page, '/tenants/retention');
    await expect(page.getByText('What this screen shows').first()).toBeVisible({ timeout: 60_000 });

    await expect(page.getByText('Hitchhiker Labs').first()).toBeVisible();
    await expect(page.getByText('Soylent Corp').first()).toBeVisible();
    await expect(page.getByText('Vandelay Industries').first()).toBeVisible();

    // The two states that do not depend on when the suite runs: a retention window that has
    // already elapsed, and an offboarding that is complete. Soylent's window is still open, so
    // only its recorded deadline is asserted.
    await expect(page.getByText('Retention ended 2026-10-31 09:00 UTC; awaiting the reaper (delete).').first())
      .toBeVisible();
    await expect(page.getByText('Offboarding complete; the record is kept as evidence.').first()).toBeVisible();
    await expect(page.getByText('2026-12-30 18:00 UTC').first()).toBeVisible();
    await expect(page.getByText('Retention elapsed', { exact: true }).first()).toBeVisible();
    await expect(page.getByText('Completed', { exact: true }).first()).toBeVisible();

    // A tenant that is not tombstoned is not on this screen.
    await expect(page.getByText('Acme Corporation')).toHaveCount(0);
    await expect(page.getByText('Hooli')).toHaveCount(0);

    await shot(page, 'retention-desktop');
  });

  test('the evidence a purge recorded is readable from the row', async ({ page }) => {
    await open(page, '/tenants/retention');
    await expect(page.getByText('Vandelay Industries').first()).toBeVisible({ timeout: 60_000 });

    await (await rowActions(page, 'Vandelay Industries')).click();
    await page.getByRole('menuitem', { name: /Evidence/ }).first().click();

    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText('Evidence of Vandelay Industries')).toBeVisible();
    // Each entry is PHASE|timestamp|details; the disposition entry names the participants and the
    // tables they could not cover.
    await expect(dialog.getByText(/ANONYMISED/).first()).toBeVisible();
    await expect(dialog.getByText(/uncovered=none/).first()).toBeVisible();
    await shot(page, 'retention-evidence');

    await dialog.getByRole('button', { name: 'Done' }).click();
    await expect(dialog).toHaveCount(0);
  });

  test('the retention screen is reachable from the navigation', async ({ page }) => {
    await open(page, '/tenants');
    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('link', { name: 'Retention' }).first().click();
    await expect(page).toHaveURL(/\/tenants\/retention$/, { timeout: 30_000 });
    await expect(page.getByText('What this screen shows').first()).toBeVisible();
  });
});

test.describe('retention phone', () => {
  test.use({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    deviceScaleFactor: 2,
    userAgent: IOS_UA,
  });

  test('the retention screen on a phone', async ({ page }) => {
    await open(page, '/tenants/retention');
    await expect(page.getByText('Vandelay Industries').first()).toBeVisible({ timeout: 60_000 });
    await expect(page.getByText('Completed', { exact: true }).first()).toBeVisible();
    await shot(page, 'retention-phone');
  });
});

// The scheduled jobs screen: a third static route under the console's prefix. The harness runs one
// job - audit retention, with a retention period long enough to purge nothing - so the screen has a
// real recorded run next to the jobs that are switched off here.
test.describe('jobs desktop', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('every job the platform ships, with the run that was recorded for it', async ({ page }) => {
    await open(page, '/tenants/jobs');
    await expect(page.getByText('What this screen shows').first()).toBeVisible({ timeout: 60_000 });

    // Every job the console knows about is listed, whether or not it ran in this deployment.
    await expect(page.getByText('Stale provisioning reaper').first()).toBeVisible();
    await expect(page.getByText('Offboarding reaper').first()).toBeVisible();
    await expect(page.getByText('Quota reconciliation').first()).toBeVisible();
    await expect(page.getByText('Audit retention').first()).toBeVisible();
    await expect(page.getByText('Subscription renewals').first()).toBeVisible();
    await expect(page.getByText('Dunning', { exact: true }).first()).toBeVisible();
    await expect(page.getByText('Usage reconciliation').first()).toBeVisible();

    // The one job this harness runs recorded a real pass; the others were never run here, and the
    // screen says which of the two reasons nothing is known rather than leaving the row empty.
    await expect(page.getByText(/purged \d+ entr(y|ies) older than/).first()).toBeVisible();
    await expect(page.getByText('No run recorded', { exact: true }).first()).toBeVisible();
    await expect(page.getByText(/No run has been recorded/).first()).toBeVisible();

    await shot(page, 'jobs-desktop');
  });

  test('a search narrows the jobs to the ones that match', async ({ page }) => {
    await open(page, '/tenants/jobs');
    await expect(page.getByText('Audit retention').first()).toBeVisible({ timeout: 60_000 });

    // The prompt is on the field's inner input: the host element carries the same attribute and
    // cannot be typed into. The framework reads the field when the search is submitted, so Enter is
    // part of the search rather than an extra step.
    const search = page.locator('input[placeholder="Search by job, outcome or what it said…"]');
    await search.fill('dunning');
    await search.press('Enter');
    await expect(page.getByText('Dunning', { exact: true }).first()).toBeVisible();
    // The grid keeps the cells it no longer shows in the DOM, so a row that went away is asserted as
    // not visible rather than as absent.
    await expect(page.getByText('Quota reconciliation').first()).toBeHidden();
    // The framework shows "Reached end of data" for two seconds when a search narrows the list below a
    // page; the screenshot waits for that notice to leave so it shows the settled screen.
    await expect(page.getByText('Reached end of data', { exact: true })).toBeHidden({ timeout: 10_000 });
    await shot(page, 'jobs-desktop-search');
  });

  test('the jobs screen is reachable from the navigation', async ({ page }) => {
    await open(page, '/tenants');
    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('link', { name: 'Jobs' }).first().click();
    await expect(page).toHaveURL(/\/tenants\/jobs$/, { timeout: 30_000 });
    await expect(page.getByText('What this screen shows').first()).toBeVisible();
  });
});

test.describe('jobs phone', () => {
  test.use({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    deviceScaleFactor: 2,
    userAgent: IOS_UA,
  });

  test('the jobs screen on a phone', async ({ page }) => {
    await open(page, '/tenants/jobs');
    await expect(page.getByText('Audit retention').first()).toBeVisible({ timeout: 60_000 });
    // A row that ran leads its second line with when it ran, and its amount is how long the run took:
    // a full timestamp is too wide for the amount and would run over the job's name.
    await expect(page.getByText(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2} UTC · purged \d+ entr(y|ies) older than/).first())
      .toBeVisible();
    await expect(page.getByText(/^\d+(\.\d+)? (ms|s)$/).first()).toBeVisible();
    await shot(page, 'jobs-phone');
  });
});

// Last, because these write to the registry the screenshots above show.
test.describe('tenants flows', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('provision a tenant through the onboarding service', async ({ page }) => {
    const id = `northwind-${Date.now().toString().slice(-5)}`;
    await open(page, '/tenants/new');
    await expect(page.getByText('Identity').first()).toBeVisible({ timeout: 60_000 });
    await page.getByLabel('Tenant id').fill(id);
    await page.getByLabel('Name').fill('Northwind Traders');
    await page.getByLabel('Admin email').fill('admin@northwind.example');
    // The form has a header button and a sticky footer button with the same label.
    await page.getByRole('button', { name: 'Save tenant' }).first().click();
    await expect(page).toHaveURL(new RegExp(`/tenants/${id}$`), { timeout: 30_000 });
    await expect(page.getByText('Northwind Traders').first()).toBeVisible();
  });

  test('edit an existing tenant', async ({ page }) => {
    await open(page, '/tenants/aperture/edit');
    const name = page.getByLabel('Name');
    await expect(name).toBeVisible({ timeout: 60_000 });
    // The registry is a file-backed database that survives a restart, so the test never assumes
    // which name the previous run left behind.
    const updated = `Aperture ${Date.now().toString().slice(-4)}`;
    await name.fill(updated);
    await page.getByRole('button', { name: 'Save tenant' }).first().click();
    await expect(page).toHaveURL(/\/tenants\/aperture$/, { timeout: 30_000 });
    await expect(page.getByText(updated).first()).toBeVisible();
  });

  test('a tenant left provisioning can be resumed', async ({ page }) => {
    await open(page, '/tenants/cyberdyne');
    await expect(page.getByText('Cyberdyne Systems').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('button', { name: 'Resume provisioning' }).first().click();

    // Resuming completes the provisioning, so the tenant is active: the resume action is gone and
    // the reversible suspension is offered instead.
    await expect(page.getByRole('button', { name: 'Resume provisioning' })).toHaveCount(0, { timeout: 30_000 });
    await expect(page.getByRole('button', { name: 'Suspend', exact: true }).first()).toBeVisible({ timeout: 30_000 });
  });

  test('suspend records the reason, activate clears it', async ({ page }) => {
    await open(page, '/tenants/initech');
    await expect(page.getByText('Initech').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('button', { name: 'Suspend', exact: true }).first().click();
    const dialog = page.getByRole('alertdialog');
    await dialog.getByLabel('Reason').fill('unpaid invoice');
    await dialog.getByLabel('Reason').press('Tab');
    await dialog.getByRole('button', { name: 'Suspend', exact: true }).click();

    // The reason is recorded on the tenant and shown in its identity panel.
    await expect(page.getByText('unpaid invoice').first()).toBeVisible({ timeout: 30_000 });

    await page.getByRole('button', { name: 'Activate', exact: true }).first().click();
    await expect(page.getByText('unpaid invoice')).toHaveCount(0, { timeout: 30_000 });
  });
});
