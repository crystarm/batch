package ru.tsarin.batch;

import ru.tsarin.merkle.MerkleRoot;

public record CreatedBatch(long id, MerkleRoot rootHash) {}
