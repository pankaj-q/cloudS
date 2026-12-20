package com.instanceguard.detector.rules;

import com.instanceguard.contracts.event.AuthLogEvent;
import com.instanceguard.contracts.event.AuthLogPayload;
import com.instanceguard.contracts.event.AuthService;
import com.instanceguard.contracts.event.ConfigSnapshotEvent;
import com.instanceguard.contracts.event.ConfigSnapshotPayload;
import com.instanceguard.contracts.event.EventSchema;
import com.instanceguard.contracts.event.InstalledPackage;
import com.instanceguard.contracts.event.PackageInventoryEvent;
import com.instanceguard.contracts.event.PackageInventoryPayload;
import com.instanceguard.contracts.event.PortExposure;
import com.instanceguard.contracts.event.PortScanEvent;
import com.instanceguard.contracts.event.PortScanPayload;
import com.instanceguard.contracts.event.SecurityEvent;
import com.instanceguard.contracts.event.SecurityEventType;
import com.instanceguard.contracts.event.TransportProtocol;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import com.instanceguard.detector.config.DetectorProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Table-driven unit tests for all five detector rules and their boundary conditions. */
class DetectorRulesTest {

    private static final Instant T0 = Instant.parse("2026-12-20T10:00:00Z");
    private static final String INSTANCE = "i-rule-test";

    private final DetectorProperties properties = DetectorProperties.defaults();

    // ── SSH_OPEN_TO_WORLD ──────────────────────────────────────────────────

    @Test
    void sshOpenToWorldMatchesPort22ReachableFromAnyIpv4OrIpv6Address() {
        SshOpenToWorldRule rule = new SshOpenToWorldRule();
        RuleContext context = context(RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL);

        for (String cidr : List.of("0.0.0.0/0", " ::/0 ", "0.0.0.0/0")) {
            SecurityEvent event = portScan(T0, new PortExposure(22, TransportProtocol.TCP, cidr));
            List<DetectedProblem> findings = rule.evaluate(event, context);
            assertThat(findings).hasSize(1);
            DetectedProblem finding = findings.getFirst();
            assertThat(finding.ruleCode()).isEqualTo(RuleCode.SSH_OPEN_TO_WORLD);
            assertThat(finding.dedupeKey()).isEqualTo("port:22");
            assertThat(finding.severity()).isEqualTo(Severity.CRITICAL);
            assertThat(finding.seenAt()).isEqualTo(T0);
            assertThat(finding.evidence())
                    .containsEntry("port", 22)
                    .containsEntry("protocol", "TCP")
                    .containsEntry("cidr", cidr.trim())
                    .containsEntry("eventId", event.eventId().toString());
        }
    }

    @Test
    void sshOpenToWorldIgnoresRestrictedCidrsOtherPortsAndOtherEventTypes() {
        SshOpenToWorldRule rule = new SshOpenToWorldRule();
        RuleContext context = context(RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL);

        assertThat(rule.evaluate(portScan(T0,
                new PortExposure(22, TransportProtocol.TCP, "10.0.0.0/8"),
                new PortExposure(22, TransportProtocol.TCP, "0.0.0.1/32"),
                new PortExposure(2222, TransportProtocol.TCP, "0.0.0.0/0")), context)).isEmpty();
        assertThat(rule.evaluate(authLog("203.0.113.9", false, T0, AuthService.SSH, INSTANCE), context)).isEmpty();
    }

    @Test
    void sshOpenToWorldReportsOnlyOneFindingWhenPort22IsListedTwice() {
        SshOpenToWorldRule rule = new SshOpenToWorldRule();
        RuleContext context = context(RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL);

        SecurityEvent event = portScan(T0,
                new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(22, TransportProtocol.TCP, "::/0"));
        assertThat(rule.evaluate(event, context)).hasSize(1);
    }

    // ── SENSITIVE_PORT_EXPOSED ─────────────────────────────────────────────

