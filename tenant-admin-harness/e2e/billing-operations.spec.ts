import { expect, test } from '@playwright/test';

/**
 * The payment operations, driven against the real platform: create the provider customer, attach a
 * tokenised payment method, pay an open invoice, refund part of it, and watch the platform refuse
 * what it must refuse. The application is owned by the Vaadin dev loop daemon, so these tests only
 * drive it; screenshots go to target/harness-shots.
 *
 * Everything here belongs to `tyrell`, a tenant seeded for this file alone: it starts with no
 * provider customer and no payment method, and paying and refunding change its invoices and its
 * refunds for good. The dunning case is `hooli`'s, which the platform already chases for an unpaid
 * invoice - the flow advances it once and then has nothing left to do, which is the point.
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

/** Text that is not an option of a select: a status name appears in a select's own list too. */
function shown(page, text) {
  return page.locator(`:not(vaadin-select-item):text-is("${text}")`).first();
}

/** The billing tab, re-opened because every action that changes money reloads the screen. */
async function billingTab(page) {
  await page.getByRole('tab', { name: 'Billing' }).click();
  await expect(page.getByText('What this tab does').first()).toBeVisible();
}

test.describe('payment operations desktop', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('a method is attached, an invoice is paid and partly refunded, and an over-refund is refused', async ({
    page,
  }) => {
    // Customer, method, payment and refund - four round trips through a reload each.
    test.setTimeout(300_000);
    await open(page, '/tenants/tyrell');
    await expect(page.getByText('billing@tyrell.example').first()).toBeVisible({ timeout: 60_000 });
    await billingTab(page);

    // The tenant starts without a provider customer, so nothing can be charged or attached.
    if ((await page.getByText('No payment profile').count()) > 0) {
      await expect(page.getByRole('button', { name: 'Attach payment method…' })).toBeDisabled();
      await shot(page, 'operations-desktop-no-payment-profile');
      await page.getByRole('button', { name: 'Create billing customer' }).click();
      await expect(page.getByText(/has a billing customer/).first()).toBeVisible({ timeout: 30_000 });
      await billingTab(page);
    }

    // The method is the token a client-side tokenizer produced; the console never sees card data.
    if ((await page.getByText('Card •••• 4242').count()) === 0) {
      await page.getByRole('button', { name: 'Attach payment method…' }).click();
      const dialog = page.getByRole('dialog');
      await expect(dialog.getByText('Where this token comes from')).toBeVisible();
      await dialog.getByLabel('Provider token').fill('tok_visa_tyrell');
      await dialog.getByLabel('Last four digits').fill('4242');
      await dialog.getByLabel('Expiry month').fill('12');
      await dialog.getByLabel('Expiry year').fill('2030');
      await shot(page, 'operations-desktop-payment-method-dialog');
      await dialog.getByRole('button', { name: 'Attach method' }).click();
      await expect(page.getByText(/A payment method was attached to Tyrell Corporation/).first()).toBeVisible({
        timeout: 30_000,
      });
      await billingTab(page);
      await expect(page.getByText('Card •••• 4242').first()).toBeVisible();
    }

    // The invoice route: an open invoice has no receipt and nothing to refund yet.
    await open(page, '/tenants/tyrell/invoices/inv-tyrell-1');
    await expect(page.getByText('Invoice inv-tyrell-1').first()).toBeVisible({ timeout: 60_000 });
    if ((await page.getByRole('button', { name: 'Pay', exact: true }).count()) > 0) {
      await expect(page.getByText('No receipt was issued').first()).toBeVisible();
      await expect(page.getByText('Nothing can be refunded').first()).toBeVisible();
      await shot(page, 'operations-desktop-invoice-unpaid');

      await page.getByRole('button', { name: 'Pay', exact: true }).click();
      const pay = page.getByRole('dialog');
      await expect(pay.getByText('Card •••• 4242').first()).toBeVisible();
      await pay.getByRole('button', { name: /^Pay / }).click();
      await expect(page.getByText(/is paid\. The receipt is on this invoice\./).first()).toBeVisible({
        timeout: 30_000,
      });
    }

    // Paid: the receipt names the provider charge, which is what a refund returns the money from.
    await expect(page.getByText('RCP-inv-tyrell-1').first()).toBeVisible({ timeout: 30_000 });
    await expect(page.getByText(/sbx_ch_\d+/).first()).toBeVisible();
    await expect(page.getByText(/Still refundable: [^0-9]*149[.,]00/).first()).toBeVisible();
    await shot(page, 'operations-desktop-invoice-paid');

    if ((await page.getByText(/^#1 · /).count()) === 0) {
      await page.getByRole('button', { name: 'Refund…' }).click();
      const refund = page.getByRole('dialog');
      await expect(refund.getByText('What a refund does, and does not do')).toBeVisible();
      await expect(refund.getByText('Still refundable').first()).toBeVisible();
      // The request key is generated when the dialog opens and shown: a retried click replays it.
      await expect(refund.getByText(/^console-[0-9a-f-]{36}$/).first()).toBeVisible();
      await refund.getByLabel(/Amount to refund/).fill('100.00');
      await refund.getByLabel('Why the refund is made').fill('duplicate charge');
      await shot(page, 'operations-desktop-refund-dialog');
      await refund.getByRole('button', { name: 'Refund', exact: true }).click();
      await expect(page.getByText(/was recorded for invoice inv-tyrell-1\./).first()).toBeVisible({
        timeout: 30_000,
      });
    }

    // The refund is recorded, and what can still be refunded went down by exactly that amount.
    await expect(page.getByText(/^#1 · /).first()).toBeVisible({ timeout: 30_000 });
    await expect(shown(page, 'SUCCEEDED')).toBeVisible();
    await expect(page.getByText(/Still refundable: [^0-9]*49[.,]00/).first()).toBeVisible();
    await shot(page, 'operations-desktop-invoice-refunded');

    // More than what is left is refused by the platform, in its own words, and nothing is recorded.
    await page.getByRole('button', { name: 'Refund…' }).click();
    const over = page.getByRole('dialog');
    await over.getByLabel(/Amount to refund/).fill('500.00');
    await over.getByRole('button', { name: 'Refund', exact: true }).click();
    await expect(page.getByText(/exceeds what is still refundable/).first()).toBeVisible({ timeout: 30_000 });
    // The dialog stays open: the operator can read the refusal and correct the amount.
    await expect(over.getByRole('button', { name: 'Refund', exact: true })).toBeVisible();
    await shot(page, 'operations-desktop-refund-refused');
    await over.getByRole('button', { name: 'Cancel', exact: true }).click();
    await expect(over).toHaveCount(0, { timeout: 30_000 });

    // A refund returns money: the invoice is still paid, the receipt is untouched, and no second
    // refund was written.
    await expect(page.getByText(/Still refundable: [^0-9]*49[.,]00/).first()).toBeVisible();
    await expect(shown(page, 'PAID')).toBeVisible();
    await expect(page.getByText('RCP-inv-tyrell-1').first()).toBeVisible();
    await expect(page.getByText(/^#2 · /)).toHaveCount(0);
  });

  test('an invoice settled outside the platform has nothing to refund', async ({ page }) => {
    await open(page, '/tenants/tyrell/invoices/inv-tyrell-2');
    await expect(page.getByText('Invoice inv-tyrell-2').first()).toBeVisible({ timeout: 60_000 });

    // Its receipt names no provider charge, so the platform has no charge to return the money from.
    await expect(page.getByText('Nothing can be refunded').first()).toBeVisible();
    await page.getByRole('button', { name: 'Refund…' }).click();
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText('This invoice cannot be refunded')).toBeVisible();
    await expect(dialog.getByRole('button', { name: 'Refund', exact: true })).toBeDisabled();
    await shot(page, 'operations-desktop-refund-unavailable');
    await dialog.getByRole('button', { name: 'Cancel', exact: true }).click();
    await expect(dialog).toHaveCount(0, { timeout: 30_000 });
  });

  test('the invoice list is a bounded page that opens an invoice', async ({ page }) => {
    await open(page, '/tenants/tyrell/invoices');
    // No search box and no sortable column: the platform answers neither over invoices.
    await expect(page.getByText('What this list shows').first()).toBeVisible({ timeout: 60_000 });
    await expect(page.getByText('Showing 1–2 of 2 invoices').first()).toBeVisible();
    await expect(page.getByRole('button', { name: 'Older' })).toBeDisabled();
    await shot(page, 'operations-desktop-invoices-list');

    await page.getByRole('button', { name: 'Open' }).first().click();
    await expect(page).toHaveURL(/\/tenants\/tyrell\/invoices\/inv-tyrell-/);
    await expect(page.getByText(/^Invoice inv-tyrell-/).first()).toBeVisible({ timeout: 30_000 });
  });

  test('dunning advances what is due once, and then has nothing to do', async ({ page }) => {
    await open(page, '/tenants/hooli');
    await expect(page.getByText('billing@hooli.example').first()).toBeVisible({ timeout: 60_000 });
    await billingTab(page);
    await expect(page.getByText('What this panel does').first()).toBeVisible();

    // The seeded failure is ten days old, so the first retry of the platform's schedule is due.
    await expect(page.getByText('Yes — the platform would act on this case now').first()).toBeVisible();
    await shot(page, 'operations-desktop-dunning-due');

    await page.getByRole('button', { name: 'Process due' }).first().click();
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText(/The platform's own schedule decides/)).toBeVisible();
    await dialog.getByRole('button', { name: 'Process due', exact: true }).click();
    await expect(page.getByText(/Dunning for Hooli is now RETRYING after 2 attempts\./).first()).toBeVisible({
      timeout: 30_000,
    });

    // The retry was charged to the method the sandbox declines, so the case advanced rather than
    // resolving - and the next action is no longer due.
    await billingTab(page);
    await expect(page.getByText('No — the next action is not due yet').first()).toBeVisible();
    await expect(page.getByText(/DECLINED/).first()).toBeVisible();
    await shot(page, 'operations-desktop-dunning-advanced');

    // A second click forces nothing: the platform reports that nothing was due.
    await page.getByRole('button', { name: 'Process due' }).first().click();
    const again = page.getByRole('dialog');
    await again.getByRole('button', { name: 'Process due', exact: true }).click();
    await expect(page.getByText('Nothing was due for Hooli.').first()).toBeVisible({ timeout: 30_000 });
  });
});

test.describe('payment operations phone', () => {
  test.use({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    deviceScaleFactor: 2,
    userAgent: IOS_UA,
  });

  test('the invoice list, an invoice and its refunds read on a phone', async ({ page }) => {
    await open(page, '/tenants/tyrell/invoices');
    await expect(page.getByText('What this list shows').first()).toBeVisible({ timeout: 60_000 });
    await shot(page, 'operations-phone-invoices-list');

    await page.getByRole('button', { name: 'Open' }).first().click();
    await expect(page.getByText(/^Invoice inv-tyrell-/).first()).toBeVisible({ timeout: 30_000 });
    await expect(page.getByText('What a refund does, and does not do').first()).toBeVisible();
    await shot(page, 'operations-phone-invoice');

    await page.getByRole('button', { name: 'Refund…' }).click();
    const dialog = page.getByRole('dialog');
    await expect(dialog.getByText('What a refund does, and does not do')).toBeVisible();
    await shot(page, 'operations-phone-refund-dialog');
    await dialog.getByRole('button', { name: 'Cancel', exact: true }).click();
    await expect(dialog).toHaveCount(0, { timeout: 30_000 });
  });
});
