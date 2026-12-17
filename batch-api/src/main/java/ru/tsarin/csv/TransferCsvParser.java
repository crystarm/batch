package ru.tsarin.csv;

import org.springframework.stereotype.Component;
import ru.tsarin.batch.Transfer;

import java.util.ArrayList;
import java.util.List;

@Component
public final class TransferCsvParser {

    private static final String HEADER = "sender_id,recipient_id,amount";
    private static final int MAX_TRANSFERS = 1_000_000;

    public List<Transfer> parse(String csv) {
        var lines = csv.lines().iterator();
        if (!lines.hasNext() || !HEADER.equals(lines.next())) {
            throw new InvalidCsvException(1, "Expected header: " + HEADER);
        }
        if (!lines.hasNext()) {
            throw new InvalidCsvException(2, "Expected at least one transfer");
        }

        var transfers = new ArrayList<Transfer>();
        int lineNumber = 2;
        while (lines.hasNext()) {
            if (transfers.size() == MAX_TRANSFERS) {
                throw new BatchTooLargeException(MAX_TRANSFERS);
            }
            transfers.add(parseRow(lines.next(), lineNumber));
            lineNumber++;
        }
        return List.copyOf(transfers);
    }

    private static Transfer parseRow(String row, int lineNumber) {
        String[] fields = row.split(",", -1);
        if (fields.length != 3) {
            throw new InvalidCsvException(lineNumber, "Expected exactly three fields");
        }

        long senderId = parseLong(fields[0], "sender_id", lineNumber);
        long recipientId = parseLong(fields[1], "recipient_id", lineNumber);
        long amount = parseLong(fields[2], "amount", lineNumber);
        try {
            return new Transfer(senderId, recipientId, amount);
        } catch (IllegalArgumentException ex) {
            throw new InvalidCsvException(lineNumber, ex.getMessage(), ex);
        }
    }

    private static long parseLong(String value, String field, int lineNumber) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new InvalidCsvException(lineNumber, field + " must be a 64-bit integer", ex);
        }
    }
}
