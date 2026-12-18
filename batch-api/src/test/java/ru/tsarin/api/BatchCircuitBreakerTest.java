package ru.tsarin.api;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import ru.tsarin.batch.BatchFingerprint;
import ru.tsarin.batch.BatchService;
import ru.tsarin.batch.StoredBatch;
import ru.tsarin.batch.Transfer;
import ru.tsarin.csv.TransferCsvParser;
import ru.tsarin.db.JdbcBatchRepository;
import ru.tsarin.merkle.MerkleClient;
import ru.tsarin.merkle.MerkleRoot;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = BatchController.class, properties = {"merkle.failure-threshold=2", "merkle.open-duration=1m"})
@Import({BatchService.class, TransferCsvParser.class, MerkleClient.class, SimpleMeterRegistry.class})
@DirtiesContext
class BatchCircuitBreakerTest {

    private static final AtomicInteger calls = new AtomicInteger();
    private static HttpServer stub;

    @MockitoBean
    private JdbcBatchRepository repository;

    @DynamicPropertySource
    static void startStub(DynamicPropertyRegistry registry) throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/root", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? 503 : 200, -1);
            }
        });
        stub.start();
        registry.add("merkle.base-url", () -> "http://127.0.0.1:" + stub.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        stub.stop(0);
    }

    @Test
    void sharesCircuitAcrossUploadAndVerificationButKeepsReadsAvailable(@Autowired MockMvc mvc) throws Exception {
        String csv = "sender_id,recipient_id,amount\n1,2,500\n";
        String path = "/api/batches";
        String verify = path + "/42/verify";
        var root = MerkleRoot.fromBytes(new byte[32]);
        when(repository.findFingerprint(42L)).thenReturn(Optional.of(new BatchFingerprint(1, root)));
        when(repository.findById(42L)).thenReturn(Optional.of(new StoredBatch(42L, root, List.of(new Transfer(1, 2, 500)))));

        mvc.perform(post(path).contentType("text/csv").content(csv)).andExpect(status().isServiceUnavailable());
        mvc.perform(post(verify).contentType("text/csv").content(csv)).andExpect(status().isBadGateway());
        assertThat(calls.get()).isEqualTo(2);

        mvc.perform(post(path).contentType("text/csv").content(csv)).andExpect(status().isServiceUnavailable());
        mvc.perform(post(verify).contentType("text/csv").content(csv)).andExpect(status().isServiceUnavailable());
        mvc.perform(get(path + "/42")).andExpect(status().isOk()).andExpect(jsonPath("$.transfers[0].amount").value(500));
        assertThat(calls.get()).isEqualTo(2);
    }
}
