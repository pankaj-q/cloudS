-- Detector rule catalogue. Titles, descriptions, remediation guidance, default severities, and the
-- enabled switch are configuration; rule evaluation logic lives in detector-service strategies
-- keyed by the same RuleCode values. ON CONFLICT keeps the seed safe against manual re-runs.

INSERT INTO detector.rules (code, title, description, remediation, default_severity, enabled)
VALUES
    (
        'SSH_OPEN_TO_WORLD',
        'SSH open to the world',
        'The instance exposes SSH (port 22) to the entire internet (0.0.0.0/0 or ::/0).',
        'Restrict port 22 to trusted CIDR ranges, or place SSH behind a bastion host or VPN. Disable password authentication.',
        'CRITICAL',
        TRUE
    ),
    (
        'SENSITIVE_PORT_EXPOSED',
        'Sensitive port exposed to the world',
        'A management or database port (RDP 3389, MySQL 3306, PostgreSQL 5432, Redis 6379, MongoDB 27017) is reachable from the internet.',
        'Remove the public ingress rule and reach the service through a private network, VPN, or bastion host.',
        'HIGH',
        TRUE
    ),
    (
        'SSH_BRUTE_FORCE',
        'SSH brute-force attempt',
        'Five or more failed SSH logins were observed from the same source IP within a 60 second window.',
        'Block the source IP at the firewall or security list, require key-based authentication, and consider fail2ban or MFA.',
        'HIGH',
        TRUE
    ),
    (
        'VULNERABLE_PACKAGE',
        'Vulnerable package installed',
        'An installed package version is affected by a high or critical severity CVE.',
        'Upgrade the package to the latest patched version and restart dependent services as needed.',
        'HIGH',
        TRUE
    ),
    (
        'INSECURE_SSH_CONFIG',
        'Insecure SSH configuration',
        'The SSH daemon permits root login or password authentication, increasing the impact of credential attacks.',
        'Set PermitRootLogin no and PasswordAuthentication no in /etc/ssh/sshd_config, then reload sshd.',
        'MEDIUM',
        TRUE
    )
ON CONFLICT (code) DO NOTHING;
