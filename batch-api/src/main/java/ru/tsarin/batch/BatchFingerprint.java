package ru.tsarin.batch;

import ru.tsarin.merkle.MerkleRoot;

// Duplicating an unpaired leaf can leave the root unchanged even when the count differs.
public record BatchFingerprint(int transferCount, MerkleRoot rootHash) {}
