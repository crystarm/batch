package ru.tsarin.api;

import org.junit.jupiter.api.Test;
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
import ru.tsarin.merkle.MerkleRoot;
import ru.tsarin.merkle.MerkleUnavailableException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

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
        String csv = """
                sender_id,recipient_id,amount
                1,2,500
                2,3,200
                1,3,100
                1,3,100
                """;
        var transfers = List.of(new Transfer(1, 2, 500), new Transfer(2, 3, 200),
                new Transfer(1, 3, 100), new Transfer(1, 3, 100));
        var root = new MerkleRoot("7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d");
        when(merkleClient.computeRoot(transfers)).thenReturn(root).thenThrow(MerkleUnavailableException.class);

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
                            """.formatted(id, root.hex()), JsonCompareMode.STRICT));
            verifyNoMoreInteractions(merkleClient);
        } finally {
            jdbc.update("DELETE FROM batch_item WHERE batch_id = ?", id);
            jdbc.update("DELETE FROM transfer_batch WHERE id = ?", id);
        }
    }
}
