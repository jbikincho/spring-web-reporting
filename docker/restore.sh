#!/bin/sh
# Loads a backup: docker/restore.sh <file> [--replace]
# The database must be empty. With --replace, the reports in it are deleted first.
set -eu
if [ $# -lt 1 ] || [ ! -f "$1" ]; then
  echo "Usage: docker/restore.sh <file> [--replace]" >&2
  exit 2
fi
file=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
replace=${2:-}
if [ -n "$replace" ] && [ "$replace" != "--replace" ]; then
  echo "Unknown option $replace" >&2
  exit 2
fi
cd "$(dirname "$0")/.."

mongo() {
  docker compose exec -T mongo sh -c "exec $1 --quiet -u root -p \"\$MONGO_INITDB_ROOT_PASSWORD\" --authenticationDatabase admin $2"
}

gzip -t "$file"
docker compose up -d --wait mongo
# Nothing may be written while the data is loaded.
docker compose stop report-server
if [ "$(mongo mongosh "--eval 'db.getSiblingDB(\"reports\").runs.countDocuments()'")" != 0 ]; then
  if [ "$replace" != "--replace" ]; then
    docker compose up -d --wait
    echo "The database already has reports. Nothing was changed. Use --replace to delete them first." >&2
    exit 1
  fi
fi
# Checks the whole file before anything is deleted.
mongo mongorestore "--archive --gzip --dryRun" < "$file"
mongo mongosh "--eval 'db.getSiblingDB(\"reports\").dropDatabase()'" > /dev/null
mongo mongorestore "--archive --gzip --stopOnError" < "$file"
docker compose up -d --wait
echo "Restored $file"
