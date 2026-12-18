package ru.tsarin.db;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.tsarin.batch.BatchFingerprint;
import ru.tsarin.batch.StoredBatch;
import ru.tsarin.batch.Transfer;
import ru.tsarin.merkle.MerkleReference;
import ru.tsarin.merkle.MerkleRoot;
import ru.tsarin.merkle.TransferEncoder;

import java.security.NoSuchAlgorithmException;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.tsarin.db.JdbcBatchRepository.INSERT_BATCH_SIZE;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
class JdbcBatchRepositoryIT {

    @Autowired
    private JdbcBatchRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void preservesDuplicatesAndFullWidthValuesInOriginalOrder() throws SQLException, NoSuchAlgorithmException {
        var repeated = new Transfer(4_294_967_296L, Long.MAX_VALUE, 500);
        var other = new Transfer(2, 3, Long.MAX_VALUE);
        assertSaved(List.of(repeated, other, repeated));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, INSERT_BATCH_SIZE, INSERT_BATCH_SIZE + 1})
    void savesFullAndPartialJdbcBatches(int count) throws SQLException, NoSuchAlgorithmException {
        var transfers = IntStream.rangeClosed(1, count)
                .mapToObj(i -> new Transfer(1, 2, i))
                .toList();
        assertSaved(transfers);
    }

    private void assertSaved(List<Transfer> transfers) throws SQLException, NoSuchAlgorithmException {
        byte[] root = MerkleReference.root(TransferEncoder.encode(transfers));
        long id = repository.save(transfers, MerkleRoot.fromBytes(root));
        try {
            assertThat(id).isPositive();
            var batch = jdbc.queryForMap("SELECT transfer_count, root_hash FROM transfer_batch WHERE id = ?", id);
            assertThat(batch.get("transfer_count")).isEqualTo(transfers.size());
            assertThat((byte[]) batch.get("root_hash")).isEqualTo(root);

            var saved = jdbc.query("""
                    SELECT position, sender_id, recipient_id, amount FROM batch_item
                    WHERE batch_id = ? ORDER BY position
                    """, (row, index) -> {
                assertThat(row.getInt("position")).isEqualTo(index + 1);
                return new Transfer(row.getLong("sender_id"), row.getLong("recipient_id"), row.getLong("amount"));
            }, id);
            assertThat(saved).containsExactlyElementsOf(transfers);
            assertThat(repository.findById(id)).contains(new StoredBatch(id, MerkleRoot.fromBytes(root), transfers));
        } finally {
            jdbc.update("DELETE FROM batch_item WHERE batch_id = ?", id);
            jdbc.update("DELETE FROM transfer_batch WHERE id = ?", id);
        }
    }

    @Test
    void readsFingerprintWithoutLoadingItems() throws SQLException {
        var root = new MerkleRoot("01".repeat(32));
        long id = jdbc.queryForObject("""
                INSERT INTO transfer_batch (transfer_count, root_hash) VALUES (3, ?) RETURNING id
                """, Long.class, root.toBytes());
        try {
            // Deliberately omit the items: a full batch read would fail the row count check.
            assertThat(repository.findFingerprint(id)).contains(new BatchFingerprint(3, root));
        } finally {
            jdbc.update("DELETE FROM transfer_batch WHERE id = ?", id);
        }
        assertThat(repository.findFingerprint(id)).isEmpty();
    }

    @Test
    void readsByPositionRatherThanInsertionOrder() throws SQLException, NoSuchAlgorithmException {
        var transfers = List.of(new Transfer(9, 3, 500), new Transfer(1, 2, 200));
        var root = MerkleRoot.fromBytes(MerkleReference.root(TransferEncoder.encode(transfers)));
        long id = jdbc.queryForObject("""
                INSERT INTO transfer_batch (transfer_count, root_hash) VALUES (2, ?) RETURNING id
                """, Long.class, root.toBytes());
        try {
            jdbc.update("""
                    INSERT INTO batch_item (batch_id, position, sender_id, recipient_id, amount)
                    VALUES (?, 2, 1, 2, 200), (?, 1, 9, 3, 500)
                    """, id, id);
            assertThat(repository.findById(id)).contains(new StoredBatch(id, root, transfers));
        } finally {
            jdbc.update("DELETE FROM batch_item WHERE batch_id = ?", id);
            jdbc.update("DELETE FROM transfer_batch WHERE id = ?", id);
        }
        assertThat(repository.findById(id)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {2, INSERT_BATCH_SIZE + 1})
    void rollsBackHeaderAndAllEarlierRowsOnConstraintViolation(
            int rejectedPosition, @Autowired MeterRegistry registry) throws NoSuchAlgorithmException {
        var timer = registry.get("batch.db.write").timer();
        long writes = timer.count();
        var transfers = Collections.nCopies(rejectedPosition, new Transfer(1, 2, 500));
        var root = MerkleRoot.fromBytes(MerkleReference.root(TransferEncoder.encode(transfers)));
        var before = rowCounts();

        // The domain only accepts valid transfers. Fail inside PostgreSQL, not during validation.
        jdbc.execute("""
                ALTER TABLE batch_item ADD CONSTRAINT test_reject_position
                CHECK (position <> %d) NOT VALID
                """.formatted(rejectedPosition));
        try {
            assertThatThrownBy(() -> repository.save(transfers, root))
                    .hasMessageContaining("test_reject_position")
                    .isInstanceOfSatisfying(BatchUpdateException.class,
                            error -> assertThat(error.getSQLState()).isEqualTo("23514"));
            assertThat(rowCounts()).isEqualTo(before);
            assertThat(timer.count()).isEqualTo(writes + 1);
        } finally {
            jdbc.execute("ALTER TABLE batch_item DROP CONSTRAINT test_reject_position");
        }
    }

    private record RowCounts(long batches, long items) {}

    private RowCounts rowCounts() {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM transfer_batch), (SELECT count(*) FROM batch_item)
                """, (row, _) -> new RowCounts(row.getLong(1), row.getLong(2)));
    }

    @Test
    void rejectsEmptyBatchBeforeWriting() {
        var root = MerkleRoot.fromBytes(new byte[32]);
        var before = rowCounts();
        assertThatIllegalArgumentException().isThrownBy(() -> repository.save(List.of(), root));
        assertThat(rowCounts()).isEqualTo(before);
    }
}
