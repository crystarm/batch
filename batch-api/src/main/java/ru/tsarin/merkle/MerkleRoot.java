package ru.tsarin.merkle;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.HexFormat;
import java.util.regex.Pattern;

public record MerkleRoot(@JsonValue String hex) {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    public MerkleRoot {
        if (!SHA256_HEX.matcher(hex).matches()) {
            throw new IllegalArgumentException("Expected 64 lowercase hex digits");
        }
    }

    public static MerkleRoot fromBytes(byte[] bytes) {
        if (bytes.length != 32) {
            throw new IllegalArgumentException("Expected a 32-byte Merkle root");
        }
        return new MerkleRoot(HexFormat.of().formatHex(bytes));
    }
}
