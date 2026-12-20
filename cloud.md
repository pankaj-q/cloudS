# cloud.md — Local setup, phase verification, and OCI Always Free deployment

This is the hands-on companion to [plan.md](plan.md): how to install tooling, run and verify each
phase locally, and how InstanceGuard is deployed to Oracle Cloud Infrastructure's Always Free tier.

> Sections marked **(pending Phase N)** describe the target procedure for a phase that is not
> implemented yet. They are completed as each phase lands. The OCI runbook is executed together
> with the owner in Phase 7.

---

## 1. What runs where

| Component | Local (Phases 0–6) | OCI Always Free (Phase 7) |
|---|---|---|
| PostgreSQL 17 | Docker container via `docker-compose.yml` | Container on the same VM, unpublished port |
| RabbitMQ 4.x | Docker container, management UI on `localhost:15672` | Container on the VM, unpublished |
| ingestion / detector / problem-api | `./mvnw` or containers | Containers built from GHCR multi-arch images |
| Dashboard + gateway | Vite dev server (proxy `/api`) or nginx container | nginx container serving SPA + proxying `/api` |
| Prometheus + Grafana | Optional compose profile `observability` | Optional; same profile on the VM |
| Public entrypoint | `http://localhost:8080` (gateway) | `https://<DOMAIN>` → Caddy (80/443) |

Locally you do **not** create a database, broker, or hosted URL. All connection URLs are Docker
service names (`postgres:5432`, `rabbitmq:5672`, `ingestion-service:8081`) wired by compose and
`.env`. On OCI the same containers run on your own Always Free VM; only the gateway is exposed.

---

## 2. Prerequisites (macOS)

Already present on the owner's machine (verified 2026-12-20): JDK 26, Node 24, Docker 29 (running),
Python 3, git, Homebrew, GitHub CLI. **Maven is not required** — the repo's Maven wrapper (`./mvnw`)
downloads Maven 3.9.16 itself.

Install only what is missing:

```bash
# Docker Desktop (if not installed): https://www.docker.com/products/docker-desktop/
brew install --cask docker
# JDK 21+ (machine has JDK 26; Docker images use Temurin 21)
brew install --cask temurin@21
# Node 22 LTS or newer (machine has Node 24)
brew install node
# Python 3 (for the simulator, Phase 6)
brew install python
# GitHub CLI auth (needed only when you want to push / run Actions)
gh auth login
```

Verify:

```bash
java -version        # 21+
node --version       # 22+
docker info          # daemon running
python3 --version    # 3.10+
./mvnw --version     # downloads Maven 3.9.16 on first run
```

> `.env` is git-ignored. Start from the template: `cp .env.example .env` and replace every
> `change-me` value. Generate `JWT_SECRET` with `openssl rand -base64 48`. Never commit `.env`.

---

## 3. Phase-by-phase local verification

### Phase 0 — Foundations ✅ (complete)

```bash
./mvnw -B verify
# Expect: BUILD SUCCESS; common-contracts runs SecurityEventContractTest (8 tests), services compile.
```

Current repo skeleton: parent POM, `shared/common-contracts`, `platform/db-migrations`, three
service modules each with a bootable Spring Boot main class and actuator health config, docs, ADRs.

### Phase 1 — Data platform & local infra (pending)

```bash
cp .env.example .env            # once; edit secrets
docker compose up -d postgres   # Postgres 17 only for now
./mvnw -B verify                # runs Flyway migration tests on Testcontainers PostgreSQL
# Optional sanity check once migrations exist:
docker compose run --rm migrate # applies platform/db-migrations to the compose database
```

Expected: migration test proves all tables/indexes exist, seeded rules are present, and inserting a
second OPEN problem for the same (instance, rule, dedupe_key) is rejected by the partial unique index.

### Phase 2 — Ingestion service (done)

```bash
docker compose up -d postgres rabbitmq
./mvnw -B -pl services/ingestion-service -am verify
./mvnw -B -pl services/ingestion-service spring-boot:run    # or run from IDE
# Obtain an AGENT token from problem-api (Phase 4) or use the test helper; then:
curl -s -X PUT http://localhost:8081/api/v1/instances/i-sim-01 \
  -H "Authorization: Bearer $AGENT_TOKEN" -H 'Content-Type: application/json' \
  -d '{"hostname":"sim-01","region":"local","os":"Ubuntu 24.04"}'
curl -s -X POST http://localhost:8081/api/v1/events \
  -H "Authorization: Bearer $AGENT_TOKEN" -H 'Content-Type: application/json' \
  -d @event-port-scan.json
```

