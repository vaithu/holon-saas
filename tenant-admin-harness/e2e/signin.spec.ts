import { expect, test } from '@playwright/test';

/**
 * The console's own operator sign-in, driven against the harness started with
 * holon.tenant.console.sign-in-enabled=true. Skipped otherwise: with the sign-in off the harness is
 * open, and these tests would prove nothing.
 */

const ENABLED = process.env.HARNESS_SIGNIN === '1';
const OUT = 'target/harness-shots';

const OPERATOR = 'operator@holon.test';
const OPERATOR_PASSWORD = 'operator-secret';
const MEMBER = 'member@holon.test';
const MEMBER_PASSWORD = 'member-secret';

async function open(page, path) {
  await page.addInitScript(() => {
    const remove = () => document.querySelectorAll('vaadin-dev-tools').forEach((element) => element.remove());
    new MutationObserver(remove).observe(document, { childList: true, subtree: true });
    remove();
  });
  await page.goto(path, { waitUntil: 'domcontentloaded' });
}

async function submit(page, email, password) {
  // Exact labels: the password field also carries a "Show password" reveal button, which a
  // substring match on "Password" would pick up as well.
  const emailField = page.getByLabel('Email', { exact: true });
  const passwordField = page.getByLabel('Password', { exact: true });
  await emailField.fill(email);
  await passwordField.fill(password);
  // A Vaadin field commits its value on change, so the focus has to leave it before the button reads it.
  await passwordField.press('Tab');
  await page.getByRole('button', { name: 'Sign in' }).click();
}

test.describe('operator sign-in', () => {
  test.skip(!ENABLED, 'needs the harness started with holon.tenant.console.sign-in-enabled=true');
  test.use({ viewport: { width: 1440, height: 900 } });

  test('an anonymous caller is sent to the sign-in page, and a wrong password stays there', async ({ page }) => {
    await open(page, '/tenants');

    await expect(page).toHaveURL(/\/login/);
    // The first navigation after a dev-loop restart pays for the frontend bootstrap, so this waits
    // longer than the default rather than racing it.
    await expect(page.getByRole('heading', { name: 'Operator sign-in' })).toBeVisible({ timeout: 30_000 });
    // Nothing of the console is rendered to a caller who has not signed in.
    await expect(page.getByText('Acme Corporation')).toHaveCount(0);
    await page.waitForTimeout(600);
    await page.screenshot({ path: `${OUT}/signin-page.png` });

    await submit(page, OPERATOR, 'not-the-password');

    await expect(page.getByText('Invalid operator email or password')).toBeVisible();
    await expect(page).toHaveURL(/\/login/);
    await expect(page.getByText('Acme Corporation')).toHaveCount(0);
  });

  test('an operator signs in and reaches the console', async ({ page }) => {
    await open(page, '/tenants');
    await submit(page, OPERATOR, OPERATOR_PASSWORD);

    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 30_000 });
    await expect(page).toHaveURL(/\/tenants/);
    await page.waitForTimeout(600);
    await page.screenshot({ path: `${OUT}/signin-operator-console.png` });
  });

  test('signing out ends the session', async ({ page }) => {
    await open(page, '/tenants');
    await submit(page, OPERATOR, OPERATOR_PASSWORD);
    await expect(page.getByText('Acme Corporation').first()).toBeVisible({ timeout: 30_000 });

    await page.goto('/sign-out', { waitUntil: 'domcontentloaded' });
    await expect(page).toHaveURL(/\/login/);

    // The session is gone, so the console asks again rather than serving the previous operator.
    await open(page, '/tenants');
    await expect(page).toHaveURL(/\/login/);
  });

  test('a caller who may sign in but may not administer tenants is refused', async ({ page }) => {
    await open(page, '/tenants');
    await submit(page, MEMBER, MEMBER_PASSWORD);

    // Authentication is not authorization: the console answers with its no-access state.
    await expect(page.getByText('The tenant console needs the tenants:READ permission.').first())
      .toBeVisible({ timeout: 30_000 });
    await expect(page.getByText('Acme Corporation')).toHaveCount(0);
    await page.waitForTimeout(600);
    await page.screenshot({ path: `${OUT}/signin-member-refused.png` });
  });
});
