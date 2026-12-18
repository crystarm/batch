package ru.tsarin.api;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import ru.tsarin.db.PostgresTestConfiguration;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration.class)
@DirtiesContext
class BatchMetricsIT {

    private static HttpServer stub;

    @DynamicPropertySource
    static void startStub(DynamicPropertyRegistry registry) throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/root", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 32);
                exchange.getResponseBody().write(new byte[32]);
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
    void exportsHttpAndWriteTimersSeparately(@Autowired MockMvc mvc, @Autowired MeterRegistry registry) throws Exception {
        String csv = "sender_id,recipient_id,amount\n1,2,500\n2,3,200\n";
        var http = registry.get("batch.merkle.http").timer();
        var write = registry.get("batch.db.write").timer();

        String path = mvc.perform(post("/api/batches").contentType("text/csv").content(csv))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        assertThat(http.count()).isOne();
        assertThat(write.count()).isOne();
        assertThat(http.totalTime(TimeUnit.NANOSECONDS)).isPositive();
        assertThat(write.totalTime(TimeUnit.NANOSECONDS)).isPositive();

        mvc.perform(post(path + "/verify").contentType("text/csv").content(csv))
                .andExpect(status().isOk()).andExpect(jsonPath("$.matches").value(true));
        assertThat(http.count()).isEqualTo(2);
        assertThat(write.count()).isOne();

        String scrape = mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(scrape).contains("batch_merkle_http_seconds_count 2", "batch_db_write_seconds_count 1");
    }
}