Expected: `202` with `status: ACCEPTED`; message visible in RabbitMQ management UI
(`http://localhost:15672`, queue `detector.events`); reposting the same `eventId` returns
`status: DUPLICATE` and does not add a second message; without a token `401`.

### Phase 3 — Detector service (done)

```bash
docker compose up -d postgres rabbitmq
./mvnw -B -pl services/detector-service -am verify
./mvnw -B -pl services/detector-service spring-boot:run
```

Expected (verified by integration tests): each scenario creates the expected problem row; a
redelivered event creates nothing new; a malformed message is rejected straight to
`detector.events.dlq` (no requeue loop); a transient failure is retried 3 times in total, then
republished to the DLQ with exception/original-exchange headers and counted under
`instanceguard.dlq.messages{reason="retries_exhausted"}`. Non-retryable failures are rejected
directly (`reason="non_retryable"`).

### Phase 4 — Problem API, auth, resilience ✅

```bash
./mvnw -B -pl services/problem-api -am verify
./mvnw -B -pl services/problem-api spring-boot:run
# Login (seeded users from .env)
curl -s http://localhost:8083/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<SEED_ADMIN_PASSWORD>"}'
# List problems
curl -s 'http://localhost:8083/api/v1/problems?status=OPEN&severity=HIGH&page=0&size=20&sort=lastSeenAt,desc' \
  -H "Authorization: Bearer $ADMIN_TOKEN"
# Resolve with optimistic locking
curl -s -X PATCH http://localhost:8083/api/v1/problems/<id>/status \
  -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -H 'If-Match: "<version>"' -d '{"status":"RESOLVED","note":"Patched sshd config"}'
```

Expected (verified by `ProblemApiIntegrationTest`, `InstanceClientResilienceTest`, and
`TokenClaimsValidatorTest`): login returns a signed JWT with `iss/sub/uid/role/iat/exp`; the
security matrix returns `401 UNAUTHORIZED` (no/bad/expired token) and `403 FORBIDDEN`
(AGENT on read endpoints, VIEWER on status change) as `application/problem+json`; bad credentials
get `401 INVALID_CREDENTIALS`; list filters/sort/pagination and invalid-parameter `400` errors
work; detail joins rule copy + evidence + transitions and enriches the instance from
ingestion-service (token relayed), degrading to `"instance": null, "instanceLookupDegraded": true`
on timeout/5xx/open circuit while staying `200`; status changes require `If-Match` (missing
`428`, malformed `400`, stale `412` with `currentVersion`), reject non-OPEN problems with `409`,
and exactly one of two concurrent PATCHes at the same version wins; stats and rules respond;
`/actuator/health/liveness`, `/readiness`, and `/actuator/prometheus` (
`instanceguard_instance_lookup_seconds_count`, `resilience4j_circuitbreaker*`,
`resilience4j_retry*`) work without authentication.

### Phase 5 — Dashboard (claymorphism)

- [x] Scaffold Vite + React 19 + TS strict + Tailwind 4 + Router + TanStack Query + Recharts; ESLint/Prettier; theme tokens and clay utilities; fonts bundled
- [x] API layer, auth context (sessionStorage token, 401 handling), protected routes, role hook
- [x] Login page, app shell, toasts
- [x] Problems page: summary cards, severity chart, filter bar (URL state), table, pagination, sorting, loading/empty/error, background refetch, responsive collapse
- [x] Detail page: clay cards, evidence viewer, instance card/degraded state, transitions timeline, ADMIN resolve/dismiss dialog with note and `If-Match`
- [x] Vitest + RTL + MSW tests; a11y checks (labels, focus, contrast) and keyboard pass
- [x] Dockerfile (build → nginx) and dev proxy config
- [x] **Exit:** lint/typecheck/test/build green; usable against local stack; screenshots for README

```bash
cd dashboard
npm ci
npm run dev          # Vite dev server with /api proxy
npm run lint && npm run typecheck && npm run test && npm run build
```

Expected: login as admin/viewer, filter and paginate problems, severity chart and summary cards
populate from `/problems/stats`, detail page shows evidence/timeline/instance, ADMIN can
resolve/dismiss, VIEWER cannot.

### Phase 6 — Full stack & observability (pending)

