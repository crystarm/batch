package ru.tsarin.merkle;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.tsarin.batch.Transfer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MerkleClientTest {

    private static final String BINARY = "application/octet-stream";
    private static final List<Transfer> BATCH = List.of(
            new Transfer(1, 2, 500), new Transfer(2, 3, 200), new Transfer(1, 3, 100));

    private record Request(String method, URI uri, String contentType, byte[] body) {}

    private static final Duration PAUSE = Duration.ofSeconds(10);
    private final AtomicLong now = new AtomicLong();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private MerkleClient client;

    private void start(Duration timeout, HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI(),
                        exchange.getRequestHeaders().getFirst("Content-Type"), exchange.getRequestBody().readAllBytes()));
                handler.handle(exchange);
            }
        });
        server.start();
        var baseUrl = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var breaker = new MerkleCircuitBreaker(2, PAUSE, now::get);
        client = new MerkleClient(baseUrl, Duration.ofSeconds(1), timeout, breaker, registry);
    }

    private void respond(int status, String type, byte[] body) throws IOException {
        start(Duration.ofSeconds(3), exchange -> {
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        });
    }

    @AfterEach
    void stop() {
        server.stop(0);
        client.close();
        registry.close();
    }

    @Test
    void sendsWholeBatchOnceAndReadsBinaryRoot() throws IOException {
        String root = "7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d";
        respond(200, BINARY, HexFormat.of().parseHex(root));

        assertThat(client.computeRoot(BATCH)).isEqualTo(new MerkleRoot(root));
        assertThat(requests).singleElement().satisfies(request -> {
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.uri()).isEqualTo(URI.create("/root"));
            assertThat(request.contentType()).isEqualTo(BINARY);
            assertThat(request.body()).isEqualTo(HexFormat.of().parseHex(
                    "0000000000000001000000000000000200000000000001f4" +
                    "0000000000000002000000000000000300000000000000c8" +
                    "000000000000000100000000000000030000000000000064"));
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 31, 33, 64})
    void rejectsWrongRootLength(int length) throws IOException {
        respond(200, BINARY, new byte[length]);
        assertFailure(InvalidMerkleResponseException.class);
    }

    @Test
    void rejectsNonBinaryResponse() throws IOException {
        respond(200, "text/plain", new byte[32]);
        assertFailure(InvalidMerkleResponseException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 302, 400})
    void rejectsUnexpectedStatus(int status) throws IOException {
        respond(status, BINARY, new byte[32]);
        assertFailure(InvalidMerkleResponseException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503})
    void treatsServerErrorsAsUnavailable(int status) throws IOException {
        respond(status, "text/plain", new byte[0]);
        assertFailure(MerkleUnavailableException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void timesOutWaitingForHeadersOrBody(boolean sendHeaders) throws IOException {
        var release = new CountDownLatch(1);
        start(Duration.ofMillis(500), exchange -> {
            exchange.getResponseHeaders().set("Content-Type", BINARY);
            if (sendHeaders) {
                exchange.sendResponseHeaders(200, 32);
            }
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (!sendHeaders) {
                exchange.sendResponseHeaders(200, 32);
            }
            exchange.getResponseBody().write(new byte[32]);
        });
        try {
            assertFailure(MerkleUnavailableException.class);
        } finally {
            release.countDown();
        }
    }

    @Test
    void successResetsTheConsecutiveFailureCount() throws IOException {
        start(Duration.ofSeconds(3), exchange -> {
            if (requests.size() == 2) {
                exchange.getResponseHeaders().set("Content-Type", BINARY);
                exchange.sendResponseHeaders(200, 32);
                exchange.getResponseBody().write(new byte[32]);
            } else {
                exchange.sendResponseHeaders(503, -1);
            }
        });
        expectUnavailable(1);
        assertThat(client.computeRoot(BATCH)).isEqualTo(MerkleRoot.fromBytes(new byte[32]));
        expectUnavailable(3);
        expectUnavailable(4);
        expectUnavailable(4);
    }

    @Test
    void retriesAfterEachPauseAndAllowsOnlyOneProbeUntilRecovery() throws Exception {
        var healthy = new AtomicBoolean();
        var probing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var root = MerkleRoot.fromBytes(new byte[32]);
        start(Duration.ofSeconds(5), exchange -> {
            if (!healthy.get()) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            probing.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            exchange.getResponseHeaders().set("Content-Type", BINARY);
            exchange.sendResponseHeaders(200, 32);
            exchange.getResponseBody().write(root.toBytes());
        });

        expectUnavailable(1);
        expectUnavailable(2);
        now.set(PAUSE.toNanos() - 1);
        expectUnavailable(2);
        now.incrementAndGet();
        expectUnavailable(3);
        healthy.set(true);
        expectUnavailable(3);

        var timer = registry.get("batch.merkle.http").timer();
        assertThat(timer.count()).isEqualTo(3);
        now.addAndGet(PAUSE.toNanos());
        var probe = CompletableFuture.supplyAsync(() -> client.computeRoot(BATCH));
        try {
            assertThat(probing.await(3, TimeUnit.SECONDS)).isTrue();
            expectUnavailable(4);
            assertThat(timer.count()).isEqualTo(3);
        } finally {
            release.countDown();
        }
        assertThat(probe.get(3, TimeUnit.SECONDS)).isEqualTo(root);
        assertThat(timer.count()).isEqualTo(4);
        assertThat(client.computeRoot(BATCH)).isEqualTo(root);
        assertThat(requests).hasSize(5);
    }

    private void expectUnavailable(int count) {
        assertThatThrownBy(() -> client.computeRoot(BATCH)).isInstanceOf(MerkleUnavailableException.class);
        assertThat(requests).hasSize(count);
    }

    private void assertFailure(Class<? extends RuntimeException> type) {
        assertThatThrownBy(() -> client.computeRoot(BATCH)).isInstanceOf(type);
        assertThat(requests).hasSize(1);
    }
}
