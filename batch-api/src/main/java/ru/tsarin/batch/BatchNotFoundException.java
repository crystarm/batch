package ru.tsarin.batch;

public final class BatchNotFoundException extends RuntimeException {

    BatchNotFoundException(long id) {
        super("Batch " + id + " not found");
    }
}
