# Test report server

Stores test results from JUnit, TestNG and Playwright in MongoDB and serves them as a web report.

**To connect a test project, see the [guide](docs/GUIDE.md).**

Current state: steps 1 to 7 of the [development plan](docs/DESIGN.md#11-development-plan). JUnit, TestNG and Playwright tests report live, and report files can be imported after a run. Automatic deletion of old runs and backup come next.

## Start with Docker

```bash
cp .env.example .env      # then set your own passwords and API key
docker compose up -d --build --wait
```

Then open http://localhost:8080.

The passwords are applied when the database is first created. Changing them in `.env` later does not change them in an existing database.

`docker compose down` stops both parts and keeps the data. Adding `-v` deletes the data too.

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
```

## Run the server outside Docker

```bash
docker compose up -d mongo
set -a; . ./.env; set +a
SPRING_MONGODB_USERNAME=report SPRING_MONGODB_PASSWORD="$REPORT_DB_PASSWORD" \
  java -jar report-server/target/report-server.jar --server.port=8081
```
