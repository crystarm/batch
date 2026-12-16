package ru.tsarin.csv;

public final class InvalidCsvException extends IllegalArgumentException {

    private final int lineNumber;

    InvalidCsvException(int lineNumber, String message) {
        this(lineNumber, message, null);
    }

    InvalidCsvException(int lineNumber, String message, Throwable cause) {
        super("CSV line " + lineNumber + ": " + message, cause);
        this.lineNumber = lineNumber;
    }

    public int lineNumber() {
        return lineNumber;
    }
}
