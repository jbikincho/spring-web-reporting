#!/bin/sh
# Saves all reports in one file: docker/backup.sh [folder]
set -eu
umask 077 # the file contains everything the reports show
folder=$(mkdir -p "${1:-backups}" && cd "${1:-backups}" && pwd)
cd "$(dirname "$0")/.."

file="$folder/reports-$(date +%Y-%m-%d-%H%M%S).archive.gz"
# The file gets its final name only when it is complete, so a failed backup never looks like a good one.
trap 'rm -f "$file.part"' EXIT
docker compose exec -T mongo sh -c 'exec mongodump --quiet -u root -p "$MONGO_INITDB_ROOT_PASSWORD" \
  --authenticationDatabase admin --db reports --archive --gzip' > "$file.part"
gzip -t "$file.part"
mv "$file.part" "$file"
echo "$file"
