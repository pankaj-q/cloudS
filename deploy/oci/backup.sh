#!/usr/bin/env bash
# OCI Always Free Backup Script
# Backs up PostgreSQL data and Docker volumes to a local tar archive.
# Usage: bash backup.sh /path/to/backup/directory

set -euo pipefail

BACKUP_DIR="${1:?Usage: bash backup.sh <backup-directory>}"
TIMESTAMP=$(date +%Y%m%d-%H%M%S)
HOST_FILE="/opt/instanceguard/.env"

if [[ ! -f "$HOST_FILE" ]]; then
  echo "ERROR: .env not found at $HOST_FILE"
  echo "Cannot proceed without credentials."
  exit 1
fi

# Load env vars (source safely)
set -a
# shellcheck source=/dev/null
source "$HOST_FILE"
set +a

# Create backup directory
mkdir -p "$BACKUP_DIR/instanceguard-$TIMESTAMP"

echo "==> Backing up PostgreSQL data..."
# Backup the PostgreSQL container data directory
if docker ps --filter "name=instanceguard-postgres" --format '{{.Names}}' | grep -q instanceguard-postgres; then
  docker cp instanceguard-postgres:/var/lib/postgresql/data "$BACKUP_DIR/instanceguard-$TIMESTAMP/postgres"
  echo "  PostgreSQL data backed up."
else
  echo "  WARNING: PostgreSQL container not running; skipping DB backup."
fi

echo "==> Backing up RabbitMQ mnesia data..."
if docker ps --filter "name=instanceguard-rabbitmq" --format '{{.Names}}' | grep -q instanceguard-rabbitmq; then
  docker cp instanceguard-rabbitmq:/var/lib/rabbitmq "$BACKUP_DIR/instanceguard-$TIMESTAMP/rabbitmq"
  echo "  RabbitMQ data backed up."
else
  echo "  WARNING: RabbitMQ container not running; skipping RabbitMQ backup."
fi

echo "==> Backing up .env configuration..."
cp "$HOST_FILE" "$BACKUP_DIR/instanceguard-$TIMESTAMP/.env"
echo "  .env configuration backed up."

echo "==> Backing up Docker Compose file..."
cp /Users/pankaj/cloudS/docker-compose.yml "$BACKUP_DIR/instanceguard-$TIMESTAMP/docker-compose.yml"
echo "  docker-compose.yml backed up."

# -------------------------------------------------------
# Optional: Rotate old backups (keep last 5)
# -------------------------------------------------------
echo "==> Rotating old backups (keeping last 5)..."
ls -t "$BACKUP_DIR"/instanceguard-*-* 2>/dev/null | tail -n +6 | xargs -r rm -rf
echo "  Old backups removed."

echo "==> Backup complete: $BACKUP_DIR/instanceguard-$TIMESTAMP"
echo "   To restore: copy the backed-up data directories back to the VM"
echo "   and run: docker compose up -d"