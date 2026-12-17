package ru.tsarin.merkle;

public final class InvalidMerkleResponseException extends RuntimeException {

    InvalidMerkleResponseException(String message) {
        super(message);
    }

    InvalidMerkleResponseException(Throwable cause) {
        super("Invalid response from merkle-service", cause);
    }
}
