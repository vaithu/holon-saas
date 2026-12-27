import { expect, test } from '@playwright/test';

/**
 * The upgrade checkout, driven against the real platform: pick a plan, raise the invoice, pay it,
 * and watch the plan, the quotas and the receipt follow. The application is owned by the Vaadin dev
 * loop daemon, so these tests only drive it; screenshots go to target/harness-shots.
 *
 * The upgrade is bought for `veridian`, a tenant seeded for this file alone: the flow changes its
 * plan, its quotas and its invoices for good, and the screens that assert on a tenant's state have
 * their own tenants. Buying it for a tenant the other specs read would make their result depend on
 * which file ran first.
 */

const IOS_UA =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1';
const OUT = 'target/harness-shots';

async function noOverflow(page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
}

async function open(page, path) {
  await page.addInitScript(() => {
    const remove = () => document.querySelectorAll('vaadin-dev-tools').forEach((element) => element.remove());
    new MutationObserver(remove).observe(document, { childList: true, subtree: true });
    remove();
  });
  await page.goto(path, { waitUntil: 'domcontentloaded' });
}

async function shot(page, name) {
  await page.waitForTimeout(600);
  await noOverflow(page);
  await page.screenshot({ path: `${OUT}/${name}.png` });
}

/** Text that is not an option of a select: a plan name appears in the select's own list too. */
function shown(page, text) {
  return page.locator(`:not(vaadin-select-item):text-is("${text}")`).first();
}