```bash
cp .env.example .env
make up              # build + start postgres, rabbitmq, migrate, 3 services, dashboard/gateway
make demo            # simulator: registers instances, triggers all 5 rules, healthy + invalid events
make smoke           # HTTP assertions against the running stack
make logs
make down
docker compose --profile observability up -d   # Prometheus :9090, Grafana :3000 (admin password in .env)
```

Expected: `http://localhost:8080` shows the claymorphism dashboard; `make smoke` exits 0;
Prometheus targets for the three services are UP and Grafana shows events processed, failures, and
problems by severity.

### Phase 7 — CI/CD & cloud (pending)

Push reviewed commits to GitHub → Actions runs backend, frontend, multi-arch image build, and
compose smoke. Then follow sections 4–7 below.

---

## 4. OCI Always Free — what you need

Before the deployment session, the owner arranges:

| Item | Notes |
|---|---|
| OCI tenancy | Any Always Free-eligible tenancy. Home region matters: Ampere A1 capacity is often exhausted in busy regions. Try `ap-mumbai-1`, `ap-hyderabad-1`, `ap-singapore-1`, `eu-frankfurt-1`, `us-ashburn-1`, or a nearby region. |
| OCI Console access | Easiest: owner follows console steps with agent guidance. Alternatively create an API signing key (profile in `~/.oci/config`) — never share the account password or private key. |
| SSH key pair | `ssh-keygen -t ed25519 -C "instanceguard" -f ~/.ssh/instanceguard`; upload the `.pub` to OCI, keep the private key local / in GitHub Secrets. |
| Domain (optional) | A domain with an A record pointing to the VM's public IP for Caddy + Let's Encrypt. Without one, use `<ip-with-dashes>.sslip.io`. |
| GitHub push + Actions | `gh auth login` (currently token invalid), push `main`, set Actions secrets `OCI_HOST`, `OCI_USER`, `OCI_SSH_KEY`. |

Always Free allowances used: Ampere A1 compute (up to 4 OCPU / 24 GB RAM total — a 1 OCPU / 6 GB
VM is plenty and leaves room), boot volume within the 200 GB block-volume total (50 GB is enough),
10 TB/month outbound traffic, VCN + public IP. Notes:

- **Ampere A1 capacity**: if creating the instance fails with "Out of host capacity", retry later,
  try another availability domain, or a smaller OCPU count. This is normal for free A1 shapes.
- **Idle reclamation**: Oracle may reclaim idle Always Free compute instances; upgrading the
  tenancy to Pay As You Go keeps Always Free resources free and avoids idle reclamation. Optional,
  owner's call.
- OCI has **no Always Free managed PostgreSQL or RabbitMQ**; self-hosting both as containers on
  the VM is the right fit. Autonomous Database is Oracle DB, not PostgreSQL.

---

## 5. OCI provisioning runbook (Phase 7)

Exact scripts live in `deploy/oci/` once created; these are the console-level steps.

### 5.1 Network (VCN)

1. Create a VCN (e.g. `instanceguard-vcn`, CIDR `10.0.0.0/16`) with a public subnet.
2. Internet Gateway attached; route table `0.0.0.0/0` → Internet Gateway.
3. **Security List / NSG** ingress rules:
   - TCP 80 from `0.0.0.0/0` (ACME HTTP-01 + redirect to HTTPS)
   - TCP 443 from `0.0.0.0/0`
   - TCP 22 from **your public IP only** (`curl -s ifconfig.me` → `x.x.x.x/32`), not the world
4. Do **not** open 5432, 5672, 15672, 8081–8083.

### 5.2 Compute instance

1. Compute → Instances → Create instance.
2. Image: **Ubuntu 24.04** (minimal or standard). Shape: **Ampere A1 Flex**, 1 OCPU / 6 GB
   (or 2 OCPU / 12 GB if you want Grafana on the same VM).
3. Boot volume: 50 GB.
4. Add your public SSH key (`~/.ssh/instanceguard.pub`).
5. Advanced options → Management → **cloud-init script**: paste
   `deploy/oci/cloud-init.yml` (Phase 7) or this equivalent inline script:

```bash
#!/bin/bash
set -euo pipefail
# Swap (safety net for JVMs + Postgres + RabbitMQ)
fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
# Docker Engine + Compose plugin from Docker's official repository
install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] \
  https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
  > /etc/apt/sources.list.d/docker.list
apt-get update && apt-get install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
usermod -aG docker ubuntu
systemctl enable --now docker
mkdir -p /opt/instanceguard && chown ubuntu:ubuntu /opt/instanceguard
# Unattended security upgrades
apt-get install -y unattended-upgrades && dpkg-reconfigure -plow unattended-upgrades || true
```

