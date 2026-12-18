package ru.tsarin.merkle;

public final class MerkleUnavailableException extends RuntimeException {

    MerkleUnavailableException() {
        super("Circuit breaker for merkle-service is open");
    }

    MerkleUnavailableException(int status) {
        super("merkle-service returned HTTP " + status);
    }

    MerkleUnavailableException(Throwable cause) {
        super("Cannot reach merkle-service", cause);
    }
}