test.describe('billing desktop', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('an upgrade is bought before it is applied, and paying it switches the plan, the quotas and issues the receipt', async ({
    page,
  }) => {
    // The whole flow - three navigations, two dialogs and a payment - needs more than the default minute.
    test.setTimeout(240_000);
    await open(page, '/tenants/veridian');
    await expect(page.getByText('ops@veridian.example').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('tab', { name: 'Billing' }).click();
    await expect(page.getByText('What this tab does').first()).toBeVisible();
    // The payment method the seeded profile carries, and the gateway that can charge it.
    await expect(page.getByText('Card •••• 4242').first()).toBeVisible();
    await expect(page.getByText('Configured', { exact: true }).first()).toBeVisible();
    await shot(page, 'billing-desktop-tab');

    // The registry is a file that survives a restart, so an earlier run may already have bought the
    // upgrade. In that case there is nothing left to buy and the receipt of that run is checked.
    const alreadyUpgraded = (await page.getByText('Enterprise plan').count()) > 0;
    if (alreadyUpgraded) {
      await expect(page.getByText('No pending upgrade').first()).toBeVisible();
      await page.getByRole('button', { name: 'Receipt' }).first().click();
      await expect(page.getByText('Payment receipt').first()).toBeVisible({ timeout: 30_000 });
      await expect(page.getByText(/Plan upgrade from PROFESSIONAL to ENTERPRISE/).first()).toBeVisible();
      await shot(page, 'billing-desktop-receipt');
      return;
    }

    await page.getByRole('button', { name: 'Upgrade plan…' }).click();
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText(/Nothing changes until the invoice is paid/)).toBeVisible();
    // The plan the tenant is on is never offered.
    await dialog.locator('vaadin-select').first().click();
    await expect(page.getByRole('option', { name: 'Professional', exact: true })).toHaveCount(0);
    await page.getByRole('option', { name: 'Enterprise', exact: true }).first().click();

    // The money and the quotas of the target plan are shown before anything is written.
    await expect(dialog.getByText('Credit for the unused period')).toBeVisible();
    await expect(dialog.getByText('Charge for the new plan')).toBeVisible();
    await expect(dialog.getByText('Invoice amount')).toBeVisible();
    // A quota the target plan does not configure is shown as the gap it is, not left out.
    await expect(dialog.getByText('Not configured for this plan').first()).toBeVisible();
    const raise = dialog.getByRole('button', { name: 'Raise invoice', exact: true });
    await expect(raise).toBeEnabled();
    await shot(page, 'billing-desktop-checkout-quote');

    await raise.click();
    // The invoice is raised and the pay dialog opens on it: the plan has not changed yet.
    const pay = page.getByRole('dialog');
    await expect(pay.getByText(/^INV-\d+$/).first()).toBeVisible({ timeout: 30_000 });
    await expect(pay.getByText('Card •••• 4242').first()).toBeVisible();
    await expect(page.getByText('Professional plan').first()).toBeVisible();
    await shot(page, 'billing-desktop-pay-dialog');

    await pay.getByRole('button', { name: /^Pay / }).click();
    // The payment reloads the screen it was started from, so the confirmation waits in the session
    // and is opened on the screen the reload builds.
    await expect(page.getByText(/is paid\. The receipt is on the invoice\./).first()).toBeVisible({
      timeout: 30_000,
    });
    await shot(page, 'billing-desktop-paid-notice');

    // The registry follows the plan change billing published: the header says so.
    await expect(page.getByText('Enterprise plan').first()).toBeVisible({ timeout: 30_000 });

    // The upgrade is no longer pending, the invoice is paid and its receipt is one click away.
    await page.getByRole('tab', { name: 'Billing' }).click();
    await expect(page.getByText('No pending upgrade').first()).toBeVisible();
    await expect(shown(page, 'PAID')).toBeVisible();
    await shot(page, 'billing-desktop-after-payment');

    await page.getByRole('button', { name: 'Receipt' }).first().click();
    await expect(page.getByText('Payment receipt').first()).toBeVisible({ timeout: 30_000 });
    await expect(page.getByText(/^RCP-INV-\d+$/).first()).toBeVisible();
    await expect(page.getByText(/Plan upgrade from PROFESSIONAL to ENTERPRISE/).first()).toBeVisible();
    await expect(page.getByText(/sbx_ch_\d+/).first()).toBeVisible();
    await expect(page.getByRole('link', { name: /Download the receipt/ })).toBeVisible();
    await shot(page, 'billing-desktop-receipt');

    // The quotas switched with the plan: the limits are the enterprise ones now.
    await open(page, '/tenants/veridian');
    await expect(page.getByText('ops@veridian.example').first()).toBeVisible({ timeout: 60_000 });
    await page.getByRole('tab', { name: 'Quotas' }).click();
    // Veridian has four users and no usage on the other keys; on ENTERPRISE no quota has a limit.
    await expect(page.getByText('4 used; the plan sets no limit.').first()).toBeVisible();
    await expect(page.getByText('No limit is configured for the ENTERPRISE plan.').first()).toBeVisible();
    await shot(page, 'billing-desktop-quotas-after-upgrade');
  });

  test('a declined payment leaves the invoice unpaid and the plan unchanged', async ({ page }) => {
    await open(page, '/tenants/hooli');
    await expect(page.getByText('billing@hooli.example').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('tab', { name: 'Billing' }).click();
    await expect(page.getByText('inv-hooli-1').first()).toBeVisible();

    await page.getByRole('button', { name: 'Pay', exact: true }).first().click();
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText('inv-hooli-1').first()).toBeVisible();

    await dialog.getByRole('button', { name: /^Pay / }).click();
    // The gateway refused the charge: the dialog stays open and says what the platform said. Nothing
    // is marked paid, so no receipt is issued and the plan is untouched.
    await expect(page.getByText(/DECLINED/).first()).toBeVisible({ timeout: 30_000 });
    // The pay button is still there: the dialog did not close on a refusal. (The dialog's own host
    // element has no box of its own, so what is asserted is its content.)
    await expect(dialog.getByRole('button', { name: /^Pay / })).toBeVisible();
    await shot(page, 'billing-desktop-payment-declined');

    await dialog.getByRole('button', { name: 'Cancel', exact: true }).click();
    await expect(dialog).toHaveCount(0, { timeout: 30_000 });
    await expect(shown(page, 'PAST_DUE')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Receipt' })).toHaveCount(0);
  });
});

test.describe('billing phone', () => {
  test.use({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    deviceScaleFactor: 2,
    userAgent: IOS_UA,
  });

  test('the billing tab and a receipt read on a phone', async ({ page }) => {
    await open(page, '/tenants/massive');
    await expect(page.getByText('ops@massive.example').first()).toBeVisible({ timeout: 60_000 });

    await page.getByRole('tab', { name: 'Billing' }).click();
    await expect(page.getByText('What this tab does').first()).toBeVisible();
    await expect(page.getByText('Card •••• 4242').first()).toBeVisible();
    await shot(page, 'billing-phone-tab');

    // The seeded paid invoice of this tenant carries its receipt.
    await page.getByRole('button', { name: 'Receipt' }).first().click();
    await expect(page.getByText('Payment receipt').first()).toBeVisible({ timeout: 30_000 });
    await expect(page.getByText('RCP-inv-massive-1').first()).toBeVisible();
    await shot(page, 'billing-phone-receipt');
  });
});
