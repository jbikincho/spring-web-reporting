/** Options of the reporter in playwright.config.ts. Each one can also be set with an environment variable, which wins. */
export interface ReportOptions {
  /** REPORT_URL: address of the server. Without it, nothing is reported. */
  url?: string;
  /** REPORT_SUITE: suite name with letters, digits, ".", "_" and "-". */
  suite?: string;
  /** REPORT_API_KEY: better set as a variable than written in a file. */
  apiKey?: string;
  /** REPORT_TITLE: title of the run. */
  title?: string;
  /** REPORT_META, for example "Branch=main;Browser=Chrome 129": details shown in the report. */
  meta?: Record<string, string>;
  /** REPORT_EXTERNAL_KEY: shared by all shards of one run, such as the CI build number. */
  externalKey?: string;
  /** REPORT_FINISH: whether this process finishes the run. Default: yes without externalKey, no with it. */
  finish?: boolean;
}

export interface Settings extends ReportOptions {
  url: string;
  suite: string;
  meta: Record<string, string>;
  finish: boolean;
}

export function loadSettings(options: ReportOptions, env: NodeJS.ProcessEnv): Settings | null {
  const value = (name: string, option?: string) => env[name]?.trim() || option?.trim() || undefined;
  const url = value('REPORT_URL', options.url);
  if (!url) return null;
  const suite = value('REPORT_SUITE', options.suite);
  if (!suite) {
    warn('Results are not reported, because REPORT_SUITE (or the option "suite") is not set');
    return null;
  }
  const externalKey = value('REPORT_EXTERNAL_KEY', options.externalKey);
  const finish = value('REPORT_FINISH', options.finish?.toString());
  return {
    url: url.replace(/\/+$/, ''),
    suite,
    apiKey: value('REPORT_API_KEY', options.apiKey),
    title: value('REPORT_TITLE', options.title),
    meta: env.REPORT_META ? parseMeta(env.REPORT_META) : options.meta ?? {},
    externalKey,
    // With a shared key other shards may still be running, so nobody finishes the run without being told to.
    finish: finish === undefined ? !externalKey : finish.toLowerCase() === 'true',
  };
}

function parseMeta(text: string): Record<string, string> {
  const pairs = text.split(';').map((pair) => [pair, pair.indexOf('=')] as const).filter(([, equals]) => equals > 0);
  return Object.fromEntries(pairs.map(([pair, equals]) => [pair.slice(0, equals).trim(), pair.slice(equals + 1).trim()]));
}

export function info(text: string): void {
  process.stderr.write(`[test-report] ${text}\n`);
}

export function warn(text: string): void {
  info(`WARNING ${text}`);
}
