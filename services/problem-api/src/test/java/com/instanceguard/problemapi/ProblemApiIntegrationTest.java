package com.instanceguard.problemapi;

import com.instanceguard.contracts.problem.ProblemStatus;
import com.instanceguard.contracts.problem.RuleCode;
import com.instanceguard.contracts.problem.Severity;
import com.instanceguard.problemapi.auth.User;
import com.instanceguard.problemapi.auth.UserRepository;
import com.instanceguard.problemapi.auth.UserSeedService;
import com.instanceguard.problemapi.client.InstanceClient;
import com.instanceguard.problemapi.config.SeedProperties;
import com.instanceguard.problemapi.metrics.ProblemApiMetrics;
import com.instanceguard.problemapi.support.StubIngestionServer;
import com.instanceguard.problemapi.support.StubIngestionServer.StubResponse;
import com.instanceguard.problemapi.web.dto.LoginRequest;
import com.instanceguard.problemapi.web.dto.LoginResponse;
import com.instanceguard.problemapi.web.dto.ProblemDetailResponse;
import com.instanceguard.problemapi.web.dto.ProblemPage;
import com.instanceguard.problemapi.web.dto.ProblemStatsResponse;
import com.instanceguard.problemapi.web.dto.StatusChangeRequest;
import com.instanceguard.testsupport.SharedContainers;
import com.instanceguard.testsupport.TestJwt;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full-stack tests for problem-api against real PostgreSQL (Testcontainers) and a local stub
 * HTTP server standing in for ingestion-service: login/JWT, security matrix, read queries,
 * filters/sort/pagination, stats, rules, status transitions with optimistic locking, audit
 * trail, RFC 9457 error contract, seeding, degraded instance enrichment, health, and metrics.
 */
@SpringBootTest(properties = {
        "app.ingestion.retry-wait-duration=10ms",
        "app.ingestion.retry-max-attempts=2",
        "app.ingestion.retry-jitter-factor=0.0",
        "app.ingestion.connect-timeout=500ms",
        "app.ingestion.read-timeout=1s"
})
@AutoConfigureMockMvc
class ProblemApiIntegrationTest {

    private static final String JWT_SECRET = "problem-api-integration-test-secret-at-least-32-bytes!!";
    private static final String ADMIN_USERNAME = "admin";
    private static final String ADMIN_PASSWORD = "admin-password-123";
    private static final String VIEWER_USERNAME = "viewer";
    private static final String VIEWER_PASSWORD = "viewer-password-123";
    private static final String AGENT_USERNAME = "agent";
    private static final String AGENT_PASSWORD = "agent-password-123";

