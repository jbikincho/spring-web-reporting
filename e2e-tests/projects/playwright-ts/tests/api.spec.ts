import { test } from '@playwright/test';

// Without a browser. 1 failed, 1 skipped, because its setup fails.
test.describe('Orders', () => {
  test.beforeAll(() => {
    throw new TypeError('No database');
  });

  test('can be created', async () => {});

  test('can be deleted', async () => {});
});

test('waits', async () => {
  test.skip(!process.env.WAIT, 'Only for the interrupted run');
  test.setTimeout(0);
  await new Promise(() => setTimeout(() => {}, 600_000));
});
