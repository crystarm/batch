package ru.tsarin.db;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.SQLException;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
class DatabaseMigrationIT {

    private static final String INSERT_BATCH = "INSERT INTO transfer_batch (transfer_count, root_hash) VALUES (?, ?)";
    private static final String INSERT_ITEM = """
            INSERT INTO batch_item (batch_id, position, sender_id, recipient_id, amount)
            VALUES (?, ?, ?, ?, ?)
            """;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @Test
    void hikariConnectsToTestContainer(@Autowired PostgreSQLContainer postgres) {
        assertThat(jdbc.getDataSource()).isInstanceOfSatisfying(HikariDataSource.class,
                pool -> assertThat(pool.getJdbcUrl()).isEqualTo(postgres.getJdbcUrl()));
    }

    @Test
    void rerunningFlywayPreservesCommittedData() {
        byte[] root = HexFormat.of().parseHex("4717f5061ec91ab51308076b641a4c0415eb2e442c91bafec1c5be4df57346d5");
        long id = insertBatch(1, root);
        try {
            jdbc.update(INSERT_ITEM, id, 1, 1, 2, 500);

            flyway.validate();
            assertThat(flyway.migrate().migrationsExecuted).isZero();

            var row = jdbc.queryForMap("""
                    SELECT uploaded_at, transfer_count, root_hash, position, sender_id, recipient_id, amount
                    FROM transfer_batch b JOIN batch_item i ON i.batch_id = b.id
                    WHERE b.id = ?
                    """, id);
            assertThat(row.get("uploaded_at")).isNotNull();
            assertThat((byte[]) row.get("root_hash")).isEqualTo(root);
            assertThat(row).containsEntry("transfer_count", 1).containsEntry("position", 1)
                    .containsEntry("sender_id", 1L).containsEntry("recipient_id", 2L).containsEntry("amount", 500L);
        } finally {
            jdbc.update("DELETE FROM batch_item WHERE batch_id = ?", id);
            jdbc.update("DELETE FROM transfer_batch WHERE id = ?", id);
        }
    }

    @Test
    void rejectsEmptyBatchesAndInvalidHashes() {
        assertViolation("23514", INSERT_BATCH, 0, new byte[32]);
        assertViolation("23514", INSERT_BATCH, 1, new byte[31]);
        assertViolation("23514", INSERT_BATCH, 1, new byte[33]);
        assertViolation("23502", INSERT_BATCH, 1, null);
    }

    @Test
    void rejectsItemsWithoutABatch() {
        assertViolation("23503", INSERT_ITEM, Long.MAX_VALUE, 1, 1, 2, 500);
    }

    @Test
    @Transactional
    void positionsAreUniqueOnlyWithinABatch() {
        long first = insertBatch(2, new byte[32]);
        long second = insertBatch(1, new byte[32]);
        jdbc.update(INSERT_ITEM, first, 1, 1, 2, 500);
        jdbc.update(INSERT_ITEM, first, 2, 1, 2, 500);
        jdbc.update(INSERT_ITEM, second, 1, 1, 2, 500);

        assertViolation("23505", INSERT_ITEM, first, 1, 2, 3, 200);
    }

    @ParameterizedTest
    @CsvSource({"0,1,2,500", "1,0,2,500", "1,1,-2,500", "1,1,2,0"})
    @Transactional
    void rejectsNonPositiveFields(int position, long sender, long recipient, long amount) {
        long id = insertBatch(1, new byte[32]);
        assertViolation("23514", INSERT_ITEM, id, position, sender, recipient, amount);
    }

    private long insertBatch(int count, byte[] root) {
        return jdbc.queryForObject(INSERT_BATCH + " RETURNING id", Long.class, count, root);
    }

    private void assertViolation(String state, String sql, Object... params) {
        assertThatThrownBy(() -> jdbc.update(sql, params))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOfSatisfying(SQLException.class,
                        error -> assertThat(error.getSQLState()).isEqualTo(state));
    }
}
