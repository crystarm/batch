package ru.tsarin.merkle;

import ru.tsarin.batch.Transfer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

public final class TransferEncoder {

    public static final int BYTES_PER_TRANSFER = 3 * Long.BYTES;

    private TransferEncoder() {
    }

    public static byte[] encode(List<Transfer> transfers) {
        if (transfers.isEmpty()) {
            throw new IllegalArgumentException("Expected at least one transfer");
        }

        int size = Math.multiplyExact(transfers.size(), BYTES_PER_TRANSFER);
        var buffer = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN);
        for (Transfer transfer : transfers) {
            buffer.putLong(transfer.senderId());
            buffer.putLong(transfer.recipientId());
            buffer.putLong(transfer.amount());
        }
        return buffer.array();
    }
}
