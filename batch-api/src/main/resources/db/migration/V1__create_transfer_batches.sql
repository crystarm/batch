CREATE TABLE transfer_batch (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    uploaded_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    transfer_count INTEGER NOT NULL CHECK (transfer_count > 0),
    root_hash BYTEA NOT NULL CHECK (octet_length(root_hash) = 32)
);

CREATE TABLE batch_item (
    batch_id BIGINT NOT NULL REFERENCES transfer_batch (id),
    position INTEGER NOT NULL CHECK (position > 0),
    sender_id BIGINT NOT NULL CHECK (sender_id > 0),
    recipient_id BIGINT NOT NULL CHECK (recipient_id > 0),
    amount BIGINT NOT NULL CHECK (amount > 0),
    PRIMARY KEY (batch_id, position)
);
