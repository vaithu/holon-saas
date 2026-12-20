import { expect, test } from '@playwright/test';

/**
 * The application shell on iOS, Android and desktop. Screenshots go to target/harness-shots; the
 * assertion is the layout guarantee every screen owes: no horizontal scroll.
 */

const IOS_UA =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1';
const ANDROID_UA =
  'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';
const OUT = 'target/harness-shots';

async function noOverflow(page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
}

for (const platform of [
  { name: 'ios', userAgent: IOS_UA },
  { name: 'android', userAgent: ANDROID_UA },
] as const) {
  for (const width of [320, 375, 390]) {
    test.describe(`shell ${platform.name} ${width}`, () => {
      test.use({
        viewport: { width, height: 844 },
        isMobile: true,
        hasTouch: true,
        deviceScaleFactor: 2,
        userAgent: platform.userAgent,
      });

      test('renders the routed view', async ({ page }) => {
        await page.goto('/', { waitUntil: 'domcontentloaded' });
        await expect(page.getByRole('heading', { name: 'Tenant console' })).toBeVisible({ timeout: 60_000 });
        await page.waitForTimeout(600);
        await noOverflow(page);
        await page.screenshot({ path: `${OUT}/${platform.name}-${width}-shell.png` });
      });
    });
  }
}

test.describe('shell desktop', () => {
  test.use({ viewport: { width: 1440, height: 900 } });

  test('renders the routed view', async ({ page }) => {
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await expect(page.getByRole('heading', { name: 'Tenant console' })).toBeVisible({ timeout: 60_000 });
    await page.waitForTimeout(600);
    await noOverflow(page);
    await page.screenshot({ path: `${OUT}/desktop-shell.png` });
  });
});
