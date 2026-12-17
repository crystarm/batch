package ru.tsarin.batch;

import ru.tsarin.merkle.MerkleRoot;

import java.util.List;

public record StoredBatch(long id, MerkleRoot rootHash, List<Transfer> transfers) {

    public StoredBatch {
        transfers = List.copyOf(transfers);
    }
}
