import { randomUUID } from 'node:crypto';
import { readFile, stat } from 'node:fs/promises';
import { hostname } from 'node:os';
import { info, type Settings, warn } from './settings.js';

export interface File {
  name: string;
  contentType: string;
  /** Read only when it is sent, so that waiting videos do not fill the memory. */
  path?: string;
  body?: Uint8Array;
}

export interface Attempt {
  number: number;
  status: 'RUNNING' | 'PASSED' | 'FAILED' | 'SKIPPED';
  stdout?: string;
  stderr?: string;
  missingAttachments?: string[];
  [field: string]: unknown;
}

export interface Result {
  testKey: string;
  attempt: Attempt;
  [field: string]: unknown;
}

/** Times that the tests of this class make shorter. */
export const DEFAULT_TIMING = {
  waitAtEnd: 60_000,
  waitAtEndWithoutServer: 3_000,
  heartbeat: 60_000,
  longestPause: 10_000,
};

const PARALLEL_REQUESTS = 6;
const MAX_WAITING_CHARACTERS = 100_000_000;

/**
 * Sends the results of one test process to the report server. It follows the same rules as RunReporter in the Java
 * client: failures go first, everything is repeated while the server cannot be reached, and nothing fails a test.
 */
export class Run {
  private readonly runs: string;
  private readonly failures: Array<() => Promise<void>> = [];
  private readonly others: Array<() => Promise<void>> = [];
  private readonly ended = new Set<string>();
  private readonly index: Promise<number | null>;
  private readonly heartbeat: NodeJS.Timeout;
  private started: number | null = null;
  private active = 0;
  private waitingCharacters = 0;
  private lost = 0;
  private alreadyKnown = 0;
  private reachable = true;
  private refused = false;
  private closing = false;
  private givingUp = false;

  constructor(private readonly settings: Settings, expectedTests: number | undefined,
    private readonly timing = DEFAULT_TIMING) {
    this.runs = `${settings.url}/api/v1/suites/${encodeURIComponent(settings.suite)}/runs`;
    this.index = this.start(JSON.stringify({
      framework: 'PLAYWRIGHT',
      // A key of our own makes it safe to repeat the request when its answer got lost.
      externalKey: settings.externalKey ?? `auto-${randomUUID()}`,
      title: settings.title,
      startedAt: new Date().toISOString(),
      hostname: hostname(),
      // With a shared run, one process knows only its own part of the tests.
      expectedTests: settings.externalKey ? undefined : expectedTests,
      meta: Object.entries(settings.meta).map(([name, value]) => ({ name, value })),
    }));
    this.heartbeat = setInterval(() => {
      if (this.started !== null) this.post(`/${this.started}/heartbeat`).catch(() => { /* the next one may get through */ });
    }, timing.heartbeat);
    this.heartbeat.unref();
  }

  report(result: Result, files: File[] = []): void {
    const running = result.attempt.status === 'RUNNING';
    const id = `${result.testKey}#${result.attempt.number}`;
    if (!running) this.ended.add(id);
    if (this.refused) {
      this.lost++;
      return;
    }
    let json = JSON.stringify(result);
    if (this.waitingCharacters + json.length > MAX_WAITING_CHARACTERS) {
      // The server has been away for long. Only the short form is kept, to protect the memory of the tests.
      json = JSON.stringify(shorten(result, files));
      files = [];
    }
    this.waitingCharacters += json.length;
    (result.attempt.status === 'FAILED' ? this.failures : this.others).push(async () => {
      // "Running" is not needed any more when the result is already known.
      if (!running || !this.ended.has(id)) await this.send(result, json, files, running);
      this.waitingCharacters -= json.length;
    });
    this.pump();
  }

  /**
   * Sends what is left and finishes the run, if that is the job of this process.
   *
   * @param complete false when the tests were interrupted. The run then stays in progress.
   */
  async close(complete: boolean): Promise<void> {
    this.closing = true;
    clearInterval(this.heartbeat);
    const start = Date.now();
    while ((this.pending() > 0 || this.started === null) && !this.refused) {
      if (Date.now() - start > (this.reachable ? this.timing.waitAtEnd : this.timing.waitAtEndWithoutServer)) break;
      await pause(20);
    }
    this.givingUp = true;

    const notSent = this.lost + this.pending();
    if (this.started === null) {
      warn(`The report server ${this.settings.url} could not be used. ${notSent} results were not sent`);
      return;
    }
    if (this.alreadyKnown > 0) {
      warn(`${this.alreadyKnown} results were already in the run and are ignored. Is the external key the same for two test runs?`);
    }
    if (notSent > 0) {
      warn(`${notSent} results could not be sent, so the run is not marked as finished`);
    } else if (complete && this.settings.finish) {
      await this.finish(this.started);
    }
  }

  private pending(): number {
    return this.active + this.failures.length + this.others.length;
  }

  private pump(): void {
    while (this.active < PARALLEL_REQUESTS && !this.givingUp) {
      const next = this.failures.shift() ?? this.others.shift();
      if (!next) return;
      this.active++;
      next().catch((e) => {
        this.lost++;
        warn(`A result could not be sent: ${e}`);
      }).finally(() => {
        this.active--;
        this.pump();
      });
    }
  }

