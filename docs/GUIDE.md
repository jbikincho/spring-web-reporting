# Connect a test project

Results appear in the web report while the tests run. Without the settings below, the listener does nothing, so it can stay in the project for everybody.

## JUnit 5 and 6 (also with Selenium or Playwright for Java)

It needs Java 11 and JUnit 5.10 or newer.

### 1. Add the listener

The library is not in a public repository yet. Build it once on each computer, or publish it to your company repository:

```bash
./mvnw install -DskipTests -pl report-client,report-junit -am
```

Maven:

```xml
<dependency>
  <groupId>io.github.reporting</groupId>
  <artifactId>report-junit</artifactId>
  <version>0.1.0-SNAPSHOT</version>
  <scope>test</scope>
</dependency>
```

Gradle:

```groovy
testImplementation 'io.github.reporting:report-junit:0.1.0-SNAPSHOT'
```

JUnit finds the listener by itself.

### 2. Run the tests

```bash
export REPORT_API_KEY=<key of the server>
mvn test -Dreport.url=http://localhost:8080 -Dreport.suite=checkout-ui
```

The link to the report is printed when the tests start. With Gradle, use the environment variables from the table below, because Gradle does not pass `-D` options to the tests.

### 3. Add output and screenshots

To see the console output of each test, create `src/test/resources/junit-platform.properties`:

```properties
junit.platform.output.capture.stdout=true
junit.platform.output.capture.stderr=true
# Only needed for logs over 4 MB per test
junit.platform.output.capture.maxBuffer=50000000
```

To get a screenshot of every failed test, add this to the test class or its base class:

```java
@ExtendWith(ScreenshotOnFailure.class)
```

It finds a Selenium `WebDriver` or a Playwright `Page` in the fields of the test class, in its base classes, or in the parameters of the test method, and takes the picture before `@AfterEach` closes the browser. If your browser is somewhere else, save the picture yourself and name the file in the test:

```java
testReporter.publishEntry("screenshot", path);   // or print [[ATTACHMENT|/path/to/file.png]]
```

## Settings

| System property | Environment variable | Meaning |
|---|---|---|
| `report.url` | `REPORT_URL` | Address of the server. Without it, nothing is reported. |
| `report.suite` | `REPORT_SUITE` | Suite name: letters, digits, `.`, `_` and `-` |
| `report.apiKey` | `REPORT_API_KEY` | Key for sending results. Prefer the variable, because command lines are visible to others. |
| `report.title` | `REPORT_TITLE` | Title of the run |
| `report.meta` | `REPORT_META` | Details shown in the report, such as `Branch=main;Browser=Chrome 129` |
| `report.externalKey` | `REPORT_EXTERNAL_KEY` | Shared by all processes that belong to one run, such as the CI build number |
| `report.finish` | `REPORT_FINISH` | Whether the listener finishes the run. Default: yes without `externalKey`, no with it. |

## One run from several processes

Use `externalKey` when Maven runs tests in several processes (`forkCount` above 1, or `reuseForks=false`), has several modules, or when CI splits the tests. Otherwise each process creates its own run.

No process knows whether it is the last one, so CI finishes the run at the end, also when tests failed:

```bash
mvn verify -Dreport.externalKey=build-1432
curl -X POST -H "X-Api-Key: $REPORT_API_KEY" \
  "http://localhost:8080/api/v1/suites/checkout-ui/runs/finish?externalKey=build-1432"
```

Use a new key for every build. Results for a test that the run already has are ignored.

## When something goes wrong

- **The server cannot be reached:** the tests run normally. Results wait in memory and are sent when the server is back. At the end the listener waits 3 seconds more and then prints how many results were not sent.
- **The test process crashes:** failures before the crash are saved. The run stays "In progress", and after 5 minutes the report says that there is no activity.
- **A result could not be sent:** the run is not marked as finished, so it never looks complete by mistake.
- **A result is too large:** it is sent without files and output, and the report names what is missing.
