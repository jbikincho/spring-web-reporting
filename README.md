# Test report server

Stores test results from JUnit, TestNG and Playwright in MongoDB and serves them as a web report.

Current state: step 1 of the [development plan](docs/DESIGN.md#11-development-plan), the project base. There are no report pages yet.

## Start with Docker

```bash
cp .env.example .env      # then set your own passwords
docker compose up -d --build --wait
curl http://localhost:8080/actuator/health
```

The passwords are applied when the database is first created. Changing them in `.env` later does not change them in an existing database.

`docker compose down` stops both parts and keeps the data. Adding `-v` deletes the data too.

## Build and test

You need JDK 25 or newer, and Docker running, because the integration tests start a real MongoDB.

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
