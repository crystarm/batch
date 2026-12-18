package ru.tsarin.merkle;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

final class MerkleCircuitBreaker {

    private enum State { CLOSED, OPEN, HALF_OPEN }

    private final int threshold;
    private final long openNanos;
    private final LongSupplier nanoTime;
    private State state = State.CLOSED;
    private int failures;
    private long openedAt;
    private long generation;

    MerkleCircuitBreaker(int threshold, Duration openDuration, LongSupplier nanoTime) {
        if (threshold < 1 || !openDuration.isPositive()) {
            throw new IllegalArgumentException("Merkle failure threshold and open duration must be positive");
        }
        this.threshold = threshold;
        this.openNanos = openDuration.toNanos();
        this.nanoTime = nanoTime;
    }

    MerkleRoot execute(Supplier<MerkleRoot> request) {
        long ticket = acquire();
        MerkleRoot root;
        try {
            root = request.get();
        } catch (RuntimeException | Error ex) {
            complete(ticket, ex);
            throw ex;
        }
        complete(ticket, null);
        return root;
    }

    private synchronized long acquire() {
        if (state == State.CLOSED) {
            return generation;
        }
        if (state == State.HALF_OPEN || nanoTime.getAsLong() - openedAt < openNanos) {
            throw new MerkleUnavailableException();
        }
        state = State.HALF_OPEN;
        return generation;
    }

    private synchronized void complete(long ticket, Throwable error) {
        // Requests already in flight when the circuit opened must not affect recovery.
        if (ticket != generation) {
            return;
        }
        if (error == null) {
            failures = 0;
            state = State.CLOSED;
        } else if (error instanceof MerkleUnavailableException || error instanceof InvalidMerkleResponseException) {
            if (state == State.HALF_OPEN || ++failures >= threshold) {
                generation++;
                openedAt = nanoTime.getAsLong();
                state = State.OPEN;
            }
        } else if (state == State.HALF_OPEN) {
            // A local failure didn't test the service. Allow another probe immediately.
            state = State.OPEN;
        }
    }
}
