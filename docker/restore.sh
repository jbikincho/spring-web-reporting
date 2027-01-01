#!/bin/sh
# Loads a backup: docker/restore.sh <file> [--replace]
# The database must be empty. With --replace, the reports in it are replaced.
#
# The backup is first loaded next to the existing data. Only when that worked, it takes the place of the old data. So a
# file that cannot be restored changes nothing. This needs free space for both.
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

# Runs a script in the database.
database() {
  docker compose exec -T mongo sh -c 'exec mongosh --quiet -u root -p "$MONGO_INITDB_ROOT_PASSWORD" \
    --authenticationDatabase admin --eval "$1"' sh "$1"
}

# Any data counts, also the last run number of a suite whose runs were deleted.
refuse_existing_data() {
  [ "$replace" = "--replace" ] && return
  found=$(database 'const d = db.getSiblingDB("reports");
    print(d.getCollectionNames().some(name => d[name].findOne({}, {_id: 1})) ? "data" : "empty")')
  if [ "$found" != empty ]; then
    echo "The database already has data. Nothing was changed. Use --replace to replace it." >&2
    exit 1
  fi
}

clean_up() {
  status=$?
  trap - EXIT
  if [ $status -ne 0 ]; then
    database 'db.getSiblingDB("reports_restore").dropDatabase()' > /dev/null || true
    [ -z "$stopped" ] || docker compose start report-server || true
    echo "The backup was not restored." >&2
  fi
  exit $status
}

gzip -t "$file"
docker compose up -d --wait mongo
refuse_existing_data

stopped=
trap clean_up EXIT
trap 'exit 130' INT TERM
database 'db.getSiblingDB("reports_restore").dropDatabase()' > /dev/null
docker compose exec -T mongo sh -c 'exec mongorestore --quiet -u root -p "$MONGO_INITDB_ROOT_PASSWORD" \
  --authenticationDatabase admin --archive --gzip --stopOnError \
  --nsInclude "reports.*" --nsFrom "reports.*" --nsTo "reports_restore.*"' < "$file"
database 'const names = db.getSiblingDB("reports_restore").getCollectionNames();
  if (!names.includes("runs") || !names.includes("suites")) { print("This is no backup of the reports"); quit(1) }'

# Nothing may be written from here on.
stopped=yes
docker compose stop report-server
refuse_existing_data
database 'const loaded = db.getSiblingDB("reports_restore");
  db.getSiblingDB("reports").dropDatabase();
  loaded.getCollectionNames().forEach(name => {
    const moved = db.adminCommand({renameCollection: "reports_restore." + name, to: "reports." + name});
    if (!moved.ok) { throw new Error(moved.errmsg) }
  });
  loaded.dropDatabase()' > /dev/null
docker compose up -d --wait
echo "Restored $file"
