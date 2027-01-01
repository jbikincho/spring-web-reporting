import { expect, test } from '@playwright/test';

// 5 tests in each browser: 3 passed (1 on retry), 1 failed, 1 skipped.
test.describe('Cart', () => {
  test('adds an item', { tag: '@smoke', annotation: { type: 'issue', description: 'SHOP-1' } }, async ({ page }) => {
    console.log('Adding an item');
    console.error('\u001b[33mA warning\u001b[39m');
    await test.step('open the shop', () => page.setContent('<h1>Shop</h1>'));
    await expect(page.locator('h1')).toHaveText('Shop');
  });

  test('works on the second try', async ({ page }, testInfo) => {
    await page.setContent('<h1>Shop</h1>');
    expect(testInfo.retry).toBe(1);
  });

  test('shows the total', async ({ page }) => {
    await page.setContent('<h1>157</h1>');
    await expect(page.locator('h1')).toHaveText('118', { timeout: 300 });
  });

  test('accepts vouchers', async () => {
    test.fail(true, 'Known bug SHOP-2');
    expect(1).toBe(2);
  });

  test('ships abroad', async () => {
    test.skip(true, 'Not in staging');
  });
});