  private async start(request: string): Promise<number | null> {
    for (let attempt = 0; !this.givingUp; attempt++) {
      try {
        const response = await this.post('', request);
        const body = await response.text();
        if (response.ok) {
          this.reachable = true;
          this.started = Number(JSON.parse(body).runIndex);
          info(`Report: ${this.settings.url}/suites/${this.settings.suite}/runs/${this.started}`);
          return this.started;
        }
        if (!isTemporary(response)) {
          this.refused = true;
          warn(`The report server refused to start a run: ${response.status} ${body.slice(0, 300)}`);
          return null;
        }
        this.reachable = false;
      } catch (e) {
        this.noteUnreachable(e);
      }
      await this.pauseBeforeRetry(attempt);
    }
    return null;
  }

  private async send(result: Result, json: string, files: File[], running: boolean): Promise<void> {
    const index = await this.index;
    if (index === null) {
      this.lost++;
      return;
    }
    for (let attempt = 0; !this.givingUp; attempt++) {
      try {
        const response = await this.post(`/${index}/results`, files.length ? await form(result, json, files) : json);
        const body = await response.text();
        if (response.ok) {
          this.reachable = true;
          if (!running && attempt === 0 && JSON.parse(body).stored === false) this.alreadyKnown++;
          return;
        }
        if (response.status === 413) {
          // The server does not say what is too large. Without the largest part, the others are worth another try.
          const sizes = await Promise.all(files.map(sizeOf));
          const largest = sizes.indexOf(Math.max(...sizes));
          const hasOutput = result.attempt.stdout !== undefined || result.attempt.stderr !== undefined;
          if (hasOutput && !(sizes[largest] > Buffer.byteLength(json))) {
            result = shorten(result, []);
          } else if (files.length) {
            result = withMissing(result, [files[largest]]);
            files = files.filter((_, i) => i !== largest);
          } else {
            this.lost++;
            warn(`A result was refused, because it is too large: ${result.testKey}`);
            return;
          }
          json = JSON.stringify(result);
          continue;
        }
        if (!isTemporary(response)) {
          this.lost++;
          warn(`A result was refused: ${response.status} ${body.slice(0, 300)}`);
          return;
        }
        this.reachable = false;
      } catch (e) {
        this.noteUnreachable(e);
      }
      await this.pauseBeforeRetry(attempt);
    }
    this.lost++;
  }

  private async finish(index: number): Promise<void> {
    for (let i = 0; i < 3; i++) {
      try {
        const response = await this.post(`/${index}/finish`);
        if (response.ok) return;
        warn(`The run could not be finished: ${response.status}`);
        if (!isTemporary(response)) return;
      } catch (e) {
        warn(`The run could not be finished: ${reason(e)}`);
      }
      await pause(500);
    }
  }

  private post(path: string, body?: string | FormData): Promise<Response> {
    const headers: Record<string, string> = {};
    // For a form, fetch sets the type itself, together with the boundary.
    if (!(body instanceof FormData)) headers['Content-Type'] = 'application/json';
    if (this.settings.apiKey) headers['X-Api-Key'] = this.settings.apiKey;
    return fetch(this.runs + path, { method: 'POST', headers, body, signal: AbortSignal.timeout(60_000) });
  }

  private noteUnreachable(e: unknown): void {
    if (this.reachable && !this.givingUp) {
      warn(`The report server ${this.settings.url} does not answer (${reason(e)}). Trying again in the background`);
    }
    this.reachable = false;
  }

  private async pauseBeforeRetry(attempt: number): Promise<void> {
    const end = Date.now() + Math.min(this.timing.longestPause, 250 * 2 ** Math.min(attempt, 10));
    // At the end there is little time left, so a long pause is cut short.
    while (Date.now() < end && !this.givingUp) {
      await pause(100);
      if (this.closing) return;
    }
  }
}

/** Files that cannot be read any more are named in the result, because the report should say what is missing. */
async function form(result: Result, json: string, files: File[]): Promise<FormData> {
  const parts: Array<[File, Uint8Array]> = [];
  const unreadable: File[] = [];
  for (const file of files) {
    try {
      parts.push([file, file.body ?? await readFile(file.path!)]);
    } catch {
      unreadable.push(file);
    }
  }
  const data = new FormData();
  data.append('result', new Blob([unreadable.length ? JSON.stringify(withMissing(result, unreadable, '')) : json],
    { type: 'application/json' }));
  for (const [file, content] of parts) {
    data.append('files', new Blob([content as BlobPart], { type: file.contentType }), file.name);
  }
  return data;
}

async function sizeOf(file: File): Promise<number> {
  return file.body?.length ?? await stat(file.path!).then((found) => found.size, () => 0);
}

function withMissing(result: Result, files: File[], why = ' (too large)'): Result {
  const missing = [...result.attempt.missingAttachments ?? [], ...files.map((file) => file.name + why)];
  return { ...result, attempt: { ...result.attempt, missingAttachments: missing } };
}

/** The result without its output and the given files. */
function shorten(result: Result, files: File[]): Result {
  const short = withMissing(result, files);
  for (const [field, name] of [['stdout', 'standard output'], ['stderr', 'standard error']] as const) {
    if (short.attempt[field] !== undefined) {
      short.attempt.missingAttachments!.push(`${name} (too large)`);
      delete short.attempt[field];
    }
  }
  return short;
}

function isTemporary(response: Response): boolean {
  return response.status >= 500 || response.status === 429;
}

/** The reason of a failed fetch is in its cause. */
function reason(e: unknown): string {
  const cause = (e as { cause?: { code?: string; message?: string } }).cause;
  return cause?.code ?? cause?.message ?? String(e);
}

function pause(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
