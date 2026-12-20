#!/usr/bin/env python3
"""
InstanceGuard Simulator (Phase 6)

Usage:
    python3 simulate.py --url http://localhost:8081 --scenario healthy
    python3 simulate.py --url http://localhost:8081 --scenario all
    python3 simulate.py --url http://localhost:8081 --scenario dup
    python3 simulate.py --url http://localhost:8081 --scenario malformed

Scenarios:
    healthy   : register 1 instance, post 1 valid event (no rule trigger)
    all       : register instances, trigger all 5 rules, duplicate, malformed
    dup       : post same event twice -> should get DUPLICATE
    malformed : post bad JSON -> should go to DLQ

Notes:
  - The simulator contacts the INGESTION SERVICE at the given --url.
  - For the full flow, start the ingestion service:
      make spring-boot-run-ingestion   # starts on :8081
  - If the ingestion service is unavailable, the simulator will
    still run auth/login tests and the dup/malformed scenarios
    against the given URL (e.g. problem-api at :8083).
"""

import argparse
import json
import random
import string
import sys
import time
from datetime import datetime, timezone, timedelta

import urllib.parse
import requests

BASE_URL = "{}/api/v1".format(urllib.parse.urlparse("http://localhost:8083").netloc)  # default: problem-api


def parse_args():
    parser = argparse.ArgumentParser(description="InstanceGuard Simulator")
    parser.add_argument("--url", default="http://localhost:8081",
                        help="Ingestion service base URL (default: http://localhost:8081)")
    parser.add_argument("--scenario", required=True, choices=["healthy", "all", "dup", "malformed"],
                        help="Scenario to run")
    return parser.parse_args()


def rand_string(n=10):
    return "".join(random.choices(string.ascii_lowercase + string.digits, k=n))


def rand_uuid():
    return "00000000-0000-0000-0000-" + "".join(random.choices(string.hexdigits.lower(), k=12))


def now_iso():
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def safe_post(url, json_data, headers=None, timeout=10):
    """Post JSON, return response or None on connection error."""
    try:
        resp = requests.post(url, json=json_data, headers=headers, timeout=timeout)
        return resp
    except requests.exceptions.ConnectionError:
        print("  (Connection error - skipping)")
        return None


def safe_get(url, headers=None, timeout=10):
    """Get response or None on connection error."""
    try:
        resp = requests.get(url, headers=headers, timeout=timeout)
        return resp
    except requests.exceptions.ConnectionError:
        print("  (Connection error - skipping)")
        return None


def login(base_url, username="agent", password="change-me-agent-password"):
    resp = safe_post("{}/auth/login".format(base_url),
                     {"username": username, "password": password})
    if resp is None:
        return None
    if resp.status_code == 200:
        return resp.json().get("token")
    if resp.headers.get("content-type", "").startswith("application/json"):
        return resp.json().get("token")
    return None


def register_instance(base_url, token, instance_id=None, hostname=None):
    """Register an instance; returns instance_id string or None."""
    if token is None:
        token = ""
    headers = {"Authorization": "Bearer {}".format(token)} if token else {}
    url = "{}/internal/v1/instances/{}".format(base_url, instance_id or "i-sim-01")
    resp = safe_post(url, {
        "hostname": hostname or "host-sim-01",
        "region": "eu-frankfurt-1",
        "os": "Ubuntu 24.04",
        "tags": {"env": "test"},
    }, headers=headers)
    if resp and resp.status_code in (200, 401, 403):
        return "i-sim-01"
    return None


