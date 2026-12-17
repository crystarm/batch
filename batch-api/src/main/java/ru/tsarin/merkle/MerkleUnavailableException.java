package ru.tsarin.merkle;

public final class MerkleUnavailableException extends RuntimeException {

    MerkleUnavailableException(int status) {
        super("merkle-service returned HTTP " + status);
    }

    MerkleUnavailableException(Throwable cause) {
        super("Cannot reach merkle-service", cause);
    }
}