> Docker manages its own iptables rules and bypasses ufw. Never publish Postgres/RabbitMQ/app
> ports on the VM: `compose.prod.yml` publishes only the gateway (80/443). The OCI Security List
> is the outer perimeter; host binding is the inner one.

### 5.3 First login checks

```bash
ssh -i ~/.ssh/instanceguard ubuntu@<VM_PUBLIC_IP>
docker --version && docker compose version
free -h && df -h /
```

### 5.4 Server layout

```
/opt/instanceguard/
├── docker-compose.yml          # from repo (dev topology, used as base)
├── compose.prod.yml            # production override (no host ports except gateway, restart, limits)
├── Caddyfile                   # TLS + reverse proxy to gateway / problem-api
├── .env                        # chmod 600, never committed
└── (optional) backups/         # pg_dump output, rotation
```

Images live in GHCR: `ghcr.io/<owner>/<repo>/ingestion-service`, `.../detector-service`,
`.../problem-api`, `.../dashboard`. CI pushes multi-arch (`linux/amd64`, `linux/arm64`) on pushes
to `main` and tags `v*`; the VM is `linux/arm64`, so multi-arch is mandatory.

---

## 6. Deploying

### Path A — GitHub Actions (recommended)

1. Repository → Settings → Secrets and variables → Actions:
   - `OCI_HOST` — VM public IP or hostname
   - `OCI_USER` — `ubuntu`
   - `OCI_SSH_KEY` — private key (`~/.ssh/instanceguard`) used by the deploy job
2. Push to `main` (or create a `v*` tag) → `ci.yml` builds/tests/pushes images →
   `deploy.yml` (manual `workflow_dispatch` or tag) SSHs to the VM:
   `cd /opt/instanceguard && docker compose -f docker-compose.yml -f compose.prod.yml pull && docker compose ... up -d --remove-orphans`
   then runs a health/smoke check.
3. First-time provisioning of `/opt/instanceguard` files is done once manually (SCP the compose
   files + `.env`).

### Path B — Manual deploy from the laptop

```bash
# GHCR login for private packages (public packages need no auth to pull)
echo "$GHCR_PAT" | docker login ghcr.io -u <github-user> --password-stdin
scp -i ~/.ssh/instanceguard docker-compose.yml deploy/oci/compose.prod.yml \
    deploy/oci/Caddyfile ubuntu@<VM_IP>:/opt/instanceguard/
scp -i ~/.ssh/instanceguard .env ubuntu@<VM_IP>:/opt/instanceguard/.env   # then chmod 600 on server
ssh -i ~/.ssh/instanceguard ubuntu@<VM_IP> \
  'cd /opt/instanceguard && chmod 600 .env && docker compose -f docker-compose.yml -f compose.prod.yml up -d --wait'
```

### TLS with Caddy

- **With a domain**: create an A record `instanceguard.example.com → <VM_IP>`. `Caddyfile`
  obtains and renews Let's Encrypt certificates automatically. Set `DOMAIN` and `ACME_EMAIL` in
  `.env`.
- **Without a domain**: use `<dashed-ip>.sslip.io` (e.g. `203-0-113-10.sslip.io`), which resolves
  to the IP and works with Let's Encrypt HTTP-01. Set `DOMAIN` to that hostname. No DNS setup
  needed, but the name changes if the VM IP changes.
- Caddy proxies HTTPS → nginx gateway container (`/` static SPA, `/api` → problem-api:8083).
  Only Caddy binds 80/443 on the host.

---

## 7. Operations runbook

### Health & logs

```bash
cd /opt/instanceguard
COMPOSE="docker compose -f docker-compose.yml -f compose.prod.yml"
$COMPOSE ps
$COMPOSE logs -f --tail=200 detector-service
curl -fsS https://$DOMAIN/api/v1/actuator/health/readiness    # if actuator exposed through gateway; otherwise from inside
$COMPOSE exec problem-api curl -fsS http://localhost:8083/actuator/health/readiness
```

### Update / rollback

```bash
# Update to the newest images (after CI pushed them)
$COMPOSE pull && $COMPOSE up -d --remove-orphans
# Roll back: pin image tags in .env (IMAGE_TAG=<previous tag>) and re-run up -d
```

### Backup & restore (PostgreSQL)

