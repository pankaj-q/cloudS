#!/usr/bin/env bash
# OCI Always Free deployment script
# Usage: bash deploy.sh <hostname> <username>
# Example: bash deploy.sh 203.0.113.10 ubuntu

set -euo pipefail

HOST="${1:?Usage: bash deploy.sh <hostname> <username>}"
USER="${2:-ubuntu}"

SSH_OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null"

echo "==> Deploying InstanceGuard to OCI Always Free VM: $HOST"

# 1. Create directories
echo "==> Creating directories on VM..."
ssh $SSH_OPTS "${USER}@${HOST}" "mkdir -p /opt/instanceguard/{config,data/logs,docker}"

# 2. Copy compose file and .env
echo "==> Copying docker-compose.yml and .env..."
scp $SSH_OPTS docker-compose.yml "${USER}@${HOST}:/opt/instanceguard/"
scp $SSH_OPTS .env "${USER}@${HOST}:/opt/instanceguard/" || true
echo "Note: .env must be customized on the VM; it is git-ignored."

# 3. Copy service JARs / Maven wrapper
echo "==> Copying Maven wrapper and JARs..."
scp $SSH_OPTS mvnw "${USER}@${HOST}:/opt/instanceguard/"
scp $SSH_OPTO pom.xml "${USER}@${HOST}:/opt/instanceguard/" || true

# 4. Copy Dockerfiles and service dirs
echo "==> Copying service directories..."
scp -r $SSH_OPTS services/ingestion-service "${USER}@${HOST}:/opt/instanceguard/"
scp -r $SSH_OPTS services/detector-service "${USER}@${HOST}:/opt/instanceguard/"
scp -r $SSH_OPTS services/problem-api "${USER}@${HOST}:/opt/instanceguard/"
scp -r $SSH_OPTS dashboard "${USER}@${HOST}:/opt/instanceguard/"
scp -r $SSH_OPTS simulator "${USER}@${HOST}:/opt/instanceguard/"
scp -r $SSH_OPTS scripts "${USER}@${HOST}:/opt/instanceguard/"

# 5. Run migration (Flyway) on the VM
echo "==> Running Flyway migration..."
ssh $SSH_OPTS "${USER}@${HOST}" "cd /opt/instanceguard && ./mvnw -B -pl platform/db-migrations -am flyway:migrate"

# 6. Start the stack
echo "==> Starting Docker Compose stack..."
ssh $SSH_OPTS "${USER}@${HOST}" "cd /opt/instanceguard && docker compose up -d --build"

# 7. Wait and verify
echo "==> Waiting for services to become healthy..."
sleep 20
ssh $SSH_OPTS "${USER}@${HOST}" "docker compose ps"

# 8. Run smoke test (if curl available)
echo "==> Running remote smoke test..."
ssh $SSH_OPTS "${USER}@${HOST}" "which curl && curl -s http://localhost:8083/actuator/health/liveness" || echo "curl not available, skipping health check"

echo "==> Deployment complete!"
echo "VM: $HOST"
echo "Dashboard: http://$HOST:8080 (or http://$HOST if port mapped)"
echo "Problem API: http://$HOST:8083"
echo "Login: POST /api/v1/auth/login with SEED_ADMIN credentials from .env"