    @Test
    void sensitivePortExposedMatchesEverySensitivePortSeparately() {
        SensitivePortExposedRule rule = new SensitivePortExposedRule();
        RuleContext context = context(RuleCode.SENSITIVE_PORT_EXPOSED, Severity.HIGH);

        SecurityEvent event = portScan(T0,
                new PortExposure(3389, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(3306, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(5432, TransportProtocol.TCP, "::/0"),
                new PortExposure(6379, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(27017, TransportProtocol.TCP, "0.0.0.0/0"));
        List<DetectedProblem> findings = rule.evaluate(event, context);

        assertThat(findings)
                .extracting(DetectedProblem::dedupeKey)
                .containsExactly("port:3389", "port:3306", "port:5432", "port:6379", "port:27017");
        assertThat(findings).allSatisfy(finding -> {
            assertThat(finding.ruleCode()).isEqualTo(RuleCode.SENSITIVE_PORT_EXPOSED);
            assertThat(finding.severity()).isEqualTo(Severity.HIGH);
        });
    }

    @Test
    void sensitivePortExposedIgnoresRestrictedPortsSshAndHarmlessPorts() {
        SensitivePortExposedRule rule = new SensitivePortExposedRule();
        RuleContext context = context(RuleCode.SENSITIVE_PORT_EXPOSED, Severity.HIGH);

        assertThat(rule.evaluate(portScan(T0,
                new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(80, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(443, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(5432, TransportProtocol.TCP, "10.0.0.0/8"),
                new PortExposure(3306, TransportProtocol.UDP, "192.168.0.0/16")), context)).isEmpty();
    }

    @Test
    void sensitivePortExposedCollapsesDuplicatePortEntriesAndKeepsWireEvidence() {
        SensitivePortExposedRule rule = new SensitivePortExposedRule();
        RuleContext context = context(RuleCode.SENSITIVE_PORT_EXPOSED, Severity.HIGH);

        SecurityEvent event = portScan(T0,
                new PortExposure(6379, TransportProtocol.TCP, "0.0.0.0/0"),
                new PortExposure(6379, TransportProtocol.TCP, "::/0"));
        List<DetectedProblem> findings = rule.evaluate(event, context);
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().evidence())
                .containsEntry("port", 6379)
                .containsEntry("protocol", "TCP")
                .containsEntry("cidr", "0.0.0.0/0")
                .containsEntry("eventId", event.eventId().toString());
    }

    // ── SSH_BRUTE_FORCE ────────────────────────────────────────────────────

    @Test
    void sshBruteForceRaisesOnTheFifthFailureInTheWindowAndEscalatesAtTwenty() {
        SshBruteForceRule rule = bruteForceRule();
        RuleContext context = context(RuleCode.SSH_BRUTE_FORCE, Severity.HIGH);
        String ip = "203.0.113.9";

        for (int attempt = 1; attempt <= 4; attempt++) {
            assertThat(rule.evaluate(authLog(ip, false, T0.plusSeconds(attempt), AuthService.SSH, INSTANCE), context))
                    .isEmpty();
        }

        List<DetectedProblem> fifth = rule.evaluate(
                authLog(ip, false, T0.plusSeconds(5), AuthService.SSH, INSTANCE), context);
        assertThat(fifth).hasSize(1);
        DetectedProblem problem = fifth.getFirst();
        assertThat(problem.ruleCode()).isEqualTo(RuleCode.SSH_BRUTE_FORCE);
        assertThat(problem.dedupeKey()).isEqualTo("sourceIp:" + ip);
        assertThat(problem.severity()).isEqualTo(Severity.HIGH);
        assertThat(problem.evidence())
                .containsEntry("sourceIp", ip)
                .containsEntry("service", "SSH")
                .containsEntry("failedAttempts", 5)
                .containsEntry("windowSeconds", 60L)
                .containsEntry("criticalThreshold", 20);

        DetectedProblem nineteenth = null;
        for (int attempt = 6; attempt <= 19; attempt++) {
            List<DetectedProblem> findings = rule.evaluate(
                    authLog(ip, false, T0.plusSeconds(attempt), AuthService.SSH, INSTANCE), context);
            nineteenth = findings.getFirst();
            assertThat(nineteenth.severity()).isEqualTo(Severity.HIGH);
            assertThat(nineteenth.evidence()).containsEntry("failedAttempts", attempt);
        }
        assertThat(nineteenth.evidence()).containsEntry("failedAttempts", 19);

        List<DetectedProblem> twentieth = rule.evaluate(
                authLog(ip, false, T0.plusSeconds(20), AuthService.SSH, INSTANCE), context);
        assertThat(twentieth).hasSize(1);
        assertThat(twentieth.getFirst().severity()).isEqualTo(Severity.CRITICAL);
        assertThat(twentieth.getFirst().evidence()).containsEntry("failedAttempts", 20);
    }

    @Test
    void sshBruteForceExcludesFailuresAtLeastSixtySecondsOld() {
        SshBruteForceRule rule = bruteForceRule();
        RuleContext context = context(RuleCode.SSH_BRUTE_FORCE, Severity.HIGH);
        String ip = "198.51.100.4";

        rule.evaluate(authLog(ip, false, T0, AuthService.SSH, INSTANCE), context);
        rule.evaluate(authLog(ip, false, T0.plusSeconds(1), AuthService.SSH, INSTANCE), context);
        rule.evaluate(authLog(ip, false, T0.plusSeconds(2), AuthService.SSH, INSTANCE), context);
        rule.evaluate(authLog(ip, false, T0.plusSeconds(3), AuthService.SSH, INSTANCE), context);

        // At T0+60 the T0 failure is exactly at the boundary and no longer counts: 3 + 1 = 4.
        assertThat(rule.evaluate(authLog(ip, false, T0.plusSeconds(60), AuthService.SSH, INSTANCE), context))
                .isEmpty();
        // The next failure brings the window to 5.
        List<DetectedProblem> findings = rule.evaluate(
                authLog(ip, false, T0.plusSeconds(60), AuthService.SSH, INSTANCE), context);
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().evidence()).containsEntry("failedAttempts", 5);
    }

    @Test
    void sshBruteForceCountsOnlyFailedSshLoginsPerInstanceAndSourceIp() {
        SshBruteForceRule rule = bruteForceRule();
        RuleContext context = context(RuleCode.SSH_BRUTE_FORCE, Severity.HIGH);
        String ip = "192.0.2.50";

        for (int i = 0; i < 4; i++) {
            rule.evaluate(authLog(ip, false, T0.plusSeconds(i), AuthService.SSH, INSTANCE), context);
        }
        // Successful SSH logins, other services, and other instances do not advance this window.
        assertThat(rule.evaluate(authLog(ip, true, T0.plusSeconds(10), AuthService.SSH, INSTANCE), context)).isEmpty();
        assertThat(rule.evaluate(authLog(ip, false, T0.plusSeconds(11), AuthService.RDP, INSTANCE), context)).isEmpty();
        assertThat(rule.evaluate(authLog(ip, false, T0.plusSeconds(12), AuthService.SSH, "i-other"), context)).isEmpty();
        // A different source IP has its own independent window.
        assertThat(rule.evaluate(authLog("192.0.2.51", false, T0.plusSeconds(13), AuthService.SSH, INSTANCE), context))
                .isEmpty();

        List<DetectedProblem> findings = rule.evaluate(
                authLog(ip, false, T0.plusSeconds(14), AuthService.SSH, INSTANCE), context);
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().evidence()).containsEntry("failedAttempts", 5);
    }

    // ── VULNERABLE_PACKAGE ─────────────────────────────────────────────────

    @Test
    void vulnerablePackageRaisesForHighAndCriticalAdvisoriesWithAdvisorySeverity() {
        VulnerablePackageRule rule = new VulnerablePackageRule();
        RuleContext context = context(RuleCode.VULNERABLE_PACKAGE, Severity.HIGH);

        SecurityEvent event = packageInventory(
                new InstalledPackage("openssl", "3.0.1", "3.0.2", List.of("CVE-2026-0001"), Severity.HIGH),
                new InstalledPackage("curl", "8.0.0", null, List.of("CVE-2026-0002"), Severity.MEDIUM),
                new InstalledPackage("glibc", "2.39", null, List.of("CVE-2026-0003"), Severity.LOW),
                new InstalledPackage("zlib", "1.3", null, List.of(), null),
                new InstalledPackage("bash", "5.2", "5.2.1", List.of("CVE-2026-0004", "CVE-2026-0005"),
                        Severity.CRITICAL));
        List<DetectedProblem> findings = rule.evaluate(event, context);

        assertThat(findings).hasSize(2);
        DetectedProblem openssl = findings.get(0);
        assertThat(openssl.dedupeKey()).isEqualTo("package:openssl");
        assertThat(openssl.severity()).isEqualTo(Severity.HIGH);
        assertThat(openssl.evidence())
                .containsEntry("package", "openssl")
                .containsEntry("installedVersion", "3.0.1")
                .containsEntry("latestVersion", "3.0.2")
                .containsEntry("cveIds", List.of("CVE-2026-0001"))
                .containsEntry("maxCveSeverity", "HIGH")
                .containsEntry("eventId", event.eventId().toString());

        DetectedProblem bash = findings.get(1);
        assertThat(bash.dedupeKey()).isEqualTo("package:bash");
        assertThat(bash.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(bash.evidence())
                .containsEntry("latestVersion", "5.2.1")
                .containsEntry("cveIds", List.of("CVE-2026-0004", "CVE-2026-0005"));
    }

    @Test
    void vulnerablePackageIgnoresMediumLowAndUnknownSeveritiesAndCollapsesDuplicates() {
        VulnerablePackageRule rule = new VulnerablePackageRule();
        RuleContext context = context(RuleCode.VULNERABLE_PACKAGE, Severity.HIGH);

        assertThat(rule.evaluate(packageInventory(
                new InstalledPackage("curl", "8.0.0", null, List.of("CVE-1"), Severity.MEDIUM),
                new InstalledPackage("zlib", "1.3", null, List.of(), null)), context)).isEmpty();

        SecurityEvent event = packageInventory(
                new InstalledPackage("openssl", "3.0.1", null, List.of("CVE-1"), Severity.HIGH),
                new InstalledPackage("openssl", "3.0.2", null, List.of("CVE-2"), Severity.CRITICAL));
        List<DetectedProblem> findings = rule.evaluate(event, context);
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().dedupeKey()).isEqualTo("package:openssl");
        assertThat(findings.getFirst().evidence()).doesNotContainKey("latestVersion");
    }

    // ── INSECURE_SSH_CONFIG ────────────────────────────────────────────────

    @Test
    void insecureSshConfigEscalatesOnlyWhenBothInsecureOptionsAreEnabled() {
        InsecureSshConfigRule rule = new InsecureSshConfigRule();
        RuleContext context = context(RuleCode.INSECURE_SSH_CONFIG, Severity.MEDIUM);

        SecurityEvent both = configSnapshot(true, true, false);
        DetectedProblem bothProblem = rule.evaluate(both, context).getFirst();
        assertThat(bothProblem.dedupeKey()).isEqualTo("ssh-config");
        assertThat(bothProblem.severity()).isEqualTo(Severity.HIGH);
        assertThat(bothProblem.evidence())
                .containsEntry("sshRootLoginPermitted", true)
                .containsEntry("sshPasswordAuthentication", true)
                .containsEntry("diskEncrypted", false)
                .containsEntry("eventId", both.eventId().toString());

        DetectedProblem rootOnly = rule.evaluate(configSnapshot(true, false, null), context).getFirst();
        assertThat(rootOnly.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(rootOnly.evidence()).doesNotContainKey("diskEncrypted");

        DetectedProblem passwordOnly = rule.evaluate(configSnapshot(false, true, true), context).getFirst();
        assertThat(passwordOnly.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(passwordOnly.evidence()).containsEntry("diskEncrypted", true);
    }

    @Test
    void insecureSshConfigRaisesNothingForHardenedConfiguration() {
        InsecureSshConfigRule rule = new InsecureSshConfigRule();
        RuleContext context = context(RuleCode.INSECURE_SSH_CONFIG, Severity.MEDIUM);

        assertThat(rule.evaluate(configSnapshot(false, false, true), context)).isEmpty();
        assertThat(rule.evaluate(portScan(T0, new PortExposure(22, TransportProtocol.TCP, "0.0.0.0/0")), context))
                .isEmpty();
    }

    // ── network exposure helper ────────────────────────────────────────────

    @Test
    void networkExposureRecognisesOnlyUnrestrictedCidrs() {
        assertThat(NetworkExposure.isWorldOpen("0.0.0.0/0")).isTrue();
        assertThat(NetworkExposure.isWorldOpen(" ::/0 ")).isTrue();
        assertThat(NetworkExposure.isWorldOpen("0.0.0.1/32")).isFalse();
        assertThat(NetworkExposure.isWorldOpen("10.0.0.0/8")).isFalse();
        assertThat(NetworkExposure.isWorldOpen("")).isFalse();
        assertThat(NetworkExposure.isWorldOpen(null)).isFalse();
    }

    // ── helpers ────────────────────────────────────────────────────────────

    private SshBruteForceRule bruteForceRule() {
        return new SshBruteForceRule(
                new SlidingWindowCounter(Duration.ofSeconds(60), 1_000), properties);
    }

    private static RuleContext context(RuleCode code, Severity defaultSeverity) {
        return new RuleContext(new RuleMetadata(
                code, code.name() + " title", code.name() + " description", code.name() + " remediation",
                defaultSeverity, true));
    }

    private static PortScanEvent portScan(Instant occurredAt, PortExposure... exposures) {
        return new PortScanEvent(UUID.randomUUID(), INSTANCE, SecurityEventType.PORT_SCAN, occurredAt,
                EventSchema.CURRENT_VERSION, new PortScanPayload(List.of(exposures)));
    }

    private static AuthLogEvent authLog(
            String sourceIp, boolean success, Instant occurredAt, AuthService service, String instanceId) {
        return new AuthLogEvent(UUID.randomUUID(), instanceId, SecurityEventType.AUTH_LOG, occurredAt,
                EventSchema.CURRENT_VERSION, new AuthLogPayload(service, "root", sourceIp, success));
    }

    private static PackageInventoryEvent packageInventory(InstalledPackage... packages) {
        return new PackageInventoryEvent(UUID.randomUUID(), INSTANCE, SecurityEventType.PACKAGE_INVENTORY, T0,
                EventSchema.CURRENT_VERSION, new PackageInventoryPayload(List.of(packages)));
    }

    private static ConfigSnapshotEvent configSnapshot(boolean rootLogin, boolean passwordAuth, Boolean diskEncrypted) {
        return new ConfigSnapshotEvent(UUID.randomUUID(), INSTANCE, SecurityEventType.CONFIG_SNAPSHOT, T0,
                EventSchema.CURRENT_VERSION,
                new ConfigSnapshotPayload(rootLogin, passwordAuth, diskEncrypted));
    }
}