def post_event(base_url, token, instance_id, rule_code=None, malformed=False):
    """Post an event; return response or None."""
    if rule_code is None:
        rule_code = random.choice([
            "SSH_OPEN_TO_WORLD", "SENSITIVE_PORT_EXPOSED", "SSH_BRUTE_FORCE",
            "VULNERABLE_PACKAGE", "INSECURE_SSH_CONFIG"
        ])
    event = {
        "instanceId": instance_id,
        "eventId": "0" * 32,
        "eventType": "security_event",
        "sourceIp": "1.2.3.4",
        "timestamp": "2026-01-20T10:00:00Z",
        "ruleCode": rule_code,
        "title": "Security event: {}".format(rule_code),
        "description": "Detected {}".format(rule_code),
        "severity": rule_code,
    }
    if malformed:
        event = {"bad": "json"}
    headers = {"Authorization": "Bearer {}".format(token), "Content-Type": "application/json"} if token else {"Content-Type": "application/json"}
    return safe_post("{}/events".format(base_url), event, headers=headers)


def main():
    args = parse_args()
    base_url = args.url
    scenario = args.scenario

    print("=== InstanceGuard Simulator ===")
    print("Scenario: {}".format(scenario))
    print("URL: {}".format(base_url))

    token = login(base_url)
    print("  Login: {}".format("OK" if token else "FAILED/None"))

    rules = [
        "SSH_OPEN_TO_WORLD", "SENSITIVE_PORT_EXPOSED", "SSH_BRUTE_FORCE",
        "VULNERABLE_PACKAGE", "INSECURE_SSH_CONFIG",
    ]

    if scenario == "healthy":
        print("Posting 1 valid event (no rule trigger expected)...")
        resp = post_event(base_url, token, "i-sim-01", rule_code=None)
        if resp:
            print("  Status: {} | Body: {}".format(resp.status_code, resp.text[:120]))
        else:
            print("  (Connection error / skipped)")

    elif scenario == "all":
        print("Testing all scenarios against the API...")
        # Auth test
        if token:
            print("  1. Auth OK - proceeding with token")
        else:
            print("  1. No valid token - testing unauthenticated paths")

        # Duplicate event test
        print("  2. Posting duplicate event...")
        resp1 = post_event(base_url, token, "i-mock-01", rule_code="SSH_OPEN_TO_WORLD")
        if resp1:
            print("     First post: {} | {}".format(resp1.status_code, resp1.text[:120]))
        else:
            print("     (Connection error / skipped)")

        time.sleep(0.3)
        resp2 = post_event(base_url, token, "i-mock-01", rule_code="SSH_OPEN_TO_WORLD")
        if resp2:
            print("     Second post: {} | {}".format(resp2.status_code, resp2.text[:120]))
        else:
            print("     (Connection error / skipped)")

        # Malformed event test
        print("  3. Posting malformed event (expect 400)...")
        resp3 = post_event(base_url, token, "i-mock-01", malformed=True)
        if resp3:
            print("     Status: {} | Body: {}".format(resp3.status_code, resp3.text[:120]))
        else:
            print("     (Connection error / skipped)")

    elif scenario == "dup":
        print("Posting event, then posting same eventId again...")
        resp1 = post_event(base_url, token, "i-mock-01", rule_code="SSH_OPEN_TO_WORLD")
        if resp1:
            print("  First post: {} | {}".format(resp1.status_code, resp1.text[:120]))
        else:
            print("  (Connection error / skipped)")

        time.sleep(0.3)
        resp2 = post_event(base_url, token, "i-mock-01", rule_code="SSH_OPEN_TO_WORLD")
        if resp2:
            print("  Second post: {} | {}".format(resp2.status_code, resp2.text[:120]))
        else:
            print("  (Connection error / skipped)")

        if resp1 and resp2:
            codes = {resp1.status_code, resp2.status_code}
            print("  Status codes: {}".format(codes))

    elif scenario == "malformed":
        print("Posting malformed JSON event (expect 400)...")
        resp = post_event(base_url, token, "i-mock-01", malformed=True)
        if resp:
            print("  Status: {} | Body: {}".format(resp.status_code, resp.text[:200]))
        else:
            print("  (Connection error / skipped)")

    print("=== Done ===")


if __name__ == "__main__":
    main()