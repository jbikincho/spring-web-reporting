import { basename } from 'node:path';
import { stripVTControlCharacters } from 'node:util';
import type { FullConfig, TestCase, TestError, TestResult, TestStep } from '@playwright/test/reporter';
import type { Attempt, File, Result } from './run.js';

const MAX_STEPS = 200;

/** The description of a test, which is sent with every attempt. */
function describe(config: FullConfig, test: TestCase, result?: TestResult) {
  // For example ["", "chromium", "cart.spec.ts", "Cart", "adds an item"]
  const [, project, file, ...titles] = test.titlePath();
  const name = titles.join(' › ') + (test.repeatEachIndex ? ` #${test.repeatEachIndex + 1}` : '');
  const extra = test.annotations.map((a) => ({ name: a.type, value: a.description ?? 'yes' }));
  const add = (label: string, value: string | undefined) => { if (value) extra.push({ name: label, value }); };
  add('Location', `${file}:${test.location.line}`);
  if (test.expectedStatus === 'failed') add('Expected status', 'failed');
  if (result) {
    if (result.workerIndex >= 0) add('Worker', String(result.workerIndex));
    add('Steps', stepsOf(result.steps));
  }
  return {
    testKey: `${project ? `[${project}] ` : ''}${file} › ${name}`,
    container: project ? `${project} / ${file}` : file,
    className: file,
    methodName: test.title,
    displayName: config.projects.length > 1 ? `${name} - ${project}` : name,
    tags: test.tags ?? [],
    extra,
  };
}

export function running(config: FullConfig, test: TestCase, result: TestResult): Result {
  return {
    ...describe(config, test),
    attempt: { number: result.retry + 1, status: 'RUNNING', startedAt: result.startTime.toISOString() },
  };
}

export function finished(config: FullConfig, test: TestCase, result: TestResult): { result: Result; files: File[] } {
  const attempt: Attempt = {
    number: result.retry + 1,
    status: statusOf(test, result),
    sourceStatus: result.status,
    startedAt: result.startTime.toISOString(),
    finishedAt: new Date(result.startTime.getTime() + Math.max(0, result.duration)).toISOString(),
    durationMs: Math.max(0, Math.round(result.duration)),
    stdout: textOf(result.stdout),
    stderr: textOf(result.stderr),
  };
  if (attempt.status === 'SKIPPED') {
    attempt.skip = { reason: skipReasonOf(test, result) };
  } else if (result.errors.length > 0) {
    attempt.failure = failureOf(result.errors);
  } else if (attempt.status === 'FAILED') {
    attempt.failure = {
      kind: 'ASSERTION',
      message: result.status === 'passed' ? 'The test passed, but it is marked with test.fail()' : `The test ended as "${result.status}"`,
    };
  }
  const files = result.attachments.filter((a) => a.path || a.body).map((a) => ({
    name: a.path ? basename(a.path) : a.name,
    contentType: a.contentType,
    path: a.path,
    body: a.body,
  }));
  return { result: { ...describe(config, test, result), attempt }, files };
}

/** A test that never started, for example because the run was stopped after too many failures. */
export function notRun(config: FullConfig, test: TestCase): Result {
  return { ...describe(config, test), attempt: { number: 1, status: 'SKIPPED', skip: { reason: 'The run ended before this test started' } } };
}

/** An error outside of all tests, such as a failed global setup. Without it, the run would look empty. */
export function globalError(error: TestError, number: number): Result {
  const now = new Date().toISOString();
  return {
    testKey: `Errors outside of tests #${number}`,
    className: 'Errors outside of tests',
    displayName: firstLine(clean(error.message ?? error.value ?? 'Unknown error')),
    configMethod: true,
    attempt: { number: 1, status: 'FAILED', startedAt: now, finishedAt: now, failure: failureOf([error]) },
  };
}

function statusOf(test: TestCase, result: TestResult): Attempt['status'] {
  if (result.status === 'skipped' || result.status === 'interrupted') return 'SKIPPED';
  return result.status === test.expectedStatus ? 'PASSED' : 'FAILED';
}

function skipReasonOf(test: TestCase, result: TestResult): string | undefined {
  if (result.status === 'interrupted') return 'The test was interrupted, because the run was stopped';
  const mark = test.annotations.find((a) => a.type === 'skip' || a.type === 'fixme');
  if (mark) return mark.description ?? (mark.type === 'fixme' ? 'Marked with test.fixme()' : undefined);
  return 'Did not run, because a test or hook before it failed';
}

function failureOf(errors: TestError[]) {
  const message = clean(errors[0].message ?? errors[0].value ?? '');
  return {
    kind: errors.some((e) => /\bexpect(\.\w+)*\(/.test(clean(e.message ?? ''))) ? 'ASSERTION' : 'ERROR',
    // Plain "Error" says nothing, and nearly every message starts with it.
    type: /^(\w+(?:Error|Exception))\b/.exec(message)?.[1],
    message: (errors.length > 1 ? `${errors.length} errors. The first one:\n` : '') + message,
    stackTrace: errors.map((e) => clean([e.stack ?? e.message ?? e.value, e.snippet].filter(Boolean).join('\n\n'))).join('\n\n'),
  };
}

function stepsOf(steps: TestStep[]): string {
  const lines: string[] = [];
  const visit = (list: TestStep[], indent: string) => list.forEach((step) => {
    lines.push(`${indent}${firstLine(clean(step.title))} (${Math.max(0, step.duration)} ms)${step.error ? ' - failed' : ''}`);
    visit(step.steps, `${indent}  `);
  });
  visit(steps, '');
  return lines.length > MAX_STEPS ? [...lines.slice(0, MAX_STEPS), `... and ${lines.length - MAX_STEPS} more`].join('\n') : lines.join('\n');
}

function textOf(chunks: Array<string | Buffer>): string | undefined {
  return chunks.length ? clean(chunks.map((chunk) => chunk.toString()).join('')) : undefined;
}

/** Removes the colours meant for a terminal. */
function clean(text: string): string {
  return stripVTControlCharacters(text);
}

function firstLine(text: string): string {
  return text.split('\n', 1)[0];
}
