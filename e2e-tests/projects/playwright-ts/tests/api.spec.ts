import { writeFileSync } from 'node:fs';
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

if (process.env.LARGE_FILES) {
  test('has large files', async ({}, testInfo) => {
    const mb = 1024 * 1024;
    for (const [name, size] of [['allowed.bin', 50 * mb], ['too-large.bin', 90 * mb], ['small.txt', 5]] as const) {
      const path = testInfo.outputPath(name);
      writeFileSync(path, Buffer.alloc(size, 'a'));
      // Attached without a copy, so the name stays.
      testInfo.attachments.push({ name, path, contentType: name.endsWith('.txt') ? 'text/plain' : 'application/octet-stream' });
    }
  });
}
