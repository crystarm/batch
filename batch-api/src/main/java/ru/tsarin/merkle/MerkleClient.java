package ru.tsarin.merkle;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import ru.tsarin.batch.Transfer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import static org.springframework.http.MediaType.APPLICATION_OCTET_STREAM;

@Component
public final class MerkleClient implements AutoCloseable {

    private final HttpClient http;
    private final RestClient client;
    private final MerkleCircuitBreaker breaker;
    private final Timer requestTimer;

    @Autowired
    public MerkleClient(@Value("${merkle.base-url}") URI baseUrl,
                        @Value("${merkle.connect-timeout}") Duration connectTimeout,
                        @Value("${merkle.response-timeout}") Duration responseTimeout,
                        @Value("${merkle.failure-threshold}") int failureThreshold,
                        @Value("${merkle.open-duration}") Duration openDuration,
                        MeterRegistry registry) {
        this(baseUrl, connectTimeout, responseTimeout,
                new MerkleCircuitBreaker(failureThreshold, openDuration, System::nanoTime), registry);
    }

    MerkleClient(URI baseUrl, Duration connectTimeout, Duration responseTimeout,
                 MerkleCircuitBreaker breaker, MeterRegistry registry) {
        this.breaker = breaker;
        requestTimer = Timer.builder("batch.merkle.http")
                .description("HTTP requests to merkle-service including response validation")
                .register(registry);
        if (baseUrl.getHost() == null || !("http".equalsIgnoreCase(baseUrl.getScheme())
                || "https".equalsIgnoreCase(baseUrl.getScheme()))) {
            throw new IllegalArgumentException("Expected an HTTP(S) base URL for merkle-service");
        }
        if (!responseTimeout.isPositive()) {
            throw new IllegalArgumentException("Merkle response timeout must be positive");
        }
        http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(responseTimeout);
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public MerkleRoot computeRoot(List<Transfer> transfers) {
        return breaker.execute(() -> requestRoot(transfers));
    }

    private MerkleRoot requestRoot(List<Transfer> transfers) {
        var request = client.post().uri("/root")
                .contentType(APPLICATION_OCTET_STREAM)
                .accept(APPLICATION_OCTET_STREAM)
                .body(TransferEncoder.encode(transfers));
        try {
            return requestTimer.record(() -> request.exchangeForRequiredValue((_, response) -> readRoot(response)));
        } catch (ResourceAccessException ex) {
            throw new MerkleUnavailableException(ex);
        }
    }

    private static MerkleRoot readRoot(ClientHttpResponse response) throws IOException {
        var status = response.getStatusCode();
        if (status.is5xxServerError()) {
            throw new MerkleUnavailableException(status.value());
        }
        if (status != HttpStatus.OK) {
            throw new InvalidMerkleResponseException("Unexpected merkle-service status: " + status.value());
        }
        try {
            if (!APPLICATION_OCTET_STREAM.includes(response.getHeaders().getContentType())) {
                throw new InvalidMerkleResponseException("Expected application/octet-stream from merkle-service");
            }
            // One extra byte detects an oversized root without buffering the entire response.
            return MerkleRoot.fromBytes(response.getBody().readNBytes(MerkleRoot.BYTE_LENGTH + 1));
        } catch (IllegalArgumentException ex) {
            throw new InvalidMerkleResponseException(ex);
        }
    }

    @Override
    public void close() {
        http.close();
    }
}
