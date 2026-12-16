package ru.tsarin.merkle;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

import static ru.tsarin.merkle.TransferEncoder.BYTES_PER_TRANSFER;

public final class MerkleReference {

    private MerkleReference() {
    }

    public static byte[] root(byte[] body) throws NoSuchAlgorithmException {
        if (body.length == 0 || body.length % BYTES_PER_TRANSFER != 0) {
            throw new IllegalArgumentException("Expected a non-empty sequence of complete transfers");
        }

        var sha256 = MessageDigest.getInstance("SHA-256");
        List<byte[]> level = new ArrayList<>();
        for (int offset = 0; offset < body.length; offset += BYTES_PER_TRANSFER) {
            sha256.update(body, offset, BYTES_PER_TRANSFER);
            level.add(sha256.digest());
        }

        while (level.size() > 1) {
            List<byte[]> parents = new ArrayList<>();
            for (int i = 0; i < level.size(); i += 2) {
                byte[] left = level.get(i);
                byte[] right = i + 1 < level.size() ? level.get(i + 1) : left;
                sha256.update(left);
                parents.add(sha256.digest(right));
            }
            level = parents;
        }
        return level.getFirst();
    }
}
