'use strict';
const assert = require('node:assert/strict');
const { createServer } = require('node:http');
const { test, beforeEach, afterEach } = require('node:test');
const { Run, DEFAULT_TIMING } = require('../dist/run.js');
const { loadSettings } = require('../dist/settings.js');

const STORED = { status: 200, body: '{"stored":true}' };
let server, port, requests, behaviour;

async function listen(onPort) {
  server = createServer((request, response) => {
    const chunks = [];
    request.on('data', (chunk) => chunks.push(chunk)).on('end', () => {
      const received = { path: request.url, key: request.headers['x-api-key'], body: Buffer.concat(chunks).toString('latin1') };
      requests.push(received);
      let answer = behaviour(received);
      if (answer.status === 200 && request.url.endsWith('/runs')) answer = { status: 201, body: '{"runIndex":7}' };
      response.writeHead(answer.status).end(answer.body);
    });
  });
  await new Promise((resolve) => server.listen(onPort, '127.0.0.1', resolve));
  port = server.address().port;
}

function stop() {
  server.closeAllConnections();
  return new Promise((resolve) => server.close(resolve));
}

beforeEach(async () => {
  requests = [];
  behaviour = () => STORED;
  await listen(0);
});
afterEach(() => server.listening && stop());

function start(env = {}, timing = {}) {
  const settings = loadSettings({ url: `http://127.0.0.1:${port}/`, suite: 'demo', apiKey: 'secret' }, env);
  return new Run(settings, 3, { ...DEFAULT_TIMING, ...timing });
}
const result = (testKey, status, more = {}) => ({ testKey, attempt: { number: 1, status, ...more } });
const results = () => requests.filter((r) => r.path.endsWith('/results'));
const finished = () => requests.some((r) => r.path === '/api/v1/suites/demo/runs/7/finish');
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

test('sends the run, the results with their files, and the end', async () => {
  const run = start();
  run.report(result('a', 'FAILED'), [{ name: 'żółw.png', contentType: 'image/png', body: Buffer.from('PICTURE') }]);
  await run.close(true);

  assert.equal(JSON.parse(requests[0].body).expectedTests, 3);
  assert.ok(requests.every((r) => r.key === 'secret'));
  assert.match(results()[0].body, /PICTURE/);
  assert.match(results()[0].body, /"testKey":"a"/);
  assert.ok(finished());
});

test('a file that is gone is named in the result', async () => {
  const run = start();
  run.report(result('a', 'FAILED'), [{ name: 'gone.png', contentType: 'image/png', path: '/no/such/gone.png' }]);
  await run.close(true);

  assert.match(results()[0].body, /"missingAttachments":\["gone.png"]/);
  assert.ok(finished());
});

test('failures go first', async () => {
  const run = start();
  for (let i = 0; i < 20; i++) run.report(result(`p${i}`, 'PASSED'));
  run.report(result('f', 'FAILED'));
  await run.close(true);

  const position = results().findIndex((r) => r.body.includes('"f"'));
  assert.ok(position <= 6, `position ${position}`);
  assert.equal(results().length, 21);
});

test('"running" is not sent when the result is already known', async () => {
  const run = start();
  run.report(result('a', 'RUNNING'));
  run.report(result('a', 'PASSED'));
  await run.close(true);

  // The first one may have left before the second was known, but never after it.
  assert.match(results().at(-1).body, /PASSED/);
});

test('results are sent when the server comes back', async () => {
  const old = port;
  await stop();
  const run = start({}, { longestPause: 300 });
  run.report(result('a', 'FAILED'));
  await pause(400);
  await listen(old);
  await run.close(true);

  assert.equal(results().length, 1);
  assert.ok(finished());
});

test('a temporary error is repeated', async () => {
  behaviour = (r) => (r.path.endsWith('/results') && results().length < 3 ? { status: 503 } : STORED);
  const run = start();
  run.report(result('a', 'FAILED'));
  await run.close(true);

  assert.equal(results().length, 3);
  assert.ok(finished());
});

