# Test report server: design and development plan

Status: all 8 steps of the development plan are implemented (1 January 2027).

The tool stores the results of test runs in MongoDB and serves a web report for any past or current run. It accepts results from JUnit 5/6, TestNG and Playwright. The look of the report follows [report-js](https://github.com/jbikincho/report-js), which generates a one-off HTML file from JUnit XML. This tool adds history, search and real-time monitoring of runs in progress.

## 1. Main decisions

| Topic | Decision | Reason |
|---|---|---|
| Shape | One Spring Boot application (REST API and web pages) plus MongoDB | One thing to deploy. Ingestion and pages share the same model. |
| Web pages | Thymeleaf, reusing the CSS and browser script from report-js | The reference is already server-rendered HTML with a small script. A separate JavaScript application would add a build and bring no required feature. |
| Getting results in | Live listeners during the run come first. Import of report files after the run follows. | Results must be visible in real time. Import covers projects that cannot add a listener. |
| Live page updates | The page asks the server for changes every 2 seconds | Simple, works through any proxy, and recovers by itself after a lost connection |
| Retention | Runs are kept for one year | Older runs are deleted automatically |
| Screenshots and large logs | MongoDB GridFS | Everything stays in the database, as required. A MongoDB document is limited to 16 MB, so files and very long logs cannot sit inside the result document. |
| Run index | A number per suite: 1, 2, 3, ... | Easy to read and to put in a link: `/suites/checkout-ui/runs/42`. |
| Retries | One document per test, with a list of attempts | The report shows one row per test, and earlier failures are kept. |

### Versions

| Component | Version | Note |
|---|---|---|
| Java (server) | 25 LTS | Already installed on the development machine |
| Java (client libraries) | Compiled for 11 | They run inside other teams' test projects, which may use older Java |
| Spring Boot | 4.2.1 | Manages Spring Data, the MongoDB driver, Thymeleaf and Testcontainers versions |
| MongoDB Community | 8.0, pinned | The Spring Data MongoDB documentation lists server 6.x to 8.x as tested. MongoDB 9.0 exists, but should wait until it is listed. |

## 2. What the words mean

"Suite" has a different meaning in each framework, so the design fixes it:

- **Suite**: a name chosen by the team for a set of tests that is run repeatedly, such as `checkout-ui`. It is *not* the `<testsuite>` element in JUnit XML, which is one test class.
- **Run**: one execution of a suite, identified by suite name and run index, with a start date and time.
- **Test result**: one test in one run, including each parameter set as a separate test.
- **Attempt**: one execution of that test. There is more than one only when the test was retried.

Suite names allow letters, digits, `.`, `_` and `-`, up to 100 characters, because they appear in links. A run can also have a free-text title.

## 3. Architecture

```mermaid
flowchart LR
  subgraph Test projects
    J[JUnit listener]
    T[TestNG listener]
    P[Playwright reporter]
    F[Report files and screenshots<br/>uploaded by curl or CI]
  end
  subgraph Spring Boot application
    I[Ingestion API]
    M[Importers<br/>JUnit XML, TestNG XML, Playwright JSON]
    S[Run service]
    W[Web pages<br/>Thymeleaf]
    Q[Query API]
  end
  DB[(MongoDB<br/>documents and GridFS)]
  B[Browser]

  J --> I
  T --> I
  P --> I
  F --> M
  I --> S
  M --> S
  S --> DB
  DB --> W
  DB --> Q
  W --> B
```

Both ways in end at the same run service, so the stored data and the report look the same whatever the source.

### Project layout

```text
spring-web-reporting/
  report-server/       Spring Boot application
    ingest/            live API: start run, add result, finish run
    importer/          one parser per report format, screenshot matching
    run/               run service, documents, repositories, GridFS storage
    web/               pages, Thymeleaf templates, CSS, script
    query/             read API
  report-client/       HTTP client for Java: queue, retries, run start and finish. Has no dependencies.
  report-junit/        JUnit Platform listener and screenshot helper
  report-testng/       TestNG listener
  report-playwright/   npm package with a Playwright Test reporter
  e2e-tests/           real test projects that report to the packaged server
  simulator/           plays an example run through the API
  docker-compose.yml   application and MongoDB
```

## 4. Data model

### `suites`

| Field | Meaning |
|---|---|
| `_id` | Suite name |
| `lastRunIndex` | Counter used to number runs |
| `createdAt` | First use |

A new run takes its index with an atomic `findOneAndUpdate` and `$inc`, so two runs starting together never get the same number. Numbers are not reused, and a gap is possible if a start request fails halfway, or if two processes start the same shared run at the same moment.

### `runs`

```json
{
  "_id": "ObjectId",
  "suiteName": "checkout-ui",
  "runIndex": 42,
  "title": "Nightly UI tests",
  "externalKey": "gitlab-1432",
  "framework": "JUNIT",
  "finished": false,
  "outcome": null,
  "startedAt": "2026-10-07T19:02:11.000Z",
  "finishedAt": null,
  "lastActivityAt": "2026-10-07T19:03:41.000Z",
  "durationMs": null,
  "hostname": "ci-runner-07",
  "expectedTests": 20,
  "meta": [{ "name": "Branch", "value": "main" }],
  "totals": { "total": 9, "running": 0, "passed": 6, "failed": 2, "errors": 0, "skipped": 1, "flaky": 1, "configFailed": 0 },
  "rawReports": [{ "name": "TEST-com.northwind.ui.CheckoutTest.xml", "fileId": "ObjectId", "sha256": "9f2c..." }],
  "warnings": []
}
```

- `rawReports` and `warnings` are filled only by the import.
- `externalKey` is optional, normally the CI build number. Starting a run twice with the same key returns the same run. This lets parallel test processes report into one run.
- `finished` is the flag for the whole run. It is `false` from the start and becomes `true` only when the run ends.
- `expectedTests` is the planned number of tests, when the framework knows it. It is used to show progress.
- `configFailed` counts failed configuration methods, which are not part of `total`.
- `errors` is the part of `failed` caused by an unexpected exception instead of an assertion.
- Properties are stored as name/value lists because names such as `java.version` contain dots, which are awkward to query as MongoDB field names.

### `test_results`

```json
{
  "_id": "ObjectId",
  "runId": "ObjectId",
  "testKey": "com.northwind.ui.CheckoutTest#payWithExpiredCard()",
  "container": "com.northwind.ui.CheckoutTest",
  "className": "com.northwind.ui.CheckoutTest",
  "methodName": "payWithExpiredCard",
  "displayName": "payWithExpiredCard",
  "signature": null,
  "description": null,
  "parameters": [],
  "tags": ["payments"],
  "dependsOnMethods": [],
  "dependsOnGroups": [],
  "dataProvider": null,
  "configMethod": false,
  "status": "FAILED",
  "flaky": false,
  "startedAt": "2026-10-07T19:04:05.000Z",
  "durationMs": 7455,
  "updatedAt": "2026-10-07T19:04:12.600Z",
  "attempts": [
    {
      "number": 1,
      "status": "FAILED",
      "sourceStatus": "failure",
      "startedAt": "...", "finishedAt": "...", "durationMs": 7455,
      "failure": {
        "kind": "ASSERTION",
        "type": "org.opentest4j.AssertionFailedError",
        "message": "LogRef",
        "stackTrace": "LogRef"
      },
      "skip": null,
      "stdout": "LogRef", "stderr": "LogRef",
      "attachments": [
        { "name": "payWithExpiredCard.png", "contentType": "image/png", "size": 35529, "fileId": "ObjectId" }
      ],
      "missingAttachments": []
    }
  ],
  "extra": []
}
```

- Test `status` is `RUNNING`, `PASSED`, `FAILED` or `SKIPPED`, taken from the last attempt. `flaky` means it passed after at least one failed attempt.
- `failure.kind` is `ASSERTION` or `ERROR`.
- **`LogRef`** is used for every long text: `{ text, sizeBytes, fileId }`. Up to 64 KB, the whole text is in `text`. Above that, `text` holds the first 64 KB and the complete text is in GridFS. Nothing received is cut, and the page links to the full log. From the 11th attempt of a test, the limit is 1 KB instead of 64 KB, so that up to 100 attempts fit in one document.

### `run_containers`

Class-level data of imported runs: one document per XML `<testsuite>`, TestNG `<test>` or Playwright report, with `runId`, `name`, `startedAt`, `durationMs`, `properties`, `stdout`, `stderr` and `extra`. It is a separate collection, because Maven writes about 60 properties for every class, and a run with many classes could exceed the 16 MB of a document.

### GridFS bucket `files`

Screenshots, long logs and the original report files. Each file carries `runId` in its metadata, so deleting a run also deletes its files.

### Indexes

| Collection | Index | Used for |
|---|---|---|
| `runs` | `suiteName, runIndex` descending, unique | Find by suite name and run index |
| `runs` | `suiteName, startedAt` descending | Runs of a suite in a time frame |
| `runs` | `suiteName, externalKey` unique, only where the key exists | Starting the same run twice |
| `runs` | `startedAt` | Deleting runs older than one year |
| `test_results` | `runId, testKey` unique | Results of a run, safe repeated sending |
| `test_results` | `runId, updatedAt` | Changes since the last page update |
| `run_containers` | `runId` | Class-level data of a run |
| `files.files` | `metadata.runId` | Deleting the files of a run |

## 5. Replicating the framework fields

Every field the frameworks write is kept, in three layers:

1. Known fields are stored in the typed fields below.
2. Unknown attributes, such as ones added by a newer version, go to `extra`.
3. Imported report files are stored unchanged in GridFS, so they can be read again if a parser improves.

| Stored field | JUnit XML (Surefire, Gradle) | TestNG `testng-results.xml` | Playwright JSON |
|---|---|---|---|
| `container` | `testsuite@name` | `suite@name`, `test@name` | `suite.file`, `projectName` |
| `containers[].startedAt`, `durationMs` | `testsuite@timestamp`, `@time` | `started-at`, `duration-ms` | `stats.startTime`, `stats.duration` (whole run) |
| `containers[].properties` | `properties/property` | not present | `config.metadata` |
| `className` | `testcase@classname` | `class@name` | `spec.file` |
| `methodName`, `displayName` | `testcase@name` | `test-method@name`, `@test-instance-name` | Joined `title` path |
| `signature`, `description` | not present | `@signature`, `@description` | not present |
| `parameters` | Part of the name | `params/param/value`, `@is-null` | not present |
| `tags` | `testcase@group` | `@groups` and `groups/group` | `spec.tags` |
| `dependsOnMethods`, `dependsOnGroups`, `dataProvider` | not present | `@depends-on-methods`, `@depends-on-groups`, `@data-provider` | not present |
| `configMethod` | not present | `@is-config` | not present |
| `attempts[].startedAt`, `finishedAt`, `durationMs` | `testcase@timestamp`, `@time` | `@started-at`, `@finished-at`, `@duration-ms` | `result.startTime`, `duration` |
| `failure.type`, `message`, `stackTrace` | `failure` or `error`: `@type`, `@message`, text | `exception@class`, `message`, `full-stacktrace` | `result.errors[]` |
| `skip` | `skipped@message`, text | `exception` on a skipped method | `annotations` |
| Earlier attempts | `flakyFailure`, `flakyError`, `rerunFailure`, `rerunError` | `@retried` | `results[]`, `retry` |
| `stdout`, `stderr` | `system-out`, `system-err` | `reporter-output/line` (as `stdout`) | `result.stdout`, `stderr` |
| `attachments` | Found by the screenshot rules in section 7 | Same rules | `result.attachments[]` |
| `extra` | `testcase/properties`, anything unknown | `custom-attributes`, `attributes` | `annotations`, `expectedStatus`, `workerIndex`, `steps` |

Status mapping:

| Stored status | JUnit XML | TestNG | Playwright |
|---|---|---|---|
| `PASSED` | No failure, error or skipped element | `PASS`, `SUCCESS_PERCENTAGE_FAILURE` | `expected`, `flaky` |
| `FAILED` | `failure` or `error` | `FAIL`, and a `SKIP` marked `retried` as an earlier attempt | `unexpected` |
| `SKIPPED` | `skipped` | `SKIP` | `skipped` |

The framework's original value is always kept in `sourceStatus`. TestNG configuration methods such as `@BeforeMethod` are stored but not counted as tests. They are shown in the report only when they fail.

**Time zones.** All times are stored in UTC. Surefire timestamps can come without a zone (the report-js examples do), so the import accepts a `timezone` parameter. Without it, the server's configured zone is used.

## 6. Run status

| `finished` | Shown in the report | Meaning |
|---|---|---|
| `false` | **In progress** | The run has started and accepts results |
| `true` | **Finished** | The whole run has ended. New results are refused with `409`. |

The flag is set by the finish call, which the listener sends after the last test. It never changes back to `false`.

`outcome` is separate and set when the run finishes: `FAILED` if any test or configuration method failed or a test never reported its end, `EMPTY` if there are no tests, otherwise `PASSED`. While the run is in progress, the report shows the failures so far but no final result.

**If the test process crashes**, nobody sends the finish call, so the run correctly stays "In progress". To make this visible, clients send a heartbeat every minute. After 5 minutes without one, the page adds a note such as "No activity since 14:05". The run can still be finished with the finish call, for example from a CI step that always runs.

Totals are calculated from `test_results` while the run is in progress, and saved on the run when it finishes. A result that was being saved at that moment is still added to the totals. Requests that do this at once are ordered by a counter on the run (`totalsVersion`), so each one counts only once and the last one saves the totals.

## 7. Getting results in

### Live during the run

The client starts a run, sends each test when it starts and when it ends, and then finishes the run.

```mermaid
sequenceDiagram
  participant T as Test process (listener)
  participant S as Report server
  participant D as MongoDB
  participant B as Browser
  T->>S: Start run (suite name, start time)
  S->>D: Save run, finished = false
  T->>S: Failed test with stack trace, logs, screenshot
  S->>D: Save files, then result
  S-->>T: Saved
  B->>S: Changes since last update? (every 2 s)
  S-->>B: New rows, totals, "In progress"
  T->>S: Finish run
  S->>D: Save totals, finished = true
  B->>S: Changes since last update?
  S-->>B: "Finished", updates stop
```

**Failures are saved directly.** A failed test is sent at once in one multipart request with its stack trace, logs and screenshots. The server answers only after everything is in MongoDB. The Java listeners wait up to 5 seconds for that answer before the next test on that thread starts, so a failure survives a later crash of the test process. The Playwright reporter also sends at once, but Playwright does not let a reporter hold back the next test. It waits only at the end of the run.

Rules for all clients:

- Reporting problems never fail the tests. Started, passed and skipped tests go through a background queue with retries. If the server does not answer, failures go to the same queue, and the listener stops waiting until the server is back. A result that still cannot be sent is a warning in the log.
- Sending the same attempt twice has no effect, because it is identified by run, `testKey` and attempt number. Only the status `RUNNING` can be replaced, by a final one. Files sent with `RUNNING` are deleted then.
- Every request carries the full description of the test, because the last one is kept.
- Settings come from system properties or environment variables: server address, API key, suite name, `externalKey` and extra details.

| Framework | How it connects | Points to watch |
|---|---|---|
| JUnit 5/6 | `TestExecutionListener`, found automatically through `ServiceLoader` | Per-test output needs `junit.platform.output.capture.stdout` and `.stderr`. The buffer has a maximum size, so raise `.maxBuffer` for very long logs. |
| TestNG | `ITestListener`, `IConfigurationListener`, `ISuiteListener`, `IExecutionListener`, found automatically through `ServiceLoader` | TestNG does not separate console output by test. Only `Reporter.log` output is available per test. |
| Playwright Test (TypeScript) | Custom reporter: `onBegin`, `onTestBegin`, `onTestEnd`, `onEnd` | Set `screenshot: 'only-on-failure'` in the Playwright configuration. |
| Playwright for Java | Through the JUnit or TestNG listener | The test code takes the screenshot |

For Java tests, the listener does not know the browser. We provide a small helper, based on the extension in the report-js README, that takes the screenshot on failure with Selenium or Playwright and passes it to the listener. TestNG calls its listeners before `@AfterMethod`, so there the listener takes the screenshot itself.

**When is a run finished?** A trial with Surefire 2.22 to 3.7 showed:

- With one process, JUnit starts another test plan for every rerun of failed tests, and Surefire up to 3.2 even opens another launcher session. Only the end of the process is a safe moment, so the listener finishes the run there, unless the process ends in the middle of a test.
- With several processes, none of them knows whether it is the last one. They share a run through `externalKey`, and CI finishes it with an explicit call.
- A rerun keeps the test ID from JUnit, so it is stored as the next attempt of the same test.
- A failure in `@BeforeAll` is reported on the class, and its tests never start. It is stored as a failed configuration method.

**What counts as the same test in TestNG?** A trial with TestNG 7.5 to 7.13 and Surefire 2.22 to 3.7 showed:

- A failed attempt that will be retried is reported as skipped with the mark `retried`. It is stored as a failed attempt. The retry follows on the same thread, so the listener recognises it even when a data provider returns new objects.
- The same method with the same parameters can run several times (`invocationCount`, equal rows, `@BeforeMethod`). These are separate results, numbered by occurrence in `testKey`.
- Surefire 3.6 and newer runs TestNG through the JUnit Platform. To find the tests, it first starts TestNG in "dry run" mode, where every test seems to pass. The listener ignores that mode. The JUnit listener leaves such tests to the TestNG listener when both are present.
- The tests of a suite are known only when it starts. With several suites in one execution, the run has no expected number of tests, and the page shows only how many are done.
- When a data provider fails, TestNG calls the test skipped, and only version 7.6 calls it failed. The report shows what TestNG says.

### Import after the run

```bash
curl -H "X-Api-Key: $REPORT_KEY" \
     -F "results=@target/surefire-reports/TEST-com.northwind.ui.CheckoutTest.xml" \
     -F "attachments=@target/screenshots/CheckoutTest_payWithExpiredCard.png" \
     -F "meta=Branch=main" -F "timezone=Europe/Warsaw" \
     http://localhost:8080/api/v1/suites/checkout-ui/imports
```

ZIP files are opened on the server, because a request can have only 50 parts. The format is recognised from the file content. One import creates one finished run. CI jobs split into parts send the same `externalKey` with `finish=false`, then call finish once. A file that cannot be read is listed in the run's `warnings`, and the rest is imported. If no file can be read, the request gets `400` and no run is created.

Every file is read twice, and only one is in memory at a time. The first reading checks all files and finds out when the tests ran. The second one saves them.

An import with an `externalKey` can be repeated while the run is not finished, for example when the answer was lost. Results are recognised by their key, report files by name and content, and class-level data by its file and position, so nothing is stored twice.

What the real files showed:

- Next to `testng-results.xml`, TestNG and Surefire write the same tests again as JUnit XML. These files are skipped when `testng-results.xml` is in the upload.
- Surefire calls a failed `@BeforeAll` a test named `initializationError`, or named like the class. It is stored as a configuration method, as in live reporting.
- Gradle writes every exception as `failure`, so the type of the exception decides between assertion and error.
- `testng-results.xml` is not in order of execution, so attempts marked `retried` are assigned to the result with the same parameters.
- Playwright calls every screenshot `test-failed-1.png`, so files are compared by their folders too.

Screenshots are matched with the rules from report-js, in this order:

1. `[[ATTACHMENT|path]]` in the test output
2. A test property named `screenshot` or `attachment`
3. A logged image path, such as `screenshot: target/screenshots/a.png`
4. The file name, such as `CheckoutTest_payWithExpiredCard.png`, with an optional suffix

A path in a report is only used to look up a file in the same upload by name. The server never opens it on its own disk. If the screenshot was not uploaded, or several files fit equally well, its name goes to `missingAttachments` and the report says so.

## 8. REST API

All paths start with `/api/v1`.

| Method and path | Purpose |
|---|---|
| `POST /suites/{suite}/runs` | Start a run. Returns the run index and report link. |
| `POST /suites/{suite}/runs/{index}/results` | Add or update a test result, with files |
| `POST /suites/{suite}/runs/{index}/heartbeat` | Keep a run active |
| `POST /suites/{suite}/runs/{index}/finish` | Set `finished` to `true`. Safe to repeat. |
| `POST /suites/{suite}/runs/finish?externalKey=` | The same, for CI jobs that know only the key |
| `POST /suites/{suite}/imports` | Import report files |
| `GET /suites` | Suites with their latest run |
| `GET /suites/{suite}/runs?from=&to=&finished=&outcome=&page=` | Runs in a time frame, newest first |
| `GET /suites/{suite}/runs/{index}` | One run |
| `GET /suites/{suite}/runs/latest` | The run with the highest index |
| `GET /suites/{suite}/runs/{index}/results?status=` | Test results of a run, without the text of logs and stack traces |
| `GET /suites/{suite}/runs/{index}/results/{id}` | One test result with its logs |
| `GET /suites/{suite}/runs/{index}/changes?since=` | Totals, `finished` flag and the results changed since a given time |
| `GET /suites/{suite}/runs/{index}/containers` | Class-level data of an imported run |
| `GET /files/{id}` | Screenshot, full log or original report |
| `DELETE /suites/{suite}/runs/{index}` | Delete a run with its results and files |

`from` is inclusive and `to` is exclusive, and both apply to the run's start time. Errors use the standard `application/problem+json` format.

## 9. Web pages

| Page | Content |
|---|---|
| `/` | All suites: latest run, status, result, date, and a strip of the last 20 runs |
| `/suites/{suite}` | Runs of the suite with index, start time, duration, counts and status. Filters: from, to, status, result. |
| `/suites/{suite}/runs/{index}` | The report |

The report page keeps the report-js layout:

- Heading with the result, counts, pass rate and duration, then start time, host and extra details
- A strip with one cell per test, which jumps to the test when clicked
- Filters by status, and search in names and messages
- Tests grouped by class, with the first 20 failed tests opened
- For a failed test: message, screenshots that enlarge on click, stack trace with the project's own lines highlighted, and output
- Dark mode, phone layout and print

What changes compared with report-js:

- A status label next to the heading shows "In progress" or "Finished".
- While a run is in progress, the page updates every 2 seconds without reloading. New results appear, totals and the strip change, and open tests and filters stay as the user left them. Updates stop when the run is finished.
- Progress is shown as "9 of 20 tests" when the planned number is known.
- Links lead to the previous and next run of the suite.
- Details of an opened test load when it comes into view, and screenshots load from `/files/{id}`, so a run with thousands of tests still opens quickly.
- Classes that appear during the run are added at the end, so nothing moves while somebody is reading. After a reload, classes with failures come first.
- Dates are shown in the reader's time zone.
- Nothing is loaded from other servers, so the pages also work without internet access. report-js loads its fonts from Google. Here the fonts of the computer are used.

Each update asks for results changed since the previous one, with a 10-second overlap. The overlap covers results that were being saved at that moment, and receiving a row twice only replaces it. The suite list and run list update every 5 seconds. Updates pause while the browser tab is hidden.

report-js declares the MIT licence in `package.json` but has no licence file. We keep a credit to it in the copied files.

## 10. Security and operation

- **Reading** needs no login. Reports are open to everyone who can reach the server, so the server should stay on the internal network, because logs and screenshots can contain passwords or customer data.
- **Sending and deleting** need an API key in `X-Api-Key`, so nobody can change or remove results by accident. This is one setting in the test project, not a user login, and can be switched off in the configuration. The server gets its keys from the environment, like the database password.
- **XML parsing** has DTDs and external entities disabled, because uploaded XML could otherwise read server files.
- **ZIP files** are limited to 20,000 files, 50 MB per file and 2 GB in total after unpacking.
- **Report files** are limited to 1 million XML elements or 5 million JSON tokens, because a file with many tiny values needs far more memory than its size.
- **Pages** send a Content Security Policy that allows only the server's own scripts, so text from a test can never run as code.
- **Uploaded files**: only PNG, JPEG, GIF and WebP are shown in the page. Everything else, including SVG and HTML, is sent as a download, because it can contain scripts.
- **Size limits**: 200 MB and 50 parts per request, and 50 MB per file, configurable. The test result with its logs counts as one file. Playwright videos and traces are accepted only if switched on (`REPORT_ACCEPT_VIDEOS`, `REPORT_ACCEPT_TRACES`). Otherwise the result names them as missing.
- **Text patterns** that read uploaded logs have limited lengths, because some patterns need hours for a line of several megabytes.
- **Retention**: a daily job deletes runs that started more than 365 days ago, with their results, logs and screenshots. A run that received something in the last 24 hours is kept until the next day. This is checked again in the same step that marks the run as being deleted, and a marked run takes no more results. The run itself is deleted last, so an interrupted job continues the next day. The period is configurable (`REPORT_RETENTION_DAYS`, `0` keeps everything). Run numbering continues and is not reset.
- **Leftovers**: the same job removes data without a run, files that no result uses, and unfinished uploads. It ignores files of the last 24 hours, because their result may still be on its way.
- **Backup**: `docker/backup.sh` and `docker/restore.sh`. The backup is loaded into a second database, which replaces the first one only when it is complete. Every GitHub build restores a backup on an empty server and compares the data, and checks that damaged files change nothing.
- **MongoDB** runs with a login, and a named Docker volume. The design needs no multi-document transactions, so a single server is enough.
- **Monitoring** uses Spring Boot Actuator health, including the database connection.

## 11. Development plan

Each step ends with something that works and can be checked. Real-time monitoring comes first: the **first release is after step 6**, when all frameworks report live. File import follows.

### Step 1: Project base

- Maven multi-module project, Spring Boot application, `docker-compose.yml` with MongoDB
- Integration test setup with Testcontainers, and a CI build

**Done when** `docker compose up` starts both parts, the health check is green, and one integration test passes against a real MongoDB.

### Step 2: Storage and run API

- Documents, repositories and indexes from section 4
- GridFS storage and `LogRef`
- Run service: run index, start, add result with files, heartbeat, finish
- API key check, and the read API with the time-frame search and the changes request

**Done when** tests show that:

- 50 runs started in parallel get 50 different indexes
- a failure is readable from the database, with its stack trace and screenshot, as soon as the server has answered
- a repeated attempt is stored once
- a 20 MB log is returned complete
- `finished` is `false` until the finish call, and a finished run refuses results
- the time-frame search handles both limits correctly

### Step 3: Report pages with live updates

- The three web pages, based on the report-js styling
- "In progress" and "Finished" status, updates every 2 seconds, and the note about missing activity
- A small simulator that sends a run through the API, built from the report-js example data

**Done when**:

- a simulated failure appears in an open report within 3 seconds, without reloading the page
- the status changes to "Finished" after the finish call
- the finished report shows the same counts as report-js (20 tests, 4 failed, 4 skipped, 12 passed)
- a run with 5,000 tests opens in under 2 seconds on the development machine

### Step 4: Java client and JUnit listener

- Trial of several Surefire processes and reruns, to confirm how a run is finished
- Java client with direct sending of failures, queue, retries, heartbeat and settings
- JUnit listener with output capture, and the screenshot helper for Selenium and Playwright for Java

**Done when**:

- a real JUnit project and a Playwright for Java project report live, with screenshots
- counts are correct with one process, several processes and reruns
- all failures before a forced stop of the test process are in the database
- the tests pass normally with the report server switched off

### Step 5: TestNG listener

- TestNG listener on the same client, with groups, parameters, data providers, retries and configuration methods

**Done when** a sample TestNG project reports live, and every TestNG field in section 5 is stored.

### Step 6: Playwright reporter for TypeScript (first release)

- npm package with the reporter, including screenshots, retries, projects and shards
- Server setting that accepts or refuses videos and traces
- Short user guide for connecting each framework

**Done when** a Playwright sample project with two browsers and one retried test reports live with correct counts, and someone new to the project can connect a test project using only the guide.

### Step 7: Import of report files

- Parsers for JUnit XML, `testng-results.xml` and Playwright JSON
- Class-level data, the original report files and import warnings stored with the run
- Screenshot matching, and the import endpoint

**Done when** every field in the section 5 table has a test using a real file, and the same test run gives the same counts through import and through the live listener.

### Step 8: Operation

- Daily deletion of runs older than one year, clean-up of leftover files, and the delete endpoint
- Backup with a tested restore
- CI examples for GitHub Actions, GitLab and Jenkins
- Security check of uploads and XML parsing

**Done when** a run from 366 days ago is deleted with all its files while one from 364 days ago stays, and a backup has been restored on an empty server.

### Later, if needed

Test history across runs, comparing two runs, notifications, and export of a run as one HTML file.

## 12. Requirements check

| Requirement | Where |
|---|---|
| Web report based on the database | Section 9, step 3 |
| Spring, MongoDB Community, Spring Boot web | Section 1, step 1 |
| report-js as the pattern | Section 9, step 3 |
| Run index with start date and time per suite | Section 4, step 2 |
| Each test result saved | Section 4, step 2 |
| Each failure saved directly, with full logs, stack trace and screenshot | Sections 4 and 7, steps 2 and 4 to 6 |
| Report updated in real time | Section 9, step 3 |
| Flag set to `true` when the whole run is finished | Section 6, step 2 |
| "Finished" or "In progress" in the report | Sections 6 and 9, step 3 |
| Everything in the database | GridFS in section 4 |
| Find by suite name and run index | Sections 4 and 8, step 2 |
| Runs of a suite in a time frame | Sections 4, 8 and 9, steps 2 and 3 |
| JUnit, TestNG and Playwright (TypeScript and Java) | Sections 5 and 7, steps 4 to 7 |
| All TestNG and JUnit report fields | Section 5, steps 4, 5 and 7 |
| Reports open to everyone, no login | Section 10 |
| Reports kept for one year | Section 10, step 8 |
