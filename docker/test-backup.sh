#!/bin/sh
# Builds the server, saves a run, makes a backup, and restores it on an empty server. Uses its own containers and ports.
set -eu
cd "$(dirname "$0")/.."
export COMPOSE_PROJECT_NAME=test-report-backup REPORT_PORT=18081 MONGO_PORT=27018
export MONGO_ROOT_PASSWORD=root-password REPORT_DB_PASSWORD=db-password REPORT_API_KEYS=backup-key
work=$(mktemp -d)
trap 'docker compose down -v --timeout 2 > /dev/null 2>&1; rm -rf "$work"' EXIT
api=http://localhost:$REPORT_PORT/api/v1

fail() {
  echo "FAILED: $1" >&2
  exit 1
}

snapshot() {
  curl -fsS "$api/suites/backup/runs/1" > "$1-run.json"
  curl -fsS "$api/suites/backup/runs/1/results" > "$1-results.json"
  curl -fsS "$api/suites/backup/runs/1/containers" > "$1-containers.json"
  curl -fsS "$api/files/$(sed 's/.*"fileId":"\([0-9a-f]*\)".*/\1/' "$1-run.json")" > "$1-file.xml"
}

docker compose up -d --build --wait
report=report-server/src/test/resources/reports/surefire/TEST-shop.CartTest.xml
curl -fsS -H "X-Api-Key: backup-key" -F "results=@$report" "$api/suites/backup/imports" > /dev/null
snapshot "$work/before"
cmp "$report" "$work/before-file.xml" || fail "The report file was not stored"
backup=$(docker/backup.sh "$work/backups")

# A server that has reports is not overwritten by mistake.
docker/restore.sh "$backup" && fail "Restored over existing reports"
curl -fsS "$api/suites/backup/runs/1" > /dev/null || fail "The refused restore changed something"

docker compose down -v --timeout 2
docker/restore.sh "$backup"
snapshot "$work/after"
for part in run.json results.json containers.json file.xml; do
  cmp "$work/before-$part" "$work/after-$part" || fail "$part is different after the restore"
done

# The indexes and the numbering work, and --replace goes back to the state of the backup.
new=$(curl -fsS -H "X-Api-Key: backup-key" -F "results=@$report" "$api/suites/backup/imports")
echo "$new" | grep -q '"runIndex":2' || fail "The numbering did not continue"
docker/restore.sh "$backup" --replace
[ "$(curl -s -o /dev/null -w '%{http_code}' "$api/suites/backup/runs/2")" = 404 ] || fail "--replace kept newer runs"

# A damaged file is refused before anything is deleted.
head -c 1000 "$backup" > "$work/damaged.gz"
docker/restore.sh "$work/damaged.gz" --replace && fail "Restored a damaged file"
curl -fsS "$api/suites/backup/runs/1" > /dev/null || fail "The damaged file deleted the reports"
echo "Backup and restore work"
