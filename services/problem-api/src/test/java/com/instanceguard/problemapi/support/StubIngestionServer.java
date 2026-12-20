package com.instanceguard.problemapi.support;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Minimal controllable HTTP stub for ingestion-service's internal instance endpoint. Backed by
 * the JDK {@link HttpServer} so resilience tests exercise the real {@code RestClient}, timeouts,
 * retries, and circuit breaker without an external dependency.
 */
public final class StubIngestionServer implements AutoCloseable {

    private static final String CONTEXT_PATH = "/internal/v1/instances/";

    @FunctionalInterface
    public interface Handler {
        StubResponse handle(String instanceId, String authorizationHeader);
    }

    public record StubResponse(int status, String body, Duration delay) {

        public static StubResponse ok(String body) {
            return new StubResponse(200, body, Duration.ZERO);
        }

        public static StubResponse status(int status) {
            return new StubResponse(status, "{\"code\":\"STUB\"}", Duration.ZERO);
        }

        public static StubResponse delayed(int status, String body, Duration delay) {
            return new StubResponse(status, body, delay);
        }
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final AtomicReference<Handler> handler = new AtomicReference<>(StubIngestionServer::defaultHandler);
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicReference<String> lastAuthorization = new AtomicReference<>();

    public StubIngestionServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to start stub ingestion server", ex);
        }
        executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "stub-ingestion");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext(CONTEXT_PATH, exchange -> {
            String path = exchange.getRequestURI().getPath();
            String instanceId = path.substring(CONTEXT_PATH.length());
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            lastAuthorization.set(authorization);
            requestCount.incrementAndGet();

            StubResponse response;
            try {
                response = handler.get().handle(instanceId, authorization);
            } catch (RuntimeException ex) {
                response = StubResponse.status(500);
            }
            try {
                if (response.delay() != null && !response.delay().isZero()) {
                    Thread.sleep(response.delay().toMillis());
                }
                byte[] body = response.body() == null
                        ? new byte[0]
                        : response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                if (body.length == 0) {
                    exchange.sendResponseHeaders(response.status(), -1);
                    exchange.close();
                } else {
                    exchange.sendResponseHeaders(response.status(), body.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // Client timed out or disconnected before the delayed response was written.
            }
        });
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        handler.set(StubIngestionServer::defaultHandler);
        requestCount.set(0);
        lastAuthorization.set(null);
    }

    public void setHandler(Handler newHandler) {
        handler.set(newHandler);
    }

    public int requestCount() {
        return requestCount.get();
    }

    public String lastAuthorization() {
        return lastAuthorization.get();
    }

    public static String instanceJson(String instanceId, String hostname) {
        return """
                {"instanceId":"%s","hostname":"%s","region":"eu-frankfurt-1","os":"Ubuntu 24.04",\
                "tags":{"env":"test"},"registeredAt":"2026-01-01T00:00:00Z","lastSeenAt":"2026-01-02T00:00:00Z"}"""
                .formatted(instanceId, hostname);
    }

    private static StubResponse defaultHandler(String instanceId, String authorizationHeader) {
        return StubResponse.ok(instanceJson(instanceId, "host-" + instanceId));
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
