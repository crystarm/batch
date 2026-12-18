package ru.tsarin.batch;

import org.springframework.stereotype.Service;
import ru.tsarin.csv.TransferCsvParser;
import ru.tsarin.db.JdbcBatchRepository;
import ru.tsarin.merkle.MerkleClient;

import java.sql.SQLException;

@Service
public class BatchService {

    private final TransferCsvParser parser;
    private final MerkleClient merkleClient;
    private final JdbcBatchRepository repository;

    public BatchService(TransferCsvParser parser, MerkleClient merkleClient, JdbcBatchRepository repository) {
        this.parser = parser;
        this.merkleClient = merkleClient;
        this.repository = repository;
    }

    public CreatedBatch create(String csv) throws SQLException {
        var transfers = parser.parse(csv);
        var root = merkleClient.computeRoot(transfers);
        long id = repository.save(transfers, root);
        return new CreatedBatch(id, root);
    }

    public StoredBatch get(long id) throws SQLException {
        return repository.findById(id).orElseThrow(() -> new BatchNotFoundException(id));
    }

    public VerificationResult verify(long id, String csv) throws SQLException {
        var transfers = parser.parse(csv);
        var stored = repository.findFingerprint(id).orElseThrow(() -> new BatchNotFoundException(id));
        var candidate = new BatchFingerprint(transfers.size(), merkleClient.computeRoot(transfers));
        return new VerificationResult(stored.equals(candidate));
    }
}
