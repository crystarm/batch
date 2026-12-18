package ru.tsarin.db;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Repository;
import ru.tsarin.batch.BatchFingerprint;
import ru.tsarin.batch.StoredBatch;
import ru.tsarin.batch.Transfer;
import ru.tsarin.merkle.MerkleRoot;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
public class JdbcBatchRepository {

    static final int INSERT_BATCH_SIZE = 1_000;

    private static final String INSERT_BATCH = """
            INSERT INTO transfer_batch (transfer_count, root_hash)
            VALUES (?, ?)
            RETURNING id
            """;
    private static final String INSERT_ITEM = """
            INSERT INTO batch_item (batch_id, position, sender_id, recipient_id, amount)
            VALUES (?, ?, ?, ?, ?)
            """;

    private static final String SELECT_BATCH = """
            SELECT transfer_count, root_hash FROM transfer_batch WHERE id = ?
            """;
    private static final String SELECT_ITEMS = """
            SELECT sender_id, recipient_id, amount FROM batch_item
            WHERE batch_id = ? ORDER BY position
            """;

    private final DataSource dataSource;
    private final Timer writeTimer;

    public JdbcBatchRepository(DataSource dataSource, MeterRegistry registry) {
        this.dataSource = dataSource;
        writeTimer = Timer.builder("batch.db.write")
                .description("Batch write transactions including commit or rollback")
                .register(registry);
    }

    public long save(List<Transfer> transfers, MerkleRoot root) throws SQLException {
        if (transfers.isEmpty()) {
            throw new IllegalArgumentException("Expected at least one transfer");
        }
        var items = List.copyOf(transfers);
        byte[] hash = root.toBytes();
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            var sample = Timer.start();
            try {
                long id = insertBatch(connection, items.size(), hash);
                insertItems(connection, id, items);
                connection.commit();
                return id;
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            } finally {
                sample.stop(writeTimer);
            }
        }
    }

    public Optional<StoredBatch> findById(long id) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            var result = readFingerprint(connection, id);
            if (result.isEmpty()) {
                return Optional.empty();
            }
            var fingerprint = result.get();
            var transfers = readItems(connection, id, fingerprint.transferCount());
            return Optional.of(new StoredBatch(id, fingerprint.rootHash(), transfers));
        }
    }

    public Optional<BatchFingerprint> findFingerprint(long id) throws SQLException {
        try (var connection = dataSource.getConnection()) {
            return readFingerprint(connection, id);
        }
    }

    private static Optional<BatchFingerprint> readFingerprint(Connection connection, long id) throws SQLException {
        try (var statement = connection.prepareStatement(SELECT_BATCH)) {
            statement.setLong(1, id);
            try (var batch = statement.executeQuery()) {
                if (!batch.next()) {
                    return Optional.empty();
                }
                var root = MerkleRoot.fromBytes(batch.getBytes("root_hash"));
                return Optional.of(new BatchFingerprint(batch.getInt("transfer_count"), root));
            }
        }
    }

    private static List<Transfer> readItems(Connection connection, long id, int count) throws SQLException {
        var transfers = new ArrayList<Transfer>(count);
        try (var statement = connection.prepareStatement(SELECT_ITEMS)) {
            statement.setLong(1, id);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    transfers.add(new Transfer(rows.getLong("sender_id"), rows.getLong("recipient_id"),
                            rows.getLong("amount")));
                }
            }
        }
        if (transfers.size() != count) {
            throw new SQLException("Transfer count mismatch for batch " + id);
        }
        return transfers;
    }

    private static long insertBatch(Connection connection, int count, byte[] hash) throws SQLException {
        try (var statement = connection.prepareStatement(INSERT_BATCH)) {
            statement.setInt(1, count);
            statement.setBytes(2, hash);
            try (var result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("INSERT INTO transfer_batch returned no ID");
                }
                return result.getLong(1);
            }
        }
    }

    private static void insertItems(Connection connection, long batchId, List<Transfer> items) throws SQLException {
        try (var statement = connection.prepareStatement(INSERT_ITEM)) {
            int position = 0;
            for (Transfer item : items) {
                statement.setLong(1, batchId);
                statement.setInt(2, ++position);
                statement.setLong(3, item.senderId());
                statement.setLong(4, item.recipientId());
                statement.setLong(5, item.amount());
                statement.addBatch();

                // Bound the driver's pending parameters without committing partial batches.
                if (position % INSERT_BATCH_SIZE == 0 || position == items.size()) {
                    executeInserts(statement);
                }
            }
        }
    }

    private static void executeInserts(PreparedStatement statement) throws SQLException {
        for (int updated : statement.executeBatch()) {
            if (updated != 1 && updated != Statement.SUCCESS_NO_INFO) {
                throw new SQLException("Unexpected batch_item insert count: " + updated);
            }
        }
    }
}
