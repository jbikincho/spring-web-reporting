# Test report server

Stores test results from JUnit, TestNG and Playwright in MongoDB and serves them as a web report.

**To connect a test project, see the [guide](docs/GUIDE.md).**

JUnit, TestNG and Playwright tests report live, and report files can be imported after a run. All steps of the [development plan](docs/DESIGN.md#11-development-plan) are done.

## Start with Docker

```bash
cp .env.example .env      # then set your own passwords and API key
docker compose up -d --build --wait
```

Then open http://localhost:8080.

The passwords are applied when the database is first created. Changing them in `.env` later does not change them in an existing database.

`docker compose down` stops both parts and keeps the data. Adding `-v` deletes the data too.

## Old runs

Runs are deleted one year after their start, with their results, logs and screenshots. The server checks this once a day, and 5 minutes after it starts. To change the period, set `REPORT_RETENTION_DAYS` in `.env` and run `docker compose up -d`. `0` keeps all runs.

To delete a single run:

```bash
curl -X DELETE -H "X-Api-Key: <your key>" http://localhost:8080/api/v1/suites/checkout-ui/runs/1
```

## Backup

```bash
docker/backup.sh /path/to/backups       # creates reports-<date>.archive.gz
docker/restore.sh /path/to/backups/reports-2027-01-01-030000.archive.gz
```

The server keeps running during a backup. Make it at a time without test runs, because a run that is in progress may be saved incompletely. Keep the files on another computer, and protect them like the reports. To make a backup every night and keep 30 days, add this to `crontab -e`:

```
0 2 * * * /path/to/spring-web-reporting/docker/backup.sh /path/to/backups && find /path/to/backups -name 'reports-*.archive.gz' -mtime +30 -delete
```

To move to a new server, copy the project and `.env`, and run `docker/restore.sh` there. It starts the database, loads the reports, and starts the server. If the database already has data, it changes nothing, unless you add `--replace`. The backup is loaded next to the existing data and takes its place only at the end, so a damaged file changes nothing. This needs free space for both. Runs in the backup that are older than one year are deleted again soon after the start, unless `REPORT_RETENTION_DAYS` is higher or `0`.

## See a live run

The simulator plays 20 example tests as if they were running now. It needs only JDK 25.

```bash
set -a; . ./.env; set +a
REPORT_API_KEY="$REPORT_API_KEYS" java simulator/Simulator.java --suite checkout-ui
```

Open the printed link while it runs. `--pause 3000` makes it slower, `--copies 250` sends 5,000 tests, and `--no-finish` acts like a crashed test process.

## Send and read results

Sending needs the key from `REPORT_API_KEYS`. Reading is open to everyone.

```bash
API=http://localhost:8080/api/v1/suites/checkout-ui/runs
KEY="X-Api-Key: <your key>"

# Start a run. The answer contains its runIndex, here 1.
curl -H "$KEY" -H "Content-Type: application/json" -d '{"framework":"JUNIT"}' $API

# Send a failed test with a screenshot. Repeat "files" for more files.
cat > result.json <<'JSON'
{
  "testKey": "com.acme.CheckoutTest#pay()",
  "className": "com.acme.CheckoutTest",
  "methodName": "pay",
  "attempt": {
    "number": 1,
    "status": "FAILED",
    "failure": {
      "kind": "ASSERTION",
      "type": "java.lang.AssertionError",
      "message": "Wrong total",
      "stackTrace": "java.lang.AssertionError: Wrong total\n\tat com.acme.CheckoutTest.pay(CheckoutTest.java:42)"
    },
    "stdout": "Opening the payment page"
  }
}
JSON
curl -H "$KEY" -F "result=@result.json;type=application/json" -F "files=@pay.png;type=image/png" $API/1/results

# Finish the run
curl -X POST -H "$KEY" $API/1/finish

# Read
curl "$API?from=2027-01-01T00:00:00Z&to=2027-02-01T00:00:00Z"
curl $API/1
curl "$API/1/results?status=FAILED"
```

All requests are listed in the [design](docs/DESIGN.md#8-rest-api).

## Build and test

You need JDK 25 or newer, and Docker running, because the integration tests start a real MongoDB. They also open the pages in Chromium, which is downloaded on the first run, and run small Maven and Gradle projects that report to the server. The first run downloads Gradle, and also Chrome if it is not installed.

```bash
./mvnw verify
docker/test-backup.sh    # builds the Docker image, and restores a backup in separate containers
```

## Run the server outside Docker

```bash
docker compose up -d mongo
set -a; . ./.env; set +a
SPRING_MONGODB_USERNAME=report SPRING_MONGODB_PASSWORD="$REPORT_DB_PASSWORD" \
  java -jar report-server/target/report-server.jar --server.port=8081
```