```bash
# Backup (cron daily via deploy/oci/backup.sh; keeps 7 rotated dumps)
$COMPOSE exec -T postgres pg_dump -U "$POSTGRES_USER" -Fc "$POSTGRES_DB" > backups/backup-$(date +%F).dump
# Restore (into a fresh volume / after recreating the postgres container)
$COMPOSE stop ingestion-service detector-service problem-api
$COMPOSE exec -T postgres pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists < backups/backup-<date>.dump
$COMPOSE start problem-api ingestion-service detector-service
```

### Dead-letter queue

- Inspect in RabbitMQ management UI (local only) or CLI inside the container:
  `docker compose exec rabbitmq rabbitmqctl list_queues name messages`.
- `scripts/dlq-replay.sh` (Phase 6/8) lists DLQ messages via the management HTTP API and republishes
  selected messages to `instanceguard.events` after the underlying bug is fixed.
- Fix causes first; never blindly replay poison messages.

### Secrets rotation

- `JWT_SECRET`: generate a new secret with `openssl rand -base64 48`, update `.env`, restart
  `problem-api`, `ingestion-service`, `detector-service` (all existing tokens become invalid;
  users log in again). No data migration needed.
- `POSTGRES_PASSWORD` / `RABBITMQ_PASSWORD`: change inside the service and `.env` together; for
  Postgres use `ALTER ROLE ... PASSWORD` inside `psql`, then restart dependent services.
- Seeded user passwords: change `SEED_*` env values for fresh environments; seeded rows are only
  created when `auth.users` is empty. Existing users are updated by a small admin script/endpoint
  (stretch) or SQL with a BCrypt hash.

### Updating the VM

```bash
sudo apt-get update && sudo apt-get upgrade -y     # unattended-upgrades handles security patches
```

---

## 8. Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| Instance create fails: "Out of host capacity" | A1 capacity shortage in that region/AD. Retry later, try another AD/region, or try 1 OCPU. |
| `exec format error` in container logs on OCI | Image built only for amd64; ensure CI builds `linux/amd64,linux/arm64`. |
| Let's Encrypt certificate fails with sslip.io | Ensure port 80 is reachable from the internet (OCI security list + no host firewall blocking), wait for DNS propagation, check Caddy logs. |
| `make up` hangs waiting for health | Check `docker compose ps` / logs; usually migrations failed (DB credentials mismatch) or a service can't connect to RabbitMQ. |
| Postgres container exits on startup | Volume from an old major version or wrong `POSTGRES_PASSWORD` on an existing volume. For local dev: `make reset` (removes volumes). In prod never delete volumes without a backup. |
| 401 after login | Token expired (`JWT_TTL`) or `JWT_SECRET` differs between services; restart all services with the same `.env`. |
| Problem detail shows instance unavailable | Ingestion down/slow: circuit breaker fallback is working by design; check ingestion health and `/actuator/prometheus` breaker metrics. |
| RabbitMQ management UI unreachable locally | Port 15672 is published in dev compose only; check `RABBITMQ_MANAGEMENT_HOST_PORT`. |
| Out of memory on the VM | Use a 2 GB swap file (cloud-init), lower JVM heap via `JAVA_TOOL_OPTIONS=-Xmx256m` in compose, or run on 2 OCPU / 12 GB A1. |

---

## 9. Current status snapshot

| Phase | Status | Notes |
|---|---|---|
| 0 — Foundations | ✅ Complete | Wrapper, parent POM, 5 modules, contracts + 8 tests, docs, ADRs, `.env.example`, minimal service apps |
| 1 — Data & infra | ✅ Complete | Compose dev infra (`postgres`, `rabbitmq`), Flyway schema + 5 seeded rules, migration tests, `docs/architecture.md` |
| 2 — Ingestion | ✅ Complete | Outbox + relay, instance/event endpoints, validation, security matrix, metrics, Testcontainers tests |
| 3 — Detector | ✅ Complete | RabbitMQ topology + DLQ, retry policy, 5 rules, idempotent processor, sliding window, metrics, Testcontainers tests |
| 4 — Problem API | ✅ Complete | Auth (JWT + BCrypt + seeding), read API + filters/stats/rules, optimistic-locked transitions, resilient instance lookup, RFC 9457 errors, `docs/api.md` + OpenAPI, tests |
| 5–6 | Next | Dashboard (claymorphism), simulator + full compose/observability |
| 7 — OCI | Pending | Requires owner's OCI tenancy, `gh auth login`, optional domain |

Last updated: 2026-12-20 (Phase 4).
