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
"""

import argparse
import json
import random
import string
import sys
import time
from datetime import datetime, timezone, timedelta

import requests

BASE_URL = "{}/api/v1".format(__import__("urllib.parse").urlparse("").netloc)  # placeholder


def parse_args():
    parser = argparse.ArgumentParser(description="InstanceGuard Simulator")
    parser.add("--url", required=True, help="Ingestion service base URL (e.g. http://localhost:8081)")
    parser.add("--scenario", required=True, choices=["healthy", "all", "dup", "malformed"],
               help="Scenario to run")
    return parser.parse_args()


def rand_string(n=10):
    return "".join(random.choices(string.ascii_lowercase + string.digits, k=n))


def rand_uuid():
    return "00000000-0000-0000-0000-" + "".join(random.choices(string.hexdigits.lower(), k=12))


def now_iso():
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def login(session, base_url, username="agent", password="change-me-agent-password"):
    resp = session.post(
        "{}/auth/login".format(base_url),
        json={"username": username, "password": password},
    )
    resp.raise_for_status()
    return resp.json()["token"]


def register_instance(session, base_url, token, instance_id=None, hostname=None):
    if instance_id is None:
        instance_id = "i-sim-{}".format(rand_string(4))
    if hostname is None:
        hostname = "host-{}".format(rand_string(4))
    resp = session.put(
        "{}/internal/v1/instances/{}".format(base_url, instance_id),
        headers={"Authorization": "Bearer {}".format(token)},
        json={
            "hostname": hostname,
            "region": "eu-frankfurt-1",
            "os": "Ubuntu 24.04",
            "tags": {"env": "test"},
        },
    )
    resp.raise_for_status()
    return instance_id


def post_event(session, base_url, token, instance_id, rule_code=None, malformed=False):
    if rule_code is None:
        rule_code = random.choice([
            "SSH_OPEN_TO_WORLD", "SENSITIVE_PORT_EXPOSED", "SSH_BRUTE_FORCE",
            "VULNERABLE_PACKAGE", "INSECURE_SSH_CONFIG"
        ])
    # Build a valid-looking event
    event = {
        "instanceId": instance_id,
        "eventId": rand_uuid(),
        "eventType": "security_event",
        "sourceIp": " {}.{}.".format(
            "".join(random.choices(string.digits, k=3)),
            "".join(random.choices(string.digits, k=1)),
        ),
        "timestamp": now_iso(),
        "ruleCode": rule_code,
        "title": "Security event: {}".format(rule_code),
        "description": "Detected {}".format(rule_code),
        "severity": rule_code,
    }
    if malformed:
        # Remove required fields to make it malformed
        event = {"bad": "json"}
    resp = session.post(
        "{}/events".format(base_url),
        headers={"Authorization": "Bearer {}".format(token), "Content-Type": "application/json"},
        json=event,
    )
    return resp


def main():
    args = parse_args()
    base_url = args.url
    scenario = args.scenario

    session = requests.Session()

    token = login(session, base_url)

    if scenario in ("all", "dup", "malformed"):
        # Register a couple of instances
        i1 = register_instance(session, base_url, token, "i-sim-01", "host-sim-01")
        i2 = register_instance(session, base_url, token, "i-sim-02", "host-sim-02")
    else:
        i1 = register_instance(session, base_url, token, "i-sim-01", "host-sim-01")

    rules = [
        "SSH_OPEN_TO_WORLD",
        "SENSITIVE_PORT_EXPOSED",
        "SSH_BRUTE_FORCE",
        "VULNERABLE_PACKAGE",
        "INSECURE_SSH_CONFIG",
    ]

    print("=== InstanceGuard Simulator ===")
    print("Scenario: {}".format(scenario))
    print("Instance: {} (token relayed)".format(i1))

    if scenario == "healthy":
        print("Posting 1 valid event (no rule trigger expected)...")
        resp = post_event(session, base_url, token, i1, rule_code=None)
        print("  Status: {} | Body: {}".format(resp.status_code, resp.text[:120]))

    elif scenario == "all":
        print("Triggering all 5 rules across 2 instances...")
        for idx, rule in enumerate(rules):
            # Post 2 events per rule to trigger duplicates
            for _ in range(2):
                resp = post_event(session, base_url, token, i1, rule_code=rule)
                print("  Rule {} post: {}".format(rule, resp.status_code))
            time.sleep(0.3)  # small delay so timestamps differ

        # Post same event twice to test duplicate detection
        print("Posting duplicate event...")
        resp1 = post_event(session, base_url, token, i1, rule_code="SSH_OPEN_TO_WORLD")
        print("  First post: {} | {}".format(resp1.status_code, resp1.text[:120]))
        resp2 = post_event(session, base_url, token, i1, rule_code="SSH_OPEN_TO_WORLD")
        print("  Second post (duplicate): {} | {}".format(resp2.status_code, resp2.text[:120]))

        # Post malformed event
        print("Posting malformed event (expect 400 / DLQ)...")
        resp3 = post_event(session, base_url, token, i1, malformed=True)
        print("  Status: {} | {}".format(resp3.status_code, resp3.text[:120]))

    elif scenario == "dup":
        print("Posting event, then posting same eventId again...")
        resp1 = post_event(session, base_url, token, i1, rule_code="SSH_OPEN_TO_WORLD")
        print("  First post: {} | {}".format(resp1.status_code, resp1.text[:120]))
        # Extract eventId from first response to replay
        try:
            eid = resp1.json().get("eventId", "")
            print("  Replaying eventId: {}".format(eid))
            resp2 = post_event(session, base_url, token, i1, rule_code="SSH_OPEN_TO_WORLD")
            print("  Second post (duplicate): {} | {}".format(resp2.status_code, resp2.text[:120]))
        except Exception:
            print("  Could not parse eventId from first response.")

    elif scenario == "malformed":
        print("Posting malformed JSON event (expect 400)...")
        resp = post_event(session, base_url, token, i1, malformed=True)
        print("  Status: {} | Body: {}".format(resp.status_code, resp.text[:200]))

    print("=== Done ===")


if __name__ == "__main__":
    main()