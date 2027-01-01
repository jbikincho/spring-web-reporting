import type { FullConfig, FullResult, Reporter, Suite, TestCase, TestError, TestResult } from '@playwright/test/reporter';
import { finished, globalError, notRun, running } from './convert.js';
import { Run } from './run.js';
import { loadSettings, type ReportOptions, type Settings, warn } from './settings.js';

export type { ReportOptions };

/** Sends the results to the test report server while the tests run. It does nothing unless the address of the server is set. */
export default class ReportServerReporter implements Reporter {
  private readonly settings: Settings | null;
  private config?: FullConfig;
  private suite?: Suite;
  private run?: Run;
  private errors = 0;

  constructor(options: ReportOptions = {}) {
    // "--list" announces a run like any other, but executes nothing.
    this.settings = process.argv.includes('--list') ? null : loadSettings(options, process.env);
  }

  /** Lets Playwright keep its normal output in the terminal. */
  printsToStdio(): boolean {
    return false;
  }

  onBegin(config: FullConfig, suite: Suite): void {
    this.config = config;
    this.suite = suite;
  }

  onTestBegin(test: TestCase, result: TestResult): void {
    this.safely(() => this.started().report(running(this.config!, test, result)));
  }

  onTestEnd(test: TestCase, result: TestResult): void {
    this.safely(() => {
      const converted = finished(this.config!, test, result);
      this.started().report(converted.result, converted.files);
    });
  }

  onError(error: TestError): void {
    this.safely(() => this.started().report(globalError(error, ++this.errors)));
  }

  async onEnd(result: FullResult): Promise<void> {
    if (!this.run) return;
    const complete = result.status !== 'interrupted';
    if (complete) {
      this.safely(() => this.suite?.allTests().filter((test) => test.results.length === 0)
        .forEach((test) => this.run!.report(notRun(this.config!, test))));
    }
    await this.run.close(complete);
  }

  /** The run starts with its first event, so that a command which executes nothing leaves no empty run behind. */
  private started(): Run {
    this.run ??= new Run(this.settings!, this.suite?.allTests().length);
    return this.run;
  }

  /** A mistake in this reporter must never disturb the tests. */
  private safely(action: () => void): void {
    if (!this.settings) return;
    try {
      action();
    } catch (e) {
      warn(`A result could not be reported: ${e}`);
    }
  }
}
