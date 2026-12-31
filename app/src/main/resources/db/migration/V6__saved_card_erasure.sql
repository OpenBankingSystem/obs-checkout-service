-- New bank-confirmed deletions retain the operation identity, merchant, consent evidence and timestamps.
-- Any historical deletions require a separate retention decision by the bank.
ALTER TABLE checkout.saved_cards
    ADD COLUMN forgotten_at timestamptz,
    ALTER COLUMN customer_id DROP NOT NULL,
    ALTER COLUMN token_hash DROP NOT NULL,
    ALTER COLUMN masked_number DROP NOT NULL,
    ALTER COLUMN scheme DROP NOT NULL,
    ALTER COLUMN expiry DROP NOT NULL,
    ADD CONSTRAINT active_card_metadata CHECK (
        state = 'DELETED' OR (customer_id IS NOT NULL AND token_hash IS NOT NULL AND masked_number IS NOT NULL
            AND scheme IS NOT NULL AND expiry IS NOT NULL AND forgotten_at IS NULL)),
    ADD CONSTRAINT erased_card_metadata CHECK (
        state <> 'DELETED' OR (forgotten_at IS NOT NULL AND token IS NULL AND key_id IS NULL
            AND token_hash IS NULL AND customer_id IS NULL AND masked_number IS NULL AND scheme IS NULL AND expiry IS NULL))
        NOT VALID;
