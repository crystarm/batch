package ru.tsarin.csv;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.tsarin.batch.Transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class TransferCsvParserTest {

    private static final String HEADER = "sender_id,recipient_id,amount";
    private final TransferCsvParser parser = new TransferCsvParser();

    @Test
    void preservesOrderAndDuplicatesWithLfAndCrlf() {
        String csv = """
                sender_id,recipient_id,amount
                1,2,500
                2,3,200
                1,3,100
                1,2,500
                """;

        var transfers = parser.parse(csv);

        assertThat(transfers).containsExactly(
                new Transfer(1, 2, 500),
                new Transfer(2, 3, 200),
                new Transfer(1, 3, 100),
                new Transfer(1, 2, 500));
        assertThat(parser.parse(csv.replace("\n", "\r\n"))).isEqualTo(transfers);
    }

    @Test
    void acceptsFullLongRangeWithoutFinalNewline() {
        String csv = HEADER + "\n9223372036854775807,4294967296,9223372036854775807";

        assertThat(parser.parse(csv)).containsExactly(
                new Transfer(Long.MAX_VALUE, 4_294_967_296L, Long.MAX_VALUE));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "1,2,500",
            "recipient_id,sender_id,amount\n1,2,500",
            "sender_id,recipient_id\n1,2,500",
            "sender_id,recipient_id,amount,extra\n1,2,500"
    })
    void rejectsMissingOrIncorrectHeader(String csv) {
        assertThat(assertInvalidAt(csv, 1)).hasMessageContaining(HEADER);
    }

    @ParameterizedTest
    @ValueSource(strings = {HEADER, HEADER + "\n", HEADER + "\r\n"})
    void rejectsHeaderWithoutTransfers(String csv) {
        assertInvalidAt(csv, 2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1,2", "1,2,3,", "1,2,3,4"})
    void rejectsWrongFieldCountWithoutSkippingLines(String row) {
        assertInvalidAt(HEADER + "\n1,2,500\n" + row + "\n2,3,200", 3);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            ",2,3                     | sender_id",
            "1,,3                     | recipient_id",
            "1,2,                     | amount",
            "0,2,3                    | sender_id",
            "1,0,3                    | recipient_id",
            "1,2,0                    | amount",
            "-1,2,3                   | sender_id",
            "1,-2,3                   | recipient_id",
            "1,2,-3                   | amount",
            "a,2,3                    | sender_id",
            "1,2,1.5                  | amount",
            "9223372036854775808,2,3  | sender_id",
            "1,9223372036854775808,3  | recipient_id",
            "1,2,9223372036854775808  | amount"
    })
    void reportsLineAndFieldOfInvalidNumber(String row, String field) {
        String csv = HEADER + "\r\n1,2,500\r\n2,3,200\r\n" + row;

        assertThat(assertInvalidAt(csv, 4)).hasMessageContaining(field);
    }

    private InvalidCsvException assertInvalidAt(String csv, int lineNumber) {
        var error = catchThrowableOfType(InvalidCsvException.class, () -> parser.parse(csv));
        assertThat(error).hasMessageContaining("line " + lineNumber);
        assertThat(error.lineNumber()).isEqualTo(lineNumber);
        return error;
    }
}
