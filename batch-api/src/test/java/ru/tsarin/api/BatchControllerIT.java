package ru.tsarin.api;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import ru.tsarin.batch.Transfer;
import ru.tsarin.db.PostgresTestConfiguration;
import ru.tsarin.merkle.MerkleClient;
import ru.tsarin.merkle.MerkleReference;
import ru.tsarin.merkle.MerkleRoot;
import ru.tsarin.merkle.MerkleUnavailableException;
import ru.tsarin.merkle.TransferEncoder;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration.class)
class BatchControllerIT {

    private static final String HEADER = "sender_id,recipient_id,amount\n";
    private static final String CSV = HEADER + "1,2,500\n2,3,200\n1,3,100\n";
    private static final MerkleRoot ROOT = new MerkleRoot(
            "7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JsonMapper json;

    @MockitoBean
    private MerkleClient merkleClient;

    @Test
    void readsUploadedBatchWithDuplicatesWhenMerkleServiceIsOffline() throws Exception {
        String csv = CSV + "1,3,100\n";
        var transfers = List.of(new Transfer(1, 2, 500), new Transfer(2, 3, 200),
                new Transfer(1, 3, 100), new Transfer(1, 3, 100));
        when(merkleClient.computeRoot(transfers)).thenReturn(ROOT).thenThrow(MerkleUnavailableException.class);

        var created = mvc.perform(post("/api/batches").contentType("text/csv").content(csv))
                .andExpect(status().isCreated())
                .andReturn().getResponse();
        long id = json.readTree(created.getContentAsByteArray()).get("id").longValue();
        try {
            verify(merkleClient).computeRoot(transfers);
            mvc.perform(get(created.getHeader("Location")))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                    .andExpect(content().json("""
                            {"id":%d,"rootHash":"%s","transfers":[
                                {"senderId":1,"recipientId":2,"amount":500},
                                {"senderId":2,"recipientId":3,"amount":200},
                                {"senderId":1,"recipientId":3,"amount":100},
                                {"senderId":1,"recipientId":3,"amount":100}
                            ]}
                            """.formatted(id, ROOT.hex()), JsonCompareMode.STRICT));
            verifyNoMoreInteractions(merkleClient);
        } finally {
            deleteBatch(id);
        }
    }

    static Stream<Arguments> verificationCases() {
        return Stream.of(
                Arguments.of(CSV, true),
                Arguments.of(CSV.replace("\n", "\r\n"), true),
                Arguments.of(CSV.replace("500", "501"), false),
                Arguments.of(CSV.replace("1,2,500", "9,2,500"), false),
                Arguments.of(CSV.replace("1,2,500", "1,9,500"), false),
                Arguments.of(HEADER + "2,3,200\n1,2,500\n1,3,100\n", false),
                Arguments.of(HEADER + "1,2,500\n2,3,200\n", false),
                Arguments.of(CSV + "1,3,100\n", false));
    }

    @ParameterizedTest
    @MethodSource("verificationCases")
    void verifiesWithoutChangingStoredBatch(String candidate, boolean matches,
                                           @Autowired HikariDataSource pool) throws Exception {
        when(merkleClient.computeRoot(anyList())).thenReturn(ROOT).thenAnswer(call -> {
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            List<Transfer> transfers = call.getArgument(0);
            return MerkleRoot.fromBytes(MerkleReference.root(TransferEncoder.encode(transfers)));
        });

        var created = mvc.perform(post("/api/batches").contentType("text/csv").content(CSV))
                .andExpect(status().isCreated())
                .andReturn().getResponse();
        long id = json.readTree(created.getContentAsByteArray()).get("id").longValue();
        try {
            String path = created.getHeader("Location");
            String before = mvc.perform(get(path)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            var batchCount = jdbc.queryForObject("SELECT count(*) FROM transfer_batch", Long.class);

            mvc.perform(post(path + "/verify").contentType("text/csv;charset=UTF-8").content(candidate))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                    .andExpect(content().json("{\"matches\":" + matches + "}", JsonCompareMode.STRICT));

            mvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(content().json(before, JsonCompareMode.STRICT));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM transfer_batch", Long.class)).isEqualTo(batchCount);
        } finally {
            deleteBatch(id);
        }
    }

    private void deleteBatch(long id) {
        jdbc.update("DELETE FROM batch_item WHERE batch_id = ?", id);
        jdbc.update("DELETE FROM transfer_batch WHERE id = ?", id);
    }
}
