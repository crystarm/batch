package ru.tsarin.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;
import ru.tsarin.batch.Transfer;
import ru.tsarin.db.PostgresTestConfiguration;
import ru.tsarin.merkle.MerkleReference;
import ru.tsarin.merkle.TransferEncoder;

import java.net.URI;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@Import({PostgresTestConfiguration.class, MerkleServiceTestConfiguration.class})
@DirtiesContext
class BatchGpuE2E {

    private static final List<Transfer> SAMPLE = List.of(
            new Transfer(1, 2, 500), new Transfer(2, 3, 200), new Transfer(1, 3, 100),
            new Transfer(1, 3, 100), new Transfer(4_294_967_296L, Long.MAX_VALUE, 256));
    private static final MediaType CSV = MediaType.parseMediaType("text/csv");

    private record Created(long id, String rootHash) {}
    private record Batch(long id, String rootHash, List<Transfer> transfers) {}

    private RestClient api;

    @BeforeEach
    void connect(@LocalServerPort int port) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(30));
        api = RestClient.builder().baseUrl("http://127.0.0.1:" + port).requestFactory(factory).build();
    }

    @ParameterizedTest(name = "{0} transfers")
    @ValueSource(ints = {1, 2, 3, 4, 5, 1_001, 4_097})
    void verifiesCsvOnGpuWithoutChangingOriginal(int count) throws NoSuchAlgorithmException {
        var transfers = IntStream.range(0, count).mapToObj(i -> SAMPLE.get(i % SAMPLE.size())).toList();
        String csv = transfers.stream()
                .map(t -> t.senderId() + "," + t.recipientId() + "," + t.amount())
                .collect(Collectors.joining("\n", "sender_id,recipient_id,amount\n", "\n"));
        String expectedRoot = HexFormat.of().formatHex(MerkleReference.root(TransferEncoder.encode(transfers)));

        var response = api.post().uri("/api/batches").contentType(CSV).body(csv).retrieve().toEntity(Created.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var created = response.getBody();
        assertThat(created).isNotNull();
        assertThat(created.id()).isPositive();
        assertThat(created.rootHash()).isEqualTo(expectedRoot);
        String path = "/api/batches/" + created.id();
        assertThat(response.getHeaders().getLocation()).isEqualTo(URI.create(path));

        var before = read(path);
        assertThat(before).isEqualTo(new Batch(created.id(), expectedRoot, transfers));
        verify(path, csv, true);
        verify(path, csv.replace("\n", "\r\n"), true);
        verify(path, csv.replaceFirst("1,2,500", "1,2,501"), false);
        if (count == 3) {
            verify(path, csv + "1,3,100\n", false);
        }
        assertThat(read(path)).isEqualTo(before);
    }

    private Batch read(String path) {
        var response = api.get().uri(path).retrieve().toEntity(Batch.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private void verify(String path, String csv, boolean matches) {
        var response = api.post().uri(path + "/verify").contentType(CSV).body(csv).retrieve()
                .toEntity(new ParameterizedTypeReference<Map<String, Object>>() {});
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(Map.of("matches", matches));
    }
}
