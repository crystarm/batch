package ru.tsarin.merkle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.tsarin.batch.Transfer;
import ru.tsarin.csv.TransferCsvParser;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class MerkleProtocolTest {

    @Test
    void matchesSharedTransferBytesLeavesAndPrefixRoots() throws IOException, NoSuchAlgorithmException {
        var hex = HexFormat.of();
        var transfers = new ArrayList<Transfer>();
        var expectedBody = new StringBuilder();
        var vectors = readVectors();
        assertThat(vectors).hasSize(5);

        for (String line : vectors) {
            String[] fields = line.split("\t");
            assertThat(fields).hasSize(6);
            transfers.add(new Transfer(Long.parseLong(fields[0]), Long.parseLong(fields[1]),
                    Long.parseLong(fields[2])));
            expectedBody.append(fields[3]);

            byte[] body = TransferEncoder.encode(transfers);
            assertThat(body).hasSize(24 * transfers.size());
            assertThat(hex.formatHex(body)).isEqualTo(expectedBody.toString());
            assertThat(hex.formatHex(MerkleReference.root(hex.parseHex(fields[3]))))
                    .as("leaf %d", transfers.size()).isEqualTo(fields[4]);
            assertThat(hex.formatHex(MerkleReference.root(body)))
                    .as("root for %d transfers", transfers.size()).isEqualTo(fields[5]);
        }
    }

    private static List<String> readVectors() throws IOException {
        try (var input = MerkleProtocolTest.class.getResourceAsStream("/test-vectors/merkle.tsv")) {
            assertThat(input).isNotNull();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().skip(1).toList();
        }
    }

    @Test
    void matchesReadmeCsv() throws NoSuchAlgorithmException {
        var transfers = new TransferCsvParser().parse("""
                sender_id,recipient_id,amount
                1,2,500
                2,3,200
                1,3,100
                """);
        var root = MerkleRoot.fromBytes(MerkleReference.root(TransferEncoder.encode(transfers)));

        assertThat(root.hex()).isEqualTo("7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d");
    }

    @Test
    void duplicatingLastLeafPreservesRootButReorderingChangesIt() throws NoSuchAlgorithmException {
        var a = new Transfer(1, 2, 500);
        var b = new Transfer(2, 3, 200);
        var c = new Transfer(1, 3, 100);
        byte[] root = MerkleReference.root(TransferEncoder.encode(List.of(a, b, c)));

        assertThat(MerkleReference.root(TransferEncoder.encode(List.of(a, b, c, c)))).isEqualTo(root);
        assertThat(MerkleReference.root(TransferEncoder.encode(List.of(b, a, c)))).isNotEqualTo(root);
    }

    @Test
    void rejectsEmptyBatch() {
        assertThatIllegalArgumentException().isThrownBy(() -> TransferEncoder.encode(List.of()));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 23, 25, 47})
    void rejectsInvalidRequestLength(int length) {
        assertThatIllegalArgumentException().isThrownBy(() -> MerkleReference.root(new byte[length]));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 31, 33, 64})
    void rejectsInvalidResponseLength(int length) {
        assertThatIllegalArgumentException().isThrownBy(() -> MerkleRoot.fromBytes(new byte[length]));
    }

    @Test
    void serializesRootAsLowercaseHexWithLeadingZeros() {
        byte[] bytes = new byte[32];
        bytes[31] = (byte) 0xaf;
        var mapper = JsonMapper.builder().build();

        assertThat(mapper.writeValueAsString(MerkleRoot.fromBytes(bytes)))
                .isEqualTo("\"" + "00".repeat(31) + "af\"");
    }
}
