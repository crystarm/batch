package ru.tsarin.csv;

public final class BatchTooLargeException extends RuntimeException {

    BatchTooLargeException(int limit) {
        super("A batch cannot contain more than " + limit + " transfers");
    }
}