test('a missing server delays the end only a little', async () => {
  await stop();
  const run = start();
  for (let i = 0; i < 100; i++) run.report(result(`t${i}`, 'FAILED'));
  const begin = Date.now();
  await run.close(true);

  assert.ok(Date.now() - begin < 4500);
});

test('a wrong key is reported once', async () => {
  behaviour = () => ({ status: 401, body: '{}' });
  const run = start();
  run.report(result('a', 'FAILED'));
  await run.close(true);

  assert.equal(requests.length, 1);
});

test('the run is not finished when a result is lost', async () => {
  behaviour = (r) => (r.path.endsWith('/results') ? { status: 400, body: '{}' } : STORED);
  const run = start();
  run.report(result('a', 'FAILED'));
  await run.close(true);

  assert.ok(!finished());
});

test('a too large video is left out, but the screenshot is kept', async () => {
  behaviour = (r) => (r.body.includes('VIDEO') ? { status: 413 } : STORED);
  const run = start();
  run.report(result('a', 'FAILED', { stdout: 'output' }), [
    { name: 'video.webm', contentType: 'video/webm', body: Buffer.from('VIDEO'.repeat(1000)) },
    { name: 'a.png', contentType: 'image/png', body: Buffer.from('PICTURE') }]);
  await run.close(true);

  assert.equal(results().length, 2);
  assert.match(results()[1].body, /PICTURE/);
  assert.match(results()[1].body, /"stdout":"output"/);
  assert.match(results()[1].body, /video.webm \(too large\)/);
  assert.ok(finished());
});

test('a too large output is left out, but the screenshot is kept', async () => {
  behaviour = (r) => (r.body.includes('LONG') ? { status: 413 } : STORED);
  const run = start();
  run.report(result('a', 'FAILED', { stdout: 'LONG' }), [
    { name: 'a.png', contentType: 'image/png', body: Buffer.from('PICTURE') }]);
  await run.close(true);

  assert.match(results().at(-1).body, /PICTURE/);
  assert.match(results().at(-1).body, /standard output \(too large\)/);
  assert.ok(finished());
});

test('a result that stays too large is given up', async () => {
  behaviour = (r) => (r.path.endsWith('/results') ? { status: 413, body: '{}' } : STORED);
  const run = start();
  run.report(result('a', 'FAILED', { stdout: 'LONG' }));
  await run.close(true);

  assert.equal(results().length, 2);
  assert.ok(!finished());
});

test('finishing depends on the settings', async () => {
  const finishes = async (env, complete) => {
    requests = [];
    await start(env).close(complete);
    return finished();
  };
  assert.equal(await finishes({}, true), true);
  assert.equal(await finishes({}, false), false, 'interrupted');
  assert.equal(await finishes({ REPORT_EXTERNAL_KEY: 'build-7' }, true), false, 'shared run');
  assert.equal(await finishes({ REPORT_EXTERNAL_KEY: 'build-7', REPORT_FINISH: 'true' }, true), true);
  assert.equal(await finishes({ REPORT_FINISH: 'false' }, true), false);
});

test('heartbeats are sent while the tests run', async () => {
  const run = start({}, { heartbeat: 50 });
  await pause(300);
  await run.close(true);

  assert.ok(requests.some((r) => r.path.endsWith('/runs/7/heartbeat')));
});

test('variables win over options', () => {
  const settings = loadSettings({ url: 'http://option', suite: 'option', meta: { A: 'b' } },
    { REPORT_SUITE: 'variable', REPORT_META: 'Branch=main;Browser=Chrome 129' });
  assert.equal(settings.url, 'http://option');
  assert.equal(settings.suite, 'variable');
  assert.deepEqual(settings.meta, { Branch: 'main', Browser: 'Chrome 129' });
  assert.equal(loadSettings({ suite: 'x' }, {}), null);
  assert.equal(loadSettings({ url: 'http://x' }, {}), null);
});
