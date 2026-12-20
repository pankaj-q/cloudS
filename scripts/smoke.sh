#!/usr/bin/env bash
# Smoke test script for InstanceGuard (Phase 6)
# Asserts the running Docker Compose stack is healthy and APIs respond correctly.

set -euo pipefail

BASE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
INGESTION_PORT="${INGESTION_PORT:-8083}"
PROBLEM_API_PORT="${PROBLEM_API_PORT:-8083}"
VIEWER_TOKEN="${VIEWER_TOKEN:-}"
ADMIN_TOKEN="${ADMIN_TOKEN:-}"

# Helper: get a viewer token if not provided
get_viewer_token() {
    if [[ -n "$VIEWER_TOKEN" ]]; then
        echo "$VIEWER_TOKEN"
        return
    fi
    # Try logging in
    RESP=$(curl -s -X POST "http://localhost:${PROBLEM_API_PORT}/api/v1/auth/login" \
        -H "Content-Type: application/json" \
        -d '{"username":"viewer","password":"change-me-viewer-password"}')
    VIEWER_TOKEN=$(echo "$RESP" | python3 -c "import sys,json; print(json.load(sys.stdin)['token'])" 2>/dev/null) || true
    echo "$VIEWER_TOKEN"
}

# Helper: get an admin token if not provided
get_admin_token() {
    if [[ -n "$ADMIN_TOKEN" ]]; then
        echo "$ADMIN_TOKEN"
        return
    fi
    RESP=$(curl -s -X POST "http://localhost:${PROBLEM_API_PORT}/api/v1/auth/login" \
        -H "Content-Type: application/json" \
        -d '{"username":"admin","password":"change-me-admin-password"}')
    ADMIN_TOKEN=$(echo "$RESP" | python3 -c "import sys,json; print(json.load(sys.stdin)['token'])" 2>/dev/null) || true
    echo "$ADMIN_TOKEN"
}

TOKEN_VIEWER=$(get_viewer_token)
TOKEN_ADMIN=$(get_admin_token)

if [[ -z "$TOKEN_VIEWER" || -z "$TOKEN_ADMIN" ]]; then
    echo "FAIL: Could not obtain authentication tokens. Ensure the stack is up and .env is configured."
    exit 1
fi

pass=0
fail=0

check() {
    local desc="$1" curl_args="$2" expected_status="$3"
    local actual
    actual=$(curl -s -o /dev/null -w "%{http_code}" $curl_args)
    if [[ "$actual" == "$expected_status" ]]; then
        echo "  PASS: $desc (status $actual)"
        pass=$((pass+1))
    else
        echo "  FAIL: $desc (expected $expected_status, got $actual)"
        fail=$((fail+1))
    fi
}

echo "=== InstanceGuard Smoke Tests ==="
echo "Viewer token: ${TOKEN_VIEWER:0:10}..."
echo "Admin token:  ${TOKEN_ADMIN:0:10}..."
echo ""

# 1. Health checks
echo "1. Health probes"
check "liveness" " -s http://localhost:${PROBLEM_API_PORT}/actuator/health/liveness" "200"
check "readiness" " -s http://localhost:${PROBLEM_API_PORT}/actuator/health/readiness" "200"

# 2. Prometheus metrics scrape
echo "2. Prometheus scrape"
check "prometheus" " -s http://localhost:${PROBLEM_API_PORT}/actuator/prometheus" "200"

# 3. List problems (VIEWER)
echo "3. Problem list (VIEWER)"
check "list-problems-viewer" " -s -H \"Authorization: Bearer $TOKEN_VIEWER\" \"http://localhost:${PROBLEM_API_PORT}/api/v1/problems?status=OPEN&severity=HIGH&page=0&size=5\" " "200"

# 4. Stats (VIEWER)
echo "4. Stats (VIEWER)"
check "stats-viewer" " -s -H \"Authorization: Bearer $TOKEN_VIEWER\" \"http://localhost:${PROBLEM_API_PORT}/api/v1/problems/stats\" " "200"

# 5. Rules (VIEWER)
echo "5. Rules (VIEWER)"
check "rules-viewer" " -s -H \"Authorization: Bearer $TOKEN_VIEWER\" \"http://localhost:${PROBLEM_API_PORT}/api/v1/rules\" " "200"

# 6. If-Match missing -> 428 (Admin)
echo "6. If-Match missing -> 428"
check "if-match-missing-428" " -X PATCH -s -H \"Authorization: Bearer $TOKEN_ADMIN\" -H \"Content-Type: application/json\" -d '{"status":"RESOLVED"}' "http://localhost:${PROBLEM_API_PORT}/api/v1/problems/fake-id/status" "428" || echo "  SKIP: requires a real problem ID"

# 7. VIEWER gets 403 on status change
echo "7. VIEWER gets 403 on status change"
check "viewer-403-status" " -X PATCH -s -H \"Authorization: Bearer $TOKEN_VIEWER\" -H \"If-Match: \\\"0\\\"\" -H \"Content-Type: application/json\" -d '{"status":"RESOLVED"}' "http://localhost:${PROBLEM_API_PORT}/api/v1/problems/fake-id/status" "403" || echo "  SKIP: requires a real problem ID"

echo ""
echo "=== Results ==="
echo "Passed: $pass"
echo "Failed: $fail"

if [[ "$fail" -gt 0 ]]; then
    echo "SMOKE TESTS FAILED"
    exit 1
else
    echo "SMOKE TESTS PASSED"
    exit 0
fi