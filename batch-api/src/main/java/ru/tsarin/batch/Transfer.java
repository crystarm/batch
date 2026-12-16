package ru.tsarin.batch;

public record Transfer(long senderId, long recipientId, long amount) {

    public Transfer {
        requirePositive(senderId, "sender_id");
        requirePositive(recipientId, "recipient_id");
        requirePositive(amount, "amount");
    }

    private static void requirePositive(long value, String field) {
        if (value <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }
}