    private static final StubIngestionServer STUB = new StubIngestionServer();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        SharedContainers.migratePostgres();
        registry.add("spring.datasource.url", SharedContainers::jdbcUrl);
        registry.add("spring.datasource.username", SharedContainers::postgresUsername);
        registry.add("spring.datasource.password", SharedContainers::postgresPassword);
        registry.add("security.jwt.secret", () -> JWT_SECRET);
        registry.add("app.ingestion.base-url", STUB::baseUrl);
        registry.add("app.seed.admin.username", () -> ADMIN_USERNAME);
        registry.add("app.seed.admin.password", () -> ADMIN_PASSWORD);
        registry.add("app.seed.viewer.username", () -> VIEWER_USERNAME);
        registry.add("app.seed.viewer.password", () -> VIEWER_PASSWORD);
        registry.add("app.seed.agent.username", () -> AGENT_USERNAME);
        registry.add("app.seed.agent.password", () -> AGENT_PASSWORD);
    }

    @AfterAll
    static void stopStub() {
        STUB.close();
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private JwtDecoder jwtDecoder;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserSeedService userSeedService;
    @Autowired
    private SeedProperties seedProperties;
    @Autowired
    private InstanceClient instanceClient;

    @BeforeEach
    void resetState() {
        SharedContainers.truncateBusinessData();
        STUB.reset();
        userSeedService.seedIfEmpty(seedProperties);
    }

    // ── auth ────────────────────────────────────────────────────────────────

    @Test
    void loginIssuesSignedJwtWithContractClaimsAndMeReturnsIdentity() throws Exception {
        LoginResponse login = loginResponse(ADMIN_USERNAME, ADMIN_PASSWORD);

        assertThat(login.token()).isNotBlank();
        assertThat(login.tokenType()).isEqualTo("Bearer");
        assertThat(login.username()).isEqualTo(ADMIN_USERNAME);
        assertThat(login.role()).isEqualTo(com.instanceguard.contracts.security.UserRole.ADMIN);
        assertThat(login.expiresAt()).isAfter(Instant.now());

        Jwt jwt = jwtDecoder.decode(login.token());
        User admin = userRepository.findByUsername(ADMIN_USERNAME).orElseThrow();
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("instanceguard");
        assertThat(jwt.getSubject()).isEqualTo(ADMIN_USERNAME);
        assertThat(jwt.getClaimAsString("uid")).isEqualTo(admin.id().toString());
        assertThat(jwt.getClaimAsString("role")).isEqualTo("ADMIN");
        assertThat(jwt.getIssuedAt()).isNotNull();
        assertThat(jwt.getExpiresAt()).isNotNull();
        assertThat(jwt.getExpiresAt().getEpochSecond() - jwt.getIssuedAt().getEpochSecond()).isEqualTo(3600);
        assertThat(login.expiresAt().getEpochSecond()).isEqualTo(jwt.getExpiresAt().getEpochSecond());

        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, bearer(login.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(admin.id().toString()))
                .andExpect(jsonPath("$.username").value(ADMIN_USERNAME))
                .andExpect(jsonPath("$.role").value("ADMIN"));

        LoginResponse viewer = loginResponse(VIEWER_USERNAME, VIEWER_PASSWORD);
        assertThat(viewer.role()).isEqualTo(com.instanceguard.contracts.security.UserRole.VIEWER);
        assertThat(loginResponse(AGENT_USERNAME, AGENT_PASSWORD).role())
                .isEqualTo(com.instanceguard.contracts.security.UserRole.AGENT);
    }

    @Test
    void loginRejectsBadCredentialsWithUniformProblemDetails() throws Exception {
        MvcResult wrongPassword = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Correlation-Id", "login-trace-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(ADMIN_USERNAME, "wrong-password")))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("X-Correlation-Id", "login-trace-1"))
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.title").value("Invalid credentials"))
                .andExpect(jsonPath("$.detail").value("Invalid username or password"))
                .andExpect(jsonPath("$.traceId").value("login-trace-1"))
                .andExpect(jsonPath("$.instance").value("/api/v1/auth/login"))
                .andReturn();

        MvcResult unknownUser = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("nobody", "wrong-password")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.detail").value("Invalid username or password"))
                .andReturn();

        assertThat(unknownUser.getResponse().getContentAsString())
                .isEqualTo(wrongPassword.getResponse().getContentAsString().replace("login-trace-1",
                        jsonMapper.readTree(unknownUser.getResponse().getContentAsByteArray())
                                .get("traceId").asString()));
    }

    @Test
    void loginValidatesRequestBody() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.errors[*].field", hasItem("username")))
                .andExpect(jsonPath("$.errors[*].field", hasItem("password")));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("admin"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void seedingCreatesBootstrapUsersOnlyWhenTableIsEmpty() {
        SharedContainers.truncateBusinessData();

        assertThat(userSeedService.seedIfEmpty(seedProperties)).isEqualTo(3);
        assertThat(userRepository.count()).isEqualTo(3);
        assertThat(userRepository.findByUsername(ADMIN_USERNAME)).get()
                .satisfies(user -> {
                    assertThat(user.role()).isEqualTo(com.instanceguard.contracts.security.UserRole.ADMIN);
                    assertThat(user.enabled()).isTrue();
                    assertThat(user.passwordHash()).startsWith("$2").isNotEqualTo(ADMIN_PASSWORD);
                });
        assertThat(userRepository.findByUsername(VIEWER_USERNAME)).get()
                .extracting(User::role).isEqualTo(com.instanceguard.contracts.security.UserRole.VIEWER);
        assertThat(userRepository.findByUsername(AGENT_USERNAME)).get()
                .extracting(User::role).isEqualTo(com.instanceguard.contracts.security.UserRole.AGENT);

        assertThat(userSeedService.seedIfEmpty(seedProperties)).isZero();
        assertThat(userRepository.count()).isEqualTo(3);

        SharedContainers.truncateBusinessData();
        SeedProperties tooShort = new SeedProperties(
                new SeedProperties.SeedUser(ADMIN_USERNAME, "short"),
                new SeedProperties.SeedUser(VIEWER_USERNAME, VIEWER_PASSWORD),
                new SeedProperties.SeedUser(AGENT_USERNAME, AGENT_PASSWORD));
        assertThatThrownBy(() -> userSeedService.seedIfEmpty(tooShort))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEED_ADMIN_PASSWORD");
        assertThat(userRepository.count()).isZero();
    }

    // ── security matrix ─────────────────────────────────────────────────────

    @Test
    void securityMatrixEnforcesRolesAndReportsProblemJson() throws Exception {
        UUID problemId = uuid(300);
        insertOpenProblem(problemId, "i-sec-01", RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL,
                Instant.parse("2026-01-10T10:00:00Z"));
        String adminToken = login(ADMIN_USERNAME, ADMIN_PASSWORD);
        String viewerToken = login(VIEWER_USERNAME, VIEWER_PASSWORD);
        String agentToken = login(AGENT_USERNAME, AGENT_PASSWORD);
        String patchBody = jsonMapper.writeValueAsString(new StatusChangeRequest(ProblemStatus.RESOLVED, null));

        // Anonymous: 401 problem+json with correlation id propagated into traceId.
        mockMvc.perform(get("/api/v1/problems").header("X-Correlation-Id", "sec-trace-9"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(header().string("X-Correlation-Id", "sec-trace-9"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.traceId").value("sec-trace-9"))
                .andExpect(jsonPath("$.instance").value("/api/v1/problems"));

        mockMvc.perform(get("/api/v1/problems/{id}", problemId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/v1/problems/stats"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/rules"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content(patchBody))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized());

        // Expired, wrong-secret, and malformed tokens are all 401.
        mockMvc.perform(get("/api/v1/problems")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.expired(JWT_SECRET))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/v1/problems")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.viewer("wrong-secret-at-least-32-bytes-long!!"))))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/problems")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized());

        // AGENT cannot use the dashboard read API or mutate problems.
        mockMvc.perform(get("/api/v1/problems").header(HttpHeaders.AUTHORIZATION, bearer(agentToken)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/v1/problems/{id}", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(agentToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/problems/stats")
                        .header(HttpHeaders.AUTHORIZATION, bearer(agentToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/rules")
                        .header(HttpHeaders.AUTHORIZATION, bearer(agentToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(agentToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content(patchBody))
                .andExpect(status().isForbidden());
        // /auth/me is available to every authenticated identity, including AGENT.
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(agentToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("AGENT"));

        // VIEWER can read but not change status.
        mockMvc.perform(get("/api/v1/problems").header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/problems/{id}", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/problems/stats")
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/rules")
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content(patchBody))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertThat(jdbcClient.sql("SELECT status FROM detector.problems WHERE id = :id")
                .param("id", problemId).query(String.class).single()).isEqualTo("OPEN");
        assertThat(jdbcClient.sql("SELECT count(*) FROM detector.problem_transitions")
                .query(Long.class).single()).isZero();

        // ADMIN reads; unknown paths/methods return MVC problem+json for an authenticated caller.
        mockMvc.perform(get("/api/v1/problems").header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/does-not-exist").header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/problems").header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void viewerAndAdminTokensFromTestJwtHelperAuthenticate() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.admin(JWT_SECRET))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mockMvc.perform(get("/api/v1/problems")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.viewer(JWT_SECRET))))
                .andExpect(status().isOk());
    }

    // ── list, filters, sort, pagination ─────────────────────────────────────

    @Test
    void listSupportsFiltersSortingAndPagination() throws Exception {
        Instant base = Instant.parse("2026-01-10T10:00:00Z");
        insertProblem(uuid(1), "i-web-01", RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL, ProblemStatus.OPEN,
                "port:22", "SSH open to the world", "ssh exposed", "{\"port\":22}", 1,
                base, base.plusSeconds(3600), base);
        insertProblem(uuid(2), "i-web-01", RuleCode.SENSITIVE_PORT_EXPOSED, Severity.HIGH, ProblemStatus.OPEN,
                "port:3389", "RDP exposed", "rdp world", "{\"port\":3389}", 2,
                base, base.plusSeconds(7200), base.plusSeconds(3600));
        insertProblem(uuid(3), "i-db-01", RuleCode.VULNERABLE_PACKAGE, Severity.HIGH, ProblemStatus.OPEN,
                "package:openssl", "OpenSSL vulnerable", "cve package", "{\"package\":\"openssl\"}", 3,
                base, base.plusSeconds(10800), base.plusSeconds(7200));
        insertProblem(uuid(4), "i-db-01", RuleCode.SSH_BRUTE_FORCE, Severity.MEDIUM, ProblemStatus.RESOLVED,
                "sourceIp:1.2.3.4", "Bruteforce from 1.2.3.4", "failed logins", "{\"sourceIp\":\"1.2.3.4\"}", 4,
                base, base.plusSeconds(14400), base.plusSeconds(10800));
        insertProblem(uuid(5), "i-api-01", RuleCode.INSECURE_SSH_CONFIG, Severity.MEDIUM, ProblemStatus.DISMISSED,
                "ssh-config", "Insecure config", "permit root", "{\"permitRootLogin\":true}", 1,
                base, base.plusSeconds(18000), base);
        insertProblem(uuid(6), "i-web-02", RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL, ProblemStatus.OPEN,
                "port:22", "SSH exposed again", "openssh", "{\"port\":22}", 7,
                base, base.plusSeconds(10800), base.plusSeconds(14400));

        String viewer = bearer(TestJwt.viewer(JWT_SECRET));

        // Default: lastSeenAt desc, ties broken by id asc.
        ProblemPage defaults = page(mockMvc.perform(get("/api/v1/problems").header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn());
        assertThat(ids(defaults)).containsExactly(uuid(5), uuid(4), uuid(3), uuid(6), uuid(2), uuid(1));
        assertThat(defaults.page()).isZero();
        assertThat(defaults.size()).isEqualTo(20);
        assertThat(defaults.totalElements()).isEqualTo(6);
        assertThat(defaults.totalPages()).isEqualTo(1);
        assertThat(defaults.items().getFirst().ruleTitle()).doesNotContain("not-found");
        assertThat(defaults.items().stream().filter(item -> item.id().equals(uuid(2))).findFirst().orElseThrow())
                .satisfies(item -> {
                    assertThat(item.ruleTitle()).isEqualTo("Sensitive port exposed to the world");
                    assertThat(item.occurrenceCount()).isEqualTo(2);
                    assertThat(item.version()).isZero();
                });

        // Pagination metadata and page boundaries.
        ProblemPage pageOne = page(mockMvc.perform(get("/api/v1/problems")
                        .param("page", "1").param("size", "2").header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn());
        assertThat(ids(pageOne)).containsExactly(uuid(3), uuid(6));
        assertThat(pageOne.page()).isEqualTo(1);
        assertThat(pageOne.size()).isEqualTo(2);
        assertThat(pageOne.totalElements()).isEqualTo(6);
        assertThat(pageOne.totalPages()).isEqualTo(3);

        ProblemPage pageThree = page(mockMvc.perform(get("/api/v1/problems")
                        .param("page", "3").param("size", "2").header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn());
        assertThat(pageThree.items()).isEmpty();
        assertThat(pageThree.totalElements()).isEqualTo(6);
        assertThat(pageThree.totalPages()).isEqualTo(3);

        // Filters.
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("status", "OPEN").param("severity", "HIGH")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn()))).containsExactly(uuid(3), uuid(2));

        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("ruleCode", "SSH_OPEN_TO_WORLD")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn()))).containsExactly(uuid(6), uuid(1));

        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("instanceId", "i-web-01")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn()))).containsExactly(uuid(2), uuid(1));

        // q is a case-insensitive literal substring match on title or description.
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("q", "SSH")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn()))).containsExactly(uuid(6), uuid(1));
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("q", "OPENSSH")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn()))).containsExactly(uuid(6));
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("q", "%")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn()))).isEmpty();

        // from/to are inclusive bounds on last_seen_at.
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("from", base.plusSeconds(7200).toString())
                        .param("to", base.plusSeconds(10800).toString())
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn()))).containsExactly(uuid(3), uuid(6), uuid(2));

        // Sorting: severity uses urgency rank (CRITICAL first) with id asc tie-break.
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("sort", "severity,desc")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn())))
                .containsExactly(uuid(1), uuid(6), uuid(2), uuid(3), uuid(4), uuid(5));

        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("sort", "createdAt,asc")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn())))
                .containsExactly(uuid(1), uuid(5), uuid(2), uuid(3), uuid(4), uuid(6));

        // All firstSeenAt values are equal, so the id asc tie-break defines the order.
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("sort", "firstSeenAt,asc")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn())))
                .containsExactly(uuid(1), uuid(2), uuid(3), uuid(4), uuid(5), uuid(6));

        // A bare sort field defaults to descending.
        assertThat(ids(page(mockMvc.perform(get("/api/v1/problems")
                        .param("sort", "lastSeenAt")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk()).andReturn())))
                .containsExactly(uuid(5), uuid(4), uuid(3), uuid(6), uuid(2), uuid(1));
    }

    @Test
    void listRejectsInvalidFilterAndPagingParameters() throws Exception {
        String viewer = bearer(TestJwt.viewer(JWT_SECRET));
        String[][] cases = {
                {"status", "BOGUS", "status"},
                {"severity", "bogus", "severity"},
                {"ruleCode", "NOPE", "ruleCode"},
                {"instanceId", "Bad_ID", "instanceId"},
                {"from", "not-a-date", "from"},
                {"to", "2026-13-01T00:00:00Z", "to"},
                {"page", "-1", "page"},
                {"page", "abc", "page"},
                {"size", "0", "size"},
                {"size", "101", "size"},
                {"sort", "bogus", "sort"},
                {"sort", "lastSeenAt,up", "sort"},
                {"sort", "lastSeenAt,desc,extra", "sort"},
                {"q", "x".repeat(201), "q"},
        };
        for (String[] testCase : cases) {
            mockMvc.perform(get("/api/v1/problems")
                            .param(testCase[0], testCase[1])
                            .header(HttpHeaders.AUTHORIZATION, viewer))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.traceId").isNotEmpty())
                    .andExpect(jsonPath("$.errors[0].field").value(testCase[2]));
        }

        mockMvc.perform(get("/api/v1/problems")
                        .param("from", "2026-02-01T00:00:00Z")
                        .param("to", "2026-01-01T00:00:00Z")
                        .header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("to"));
    }

    // ── detail + instance enrichment ────────────────────────────────────────

    @Test
    void detailReturnsRuleCopyEvidenceTimelineAndEnrichedInstance() throws Exception {
        UUID problemId = uuid(100);
        Instant base = Instant.parse("2026-01-10T10:00:00Z");
        insertProblem(problemId, "i-web-01", RuleCode.VULNERABLE_PACKAGE, Severity.HIGH, ProblemStatus.OPEN,
                "package:openssl", "OpenSSL vulnerable", "Installed openssl 3.0.1 is affected.",
                "{\"package\":\"openssl\",\"installedVersion\":\"3.0.1\",\"cves\":[\"CVE-2026-0001\"]}",
                3, base, base.plusSeconds(600), base);
        User admin = userRepository.findByUsername(ADMIN_USERNAME).orElseThrow();
        Instant closedAt = base.plusSeconds(1200);
        jdbcClient.sql("""
                        UPDATE detector.problems
                        SET status = 'RESOLVED', closed_at = :closedAt, closed_by = :actorId,
                            resolution_note = 'Patched', version = 1, updated_at = :closedAt
                        WHERE id = :id
                        """)
                .param("closedAt", utc(closedAt))
                .param("actorId", admin.id())
                .param("id", problemId)
                .update();
        insertTransitionDirect(problemId, ProblemStatus.OPEN, ProblemStatus.RESOLVED, admin.id(),
                "Patched", closedAt);

        String viewerToken = bearer(TestJwt.viewer(JWT_SECRET));
        MvcResult result = mockMvc.perform(get("/api/v1/problems/{id}", problemId)
                        .header(HttpHeaders.AUTHORIZATION, viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(problemId.toString()))
                .andExpect(jsonPath("$.instanceId").value("i-web-01"))
                .andExpect(jsonPath("$.ruleCode").value("VULNERABLE_PACKAGE"))
                .andExpect(jsonPath("$.ruleTitle").value("Vulnerable package installed"))
                .andExpect(jsonPath("$.severity").value("HIGH"))
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.dedupeKey").value("package:openssl"))
                .andExpect(jsonPath("$.remediation").value("Fix VULNERABLE_PACKAGE"))
                .andExpect(jsonPath("$.evidence.package").value("openssl"))
                .andExpect(jsonPath("$.evidence.cves[0]").value("CVE-2026-0001"))
                .andExpect(jsonPath("$.occurrenceCount").value(3))
                .andExpect(jsonPath("$.closedById").value(admin.id().toString()))
                .andExpect(jsonPath("$.closedByUsername").value(ADMIN_USERNAME))
                .andExpect(jsonPath("$.resolutionNote").value("Patched"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.instanceLookupDegraded").value(false))
                .andExpect(jsonPath("$.instance.instanceId").value("i-web-01"))
                .andExpect(jsonPath("$.instance.hostname").value("host-i-web-01"))
                .andExpect(jsonPath("$.instance.tags.env").value("test"))
                .andExpect(jsonPath("$.transitions", hasSize(1)))
                .andExpect(jsonPath("$.transitions[0].fromStatus").value("OPEN"))
                .andExpect(jsonPath("$.transitions[0].toStatus").value("RESOLVED"))
                .andExpect(jsonPath("$.transitions[0].actorId").value(admin.id().toString()))
                .andExpect(jsonPath("$.transitions[0].actorUsername").value(ADMIN_USERNAME))
                .andExpect(jsonPath("$.transitions[0].note").value("Patched"))
                .andReturn();

        ProblemDetailResponse body = jsonMapper.readValue(
                result.getResponse().getContentAsByteArray(), ProblemDetailResponse.class);
        assertThat(body.id()).isEqualTo(problemId);
        assertThat(body.closedAt()).isNotNull();
        assertThat(body.ruleTitle()).isEqualTo("Vulnerable package installed");
        assertThat(body.transitions()).hasSize(1);
        assertThat(body.transitions().getFirst().createdAt()).isNotNull();
        assertThat(body.instance()).isNotNull();
        assertThat(STUB.lastAuthorization()).isEqualTo(viewerToken);

        // A genuine 404 from ingestion is not a degradation: the instance is simply unknown.
        STUB.reset();
        STUB.setHandler((id, auth) -> StubResponse.status(404));
        mockMvc.perform(get("/api/v1/problems/{id}", problemId)
                        .header(HttpHeaders.AUTHORIZATION, viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instance").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.instanceLookupDegraded").value(false));
        assertThat(STUB.requestCount()).isEqualTo(1);

        // Ingestion failure is retried, then degraded: the detail still succeeds.
        STUB.reset();
        STUB.setHandler((id, auth) -> StubResponse.status(500));
        mockMvc.perform(get("/api/v1/problems/{id}", problemId)
                        .header(HttpHeaders.AUTHORIZATION, viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instance").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.instanceLookupDegraded").value(true))
                .andExpect(jsonPath("$.transitions", hasSize(1)))
                .andExpect(jsonPath("$.evidence.package").value("openssl"));
        assertThat(STUB.requestCount()).isEqualTo(2);
    }

    @Test
    void detailReturns404ForUnknownProblemAnd400ForMalformedId() throws Exception {
        String viewer = bearer(TestJwt.viewer(JWT_SECRET));
        UUID missing = uuid(9999);

        mockMvc.perform(get("/api/v1/problems/{id}", missing).header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PROBLEM_NOT_FOUND"))
                .andExpect(jsonPath("$.title").value("Problem not found"))
                .andExpect(jsonPath("$.detail").value("Problem " + missing + " was not found"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.instance").value("/api/v1/problems/" + missing));

        mockMvc.perform(get("/api/v1/problems/not-a-uuid").header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
    }

    // ── status transitions / optimistic locking ─────────────────────────────

    @Test
    void statusTransitionsUseOptimisticLockingAndAuditTrail() throws Exception {
        UUID problemId = uuid(200);
        insertOpenProblem(problemId, "i-api-01", RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL,
                Instant.parse("2026-01-10T10:00:00Z"));
        String adminToken = login(ADMIN_USERNAME, ADMIN_PASSWORD);
        User admin = userRepository.findByUsername(ADMIN_USERNAME).orElseThrow();
        double resolvedBefore = statusCounter("RESOLVED");
        double dismissedBefore = statusCounter("DISMISSED");

        MvcResult resolved = mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(
                                new StatusChangeRequest(ProblemStatus.RESOLVED, "  Patched sshd config  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.closedAt").isNotEmpty())
                .andExpect(jsonPath("$.closedById").value(admin.id().toString()))
                .andExpect(jsonPath("$.closedByUsername").value(ADMIN_USERNAME))
                .andExpect(jsonPath("$.resolutionNote").value("Patched sshd config"))
                .andExpect(jsonPath("$.transitions", hasSize(1)))
                .andExpect(jsonPath("$.transitions[0].fromStatus").value("OPEN"))
                .andExpect(jsonPath("$.transitions[0].toStatus").value("RESOLVED"))
                .andExpect(jsonPath("$.transitions[0].actorId").value(admin.id().toString()))
                .andExpect(jsonPath("$.transitions[0].actorUsername").value(ADMIN_USERNAME))
                .andExpect(jsonPath("$.transitions[0].note").value("Patched sshd config"))
                .andReturn();
        ProblemDetailResponse resolvedBody = jsonMapper.readValue(
                resolved.getResponse().getContentAsByteArray(), ProblemDetailResponse.class);
        assertThat(resolvedBody.closedAt()).isAfter(Instant.parse("2020-01-01T00:00:00Z"));
        assertThat(resolvedBody.updatedAt()).isNotNull();
        assertThat(resolvedBody.instance()).isNotNull();

        assertThat(statusCounter("RESOLVED")).isEqualTo(resolvedBefore + 1);
        assertThat(jdbcClient.sql("""
                        SELECT status, closed_by, resolution_note, version, closed_at
                        FROM detector.problems WHERE id = :id
                        """)
                .param("id", problemId)
                .query((rs, rowNum) -> new Object[]{
                        rs.getString("status"),
                        rs.getObject("closed_by", UUID.class),
                        rs.getString("resolution_note"),
                        rs.getLong("version"),
                        rs.getObject("closed_at", OffsetDateTime.class)})
                .single())
                .satisfies(row -> {
                    assertThat(row[0]).isEqualTo("RESOLVED");
                    assertThat(row[1]).isEqualTo(admin.id());
                    assertThat(row[2]).isEqualTo("Patched sshd config");
                    assertThat(row[3]).isEqualTo(1L);
                    assertThat(row[4]).isNotNull();
                });
        assertThat(jdbcClient.sql("SELECT count(*) FROM detector.problem_transitions WHERE problem_id = :id")
                .param("id", problemId).query(Long.class).single()).isEqualTo(1);

        // Stale If-Match → 412 with the current version for the client to reload.
        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(
                                new StatusChangeRequest(ProblemStatus.RESOLVED, null))))
                .andExpect(status().isPreconditionFailed())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PRECONDITION_FAILED"))
                .andExpect(jsonPath("$.currentVersion").value(1))
                .andExpect(jsonPath("$.traceId").isNotEmpty());

        // Terminal states cannot transition again even with the current version.
        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"1\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(
                                new StatusChangeRequest(ProblemStatus.DISMISSED, null))))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"))
                .andExpect(jsonPath("$.title").value("Invalid transition"));

        // Missing If-Match → 428; malformed If-Match → 400.
        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(
                                new StatusChangeRequest(ProblemStatus.RESOLVED, null))))
                .andExpect(status().isPreconditionRequired())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));

        for (String invalidIfMatch : new String[]{"1", "W/\"1\"", "\"abc\"", "\"-1\""}) {
            mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                            .header(HttpHeaders.IF_MATCH, invalidIfMatch)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(
                                    new StatusChangeRequest(ProblemStatus.RESOLVED, null))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.errors[0].field").value("If-Match"));
        }

        // Body validation and enum errors.
        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new StatusChangeRequest(ProblemStatus.OPEN, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("status"));

        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("status"));

        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"BOGUS\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("status"));

        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(
                                new StatusChangeRequest(ProblemStatus.RESOLVED, "x".repeat(1001)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("note"));

        mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // Unknown problem → 404 (a valid precondition is checked first).
        mockMvc.perform(patch("/api/v1/problems/{id}/status", uuid(9998))
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(
                                new StatusChangeRequest(ProblemStatus.RESOLVED, null))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROBLEM_NOT_FOUND"));

        // Dismissing a fresh OPEN problem without a note stores null and counts separately.
        UUID dismissId = uuid(201);
        insertOpenProblem(dismissId, "i-api-02", RuleCode.INSECURE_SSH_CONFIG, Severity.MEDIUM,
                Instant.parse("2026-01-10T11:00:00Z"));
        mockMvc.perform(patch("/api/v1/problems/{id}/status", dismissId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new StatusChangeRequest(ProblemStatus.DISMISSED, "  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISMISSED"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.resolutionNote").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.closedByUsername").value(ADMIN_USERNAME))
                .andExpect(jsonPath("$.transitions", hasSize(1)))
                .andExpect(jsonPath("$.transitions[0].toStatus").value("DISMISSED"))
                .andExpect(jsonPath("$.transitions[0].note").value(org.hamcrest.Matchers.nullValue()));
        assertThat(statusCounter("DISMISSED")).isEqualTo(dismissedBefore + 1);
        assertThat(statusCounter("RESOLVED")).isEqualTo(resolvedBefore + 1);
    }

    @Test
    void concurrentStatusChangesProduceOneSuccessAndOnePreconditionFailure() throws Exception {
        UUID problemId = uuid(210);
        insertOpenProblem(problemId, "i-race-01", RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL,
                Instant.parse("2026-01-10T10:00:00Z"));
        String adminToken = login(ADMIN_USERNAME, ADMIN_PASSWORD);
        String body = jsonMapper.writeValueAsString(new StatusChangeRequest(ProblemStatus.RESOLVED, "race"));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            Callable<Integer> request = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                MvcResult result = mockMvc.perform(patch("/api/v1/problems/{id}/status", problemId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                                .header(HttpHeaders.IF_MATCH, "\"0\"")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andReturn();
                return result.getResponse().getStatus();
            };
            Future<Integer> first = pool.submit(request);
            Future<Integer> second = pool.submit(request);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            statuses.add(first.get(15, TimeUnit.SECONDS));
            statuses.add(second.get(15, TimeUnit.SECONDS));

            assertThat(statuses).containsExactlyInAnyOrder(200, 412);
        } finally {
            pool.shutdownNow();
        }

        assertThat(jdbcClient.sql("SELECT count(*) FROM detector.problem_transitions WHERE problem_id = :id")
                .param("id", problemId).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbcClient.sql("SELECT version FROM detector.problems WHERE id = :id")
                .param("id", problemId).query(Long.class).single()).isEqualTo(1L);
    }

    // ── stats + rules ───────────────────────────────────────────────────────

    @Test
    void statsBreakDownTotalsBySeverityAndStatus() throws Exception {
        String viewer = bearer(TestJwt.viewer(JWT_SECRET));
        ProblemStatsResponse empty = jsonMapper.readValue(
                mockMvc.perform(get("/api/v1/problems/stats").header(HttpHeaders.AUTHORIZATION, viewer))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(),
                ProblemStatsResponse.class);
        assertThat(empty.total()).isZero();
        assertThat(empty.byStatus()).containsEntry(ProblemStatus.OPEN, 0L)
                .containsEntry(ProblemStatus.RESOLVED, 0L)
                .containsEntry(ProblemStatus.DISMISSED, 0L);
        assertThat(empty.bySeverity()).extracting("severity")
                .containsExactly(Severity.CRITICAL, Severity.HIGH, Severity.MEDIUM, Severity.LOW);

        Instant base = Instant.parse("2026-01-10T10:00:00Z");
        insertProblem(uuid(401), "i-stats-1", RuleCode.SSH_OPEN_TO_WORLD, Severity.CRITICAL, ProblemStatus.OPEN,
                "k1", "t1", "d1", "{}", 1, base, base.plusSeconds(1), base);
        insertProblem(uuid(402), "i-stats-2", RuleCode.SSH_BRUTE_FORCE, Severity.CRITICAL, ProblemStatus.RESOLVED,
                "k2", "t2", "d2", "{}", 1, base, base.plusSeconds(2), base);
        insertProblem(uuid(403), "i-stats-3", RuleCode.SENSITIVE_PORT_EXPOSED, Severity.HIGH, ProblemStatus.OPEN,
                "k3", "t3", "d3", "{}", 1, base, base.plusSeconds(3), base);
        insertProblem(uuid(404), "i-stats-4", RuleCode.VULNERABLE_PACKAGE, Severity.HIGH, ProblemStatus.DISMISSED,
                "k4", "t4", "d4", "{}", 1, base, base.plusSeconds(4), base);
        insertProblem(uuid(405), "i-stats-5", RuleCode.INSECURE_SSH_CONFIG, Severity.LOW, ProblemStatus.OPEN,
                "k5", "t5", "d5", "{}", 1, base, base.plusSeconds(5), base);

        mockMvc.perform(get("/api/v1/problems/stats").header(HttpHeaders.AUTHORIZATION, viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.byStatus.OPEN").value(3))
                .andExpect(jsonPath("$.byStatus.RESOLVED").value(1))
                .andExpect(jsonPath("$.byStatus.DISMISSED").value(1))
                .andExpect(jsonPath("$.bySeverity", hasSize(4)))
                .andExpect(jsonPath("$.bySeverity[0].severity").value("CRITICAL"))
                .andExpect(jsonPath("$.bySeverity[0].open").value(1))
                .andExpect(jsonPath("$.bySeverity[0].resolved").value(1))
                .andExpect(jsonPath("$.bySeverity[0].dismissed").value(0))
                .andExpect(jsonPath("$.bySeverity[0].total").value(2))
                .andExpect(jsonPath("$.bySeverity[1].severity").value("HIGH"))
                .andExpect(jsonPath("$.bySeverity[1].open").value(1))
                .andExpect(jsonPath("$.bySeverity[1].resolved").value(0))
                .andExpect(jsonPath("$.bySeverity[1].dismissed").value(1))
                .andExpect(jsonPath("$.bySeverity[1].total").value(2))
                .andExpect(jsonPath("$.bySeverity[2].severity").value("MEDIUM"))
                .andExpect(jsonPath("$.bySeverity[2].total").value(0))
                .andExpect(jsonPath("$.bySeverity[3].severity").value("LOW"))
                .andExpect(jsonPath("$.bySeverity[3].open").value(1))
                .andExpect(jsonPath("$.bySeverity[3].total").value(1));
    }

    @Test
    void rulesEndpointReturnsSeededCatalogue() throws Exception {
        mockMvc.perform(get("/api/v1/rules")
                        .header(HttpHeaders.AUTHORIZATION, bearer(TestJwt.viewer(JWT_SECRET))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(5)))
                .andExpect(jsonPath("$[0].code").value("SSH_OPEN_TO_WORLD"))
                .andExpect(jsonPath("$[0].defaultSeverity").value("CRITICAL"))
                .andExpect(jsonPath("$[0].title").value("SSH open to the world"))
                .andExpect(jsonPath("$[0].enabled").value(true))
                .andExpect(jsonPath("$[0].remediation").isNotEmpty())
                .andExpect(jsonPath("$[1].code").value("SENSITIVE_PORT_EXPOSED"))
                .andExpect(jsonPath("$[2].code").value("SSH_BRUTE_FORCE"))
                .andExpect(jsonPath("$[3].code").value("VULNERABLE_PACKAGE"))
                .andExpect(jsonPath("$[4].code").value("INSECURE_SSH_CONFIG"))
                .andExpect(jsonPath("$[4].defaultSeverity").value("MEDIUM"));
    }

    // ── observability ───────────────────────────────────────────────────────

    @Test
    void healthProbesAndPrometheusScrapeWorkWithoutAuthentication() throws Exception {
        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        instanceClient.lookup("i-prom", "Bearer " + TestJwt.viewer(JWT_SECRET));
        MvcResult scrape = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn();
        String body = scrape.getResponse().getContentAsString();
        assertThat(body)
                .contains("instanceguard_instance_lookup_seconds_count")
                .contains("outcome=\"success\"")
                .contains("resilience4j_circuitbreaker")
                .contains("resilience4j_retry")
                .contains("jvm_memory_used_bytes");
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private LoginResponse loginResponse(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(username, password)))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readValue(result.getResponse().getContentAsByteArray(), LoginResponse.class);
    }

    private String login(String username, String password) throws Exception {
        return loginResponse(username, password).token();
    }

    private String loginBody(String username, String password) throws Exception {
        return jsonMapper.writeValueAsString(new LoginRequest(username, password));
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private ProblemPage page(MvcResult result) throws Exception {
        return jsonMapper.readValue(result.getResponse().getContentAsByteArray(), ProblemPage.class);
    }

    private static List<UUID> ids(ProblemPage page) {
        return page.items().stream().map(item -> item.id()).toList();
    }

    private double statusCounter(String to) {
        Counter counter = meterRegistry.find(ProblemApiMetrics.STATUS_CHANGES).tag("to", to).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static UUID uuid(int n) {
        return UUID.fromString("00000000-0000-0000-0000-%012d".formatted(n));
    }

    private void insertOpenProblem(UUID id, String instanceId, RuleCode ruleCode, Severity severity, Instant base) {
        insertProblem(id, instanceId, ruleCode, severity, ProblemStatus.OPEN, "dedupe:" + id, "Title " + id,
                "Description " + id, "{\"port\":22}", 1, base, base.plusSeconds(60), base);
    }

    private void insertProblem(UUID id,
                               String instanceId,
                               RuleCode ruleCode,
                               Severity severity,
                               ProblemStatus status,
                               String dedupeKey,
                               String title,
                               String description,
                               String evidence,
                               int occurrences,
                               Instant firstSeen,
                               Instant lastSeen,
                               Instant createdAt) {
        jdbcClient.sql("""
                        INSERT INTO detector.problems
                            (id, instance_id, rule_code, severity, status, dedupe_key, title, description,
                             remediation, evidence, occurrence_count, first_seen_at, last_seen_at, closed_at,
                             version, created_at, updated_at)
                        VALUES (:id, :instanceId, :ruleCode, :severity, :status, :dedupeKey, :title, :description,
                                :remediation, CAST(:evidence AS jsonb), :occurrences, :firstSeen, :lastSeen,
                                CASE WHEN :status = 'OPEN' THEN NULL ELSE CAST(:lastSeen AS timestamptz) END,
                                0, :createdAt, :createdAt)
                        """)
                .param("id", id)
                .param("instanceId", instanceId)
                .param("ruleCode", ruleCode.name())
                .param("severity", severity.name())
                .param("status", status.name())
                .param("dedupeKey", dedupeKey)
                .param("title", title)
                .param("description", description)
                .param("remediation", "Fix " + ruleCode.name())
                .param("evidence", evidence)
                .param("occurrences", occurrences)
                .param("firstSeen", utc(firstSeen))
                .param("lastSeen", utc(lastSeen))
                .param("createdAt", utc(createdAt))
                .update();
    }

    private void insertTransitionDirect(UUID problemId,
                                        ProblemStatus from,
                                        ProblemStatus to,
                                        UUID actorId,
                                        String note,
                                        Instant createdAt) {
        jdbcClient.sql("""
                        INSERT INTO detector.problem_transitions
                            (problem_id, from_status, to_status, actor_user_id, note, created_at)
                        VALUES (:problemId, :fromStatus, :toStatus, :actorId, :note, :createdAt)
                        """)
                .param("problemId", problemId)
                .param("fromStatus", from.name())
                .param("toStatus", to.name())
                .param("actorId", actorId)
                .param("note", note)
                .param("createdAt", utc(createdAt))
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
