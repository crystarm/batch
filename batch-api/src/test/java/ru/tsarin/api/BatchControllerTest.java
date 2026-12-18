package ru.tsarin.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import ru.tsarin.batch.BatchFingerprint;
import ru.tsarin.batch.BatchService;
import ru.tsarin.batch.Transfer;
import ru.tsarin.csv.TransferCsvParser;
import ru.tsarin.db.JdbcBatchRepository;
import ru.tsarin.merkle.InvalidMerkleResponseException;
import ru.tsarin.merkle.MerkleClient;
import ru.tsarin.merkle.MerkleRoot;
import ru.tsarin.merkle.MerkleUnavailableException;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BatchController.class)
@Import({BatchService.class, TransferCsvParser.class})
class BatchControllerTest {

    private static final String PATH = "/api/batches";
    private static final String VERIFY_PATH = PATH + "/{id}/verify";
    private static final String HEADER = "sender_id,recipient_id,amount\n";
    private static final String CSV = HEADER + "1,2,500\n2,3,200\n1,3,100\n";
    private static final List<Transfer> TRANSFERS = List.of(
            new Transfer(1, 2, 500), new Transfer(2, 3, 200), new Transfer(1, 3, 100));
    private static final MerkleRoot ROOT = new MerkleRoot(
            "7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d");

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private MerkleClient merkleClient;

    @MockitoBean
    private JdbcBatchRepository repository;

    @Test
    void computesRootBeforeSavingAndReturnsCreatedBatch() throws Exception {
        when(merkleClient.computeRoot(TRANSFERS)).thenReturn(ROOT);
        when(repository.save(TRANSFERS, ROOT)).thenReturn(42L);

        mvc.perform(post(PATH).contentType("text/csv;charset=UTF-8").content(CSV))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/batches/42"))
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                .andExpect(content().json("""
                        {"id":42,"rootHash":"%s"}
                        """.formatted(ROOT.hex()), JsonCompareMode.STRICT));

        var order = inOrder(merkleClient, repository);
        order.verify(merkleClient).computeRoot(TRANSFERS);
        order.verify(repository).save(TRANSFERS, ROOT);
        verifyNoMoreInteractions(merkleClient, repository);
    }

    @Test
    void returnsNotFoundForUnknownBatchWithoutComputingRoot() throws Exception {
        when(repository.findById(42L)).thenReturn(Optional.empty());

        mvc.perform(get(PATH + "/{id}", 42L))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Batch 42 not found"));

        verify(repository).findById(42L);
        verifyNoInteractions(merkleClient);
    }

    @Test
    void rejectsMalformedBatchIdBeforeQueryingStorage() throws Exception {
        mvc.perform(get(PATH + "/not-a-number"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(merkleClient, repository);
    }

    @Test
    void reportsInvalidLineBeforeComputingOrSaving() throws Exception {
        mvc.perform(post(PATH).contentType("text/csv").content(HEADER + "1,2,500\n2,3,0"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.lineNumber").value(3))
                .andExpect(jsonPath("$.detail").value(containsString("amount")));

        verifyNoInteractions(merkleClient, repository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1,2,500", HEADER})
    void rejectsMissingHeaderOrTransfers(String csv) throws Exception {
        mvc.perform(post(PATH).contentType("text/csv").content(csv))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.lineNumber").value(csv.equals(HEADER) ? 2 : 1));
        verifyNoInteractions(merkleClient, repository);
    }

    @Test
    void rejectsUnsupportedContentType() throws Exception {
        mvc.perform(post(PATH).contentType("text/plain").content(CSV))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(merkleClient, repository);
    }

    @Test
    void rejectsBatchesExceedingMerkleServiceLimit() throws Exception {
        mvc.perform(post(PATH).contentType("text/csv").content(HEADER + "1,2,3\n".repeat(1_000_001)))
                .andExpect(status().isContentTooLarge());
        verifyNoInteractions(merkleClient, repository);
    }

    @Test
    void returns503WithoutSavingWhenMerkleServiceIsUnavailable() throws Exception {
        when(merkleClient.computeRoot(TRANSFERS)).thenThrow(MerkleUnavailableException.class);

        mvc.perform(post(PATH).contentType("text/csv").content(CSV))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));

        verify(merkleClient).computeRoot(TRANSFERS);
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsInvalidMerkleResponseWithoutSaving() throws Exception {
        when(merkleClient.computeRoot(TRANSFERS)).thenThrow(InvalidMerkleResponseException.class);

        mvc.perform(post(PATH).contentType("text/csv").content(CSV))
                .andExpect(status().isBadGateway());

        verifyNoInteractions(repository);
    }

    @Test
    void verificationRejectsAnExtraTransferEvenWithTheSameRoot() throws Exception {
        var repeated = List.of(TRANSFERS.get(0), TRANSFERS.get(1), TRANSFERS.get(2), TRANSFERS.get(2));
        when(repository.findFingerprint(42L)).thenReturn(Optional.of(new BatchFingerprint(3, ROOT)));
        when(merkleClient.computeRoot(repeated)).thenReturn(ROOT);

        mvc.perform(post(VERIFY_PATH, 42L).contentType("text/csv").content(CSV + "1,3,100\n"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"matches\":false}", JsonCompareMode.STRICT));

        var order = inOrder(repository, merkleClient);
        order.verify(repository).findFingerprint(42L);
        order.verify(merkleClient).computeRoot(repeated);
        verifyNoMoreInteractions(repository, merkleClient);
    }

    @Test
    void verificationReturns404WithoutComputingForUnknownBatch() throws Exception {
        when(repository.findFingerprint(42L)).thenReturn(Optional.empty());

        mvc.perform(post(VERIFY_PATH, 42L).contentType("text/csv").content(CSV))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Batch 42 not found"));

        verify(repository).findFingerprint(42L);
        verifyNoMoreInteractions(repository, merkleClient);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", HEADER, HEADER + "1,2,-1"})
    void verificationRejectsInvalidCsvBeforeReadingOrComputing(String csv) throws Exception {
        mvc.perform(post(VERIFY_PATH, 42L).contentType("text/csv").content(csv))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.lineNumber").exists());
        verifyNoInteractions(repository, merkleClient);
    }

    @Test
    void verificationRequiresCsv() throws Exception {
        mvc.perform(post(VERIFY_PATH, 42L).contentType("text/plain").content(CSV))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(repository, merkleClient);
    }

    @Test
    void verificationDoesNotReportComputationFailureAsMismatch() throws Exception {
        when(repository.findFingerprint(42L)).thenReturn(Optional.of(new BatchFingerprint(3, ROOT)));
        when(merkleClient.computeRoot(TRANSFERS)).thenThrow(MerkleUnavailableException.class);

        mvc.perform(post(VERIFY_PATH, 42L).contentType("text/csv").content(CSV))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.matches").doesNotExist());

        verify(repository).findFingerprint(42L);
        verify(merkleClient).computeRoot(TRANSFERS);
        verifyNoMoreInteractions(repository, merkleClient);
    }

    @Test
    void doesNotExposeDatabaseDetailsOnFailure() throws Exception {
        when(merkleClient.computeRoot(TRANSFERS)).thenReturn(ROOT);
        when(repository.save(TRANSFERS, ROOT)).thenThrow(new SQLException("internal DB details", "08006"));

        mvc.perform(post(PATH).contentType("text/csv").content(CSV))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(not(containsString("internal DB details"))));
    }
}
