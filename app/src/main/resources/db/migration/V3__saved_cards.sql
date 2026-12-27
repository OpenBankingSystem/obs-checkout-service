-- ONCE: an ordinary payment. RECURRING: the buyer also lets the shop charge the card later. MERCHANT: such a later charge, without a page.
ALTER TABLE sessions ADD COLUMN customer_id varchar(64), ADD COLUMN kind varchar(16) NOT NULL DEFAULT 'ONCE' CHECK (kind IN ('ONCE','RECURRING','MERCHANT')),
    ADD CONSTRAINT sessions_customer_check CHECK (kind = 'ONCE' OR customer_id IS NOT NULL);
ALTER TABLE attempts ADD COLUMN save_card boolean NOT NULL DEFAULT false, ADD COLUMN saved_card_id uuid;
-- The number stays in the bank: here is only its token, encrypted, for one customer of one shop.
CREATE TABLE saved_cards (
    card_id uuid PRIMARY KEY,
    processing_merchant_id varchar(64) NOT NULL,
    customer_id varchar(64) NOT NULL,
    token bytea,
    token_hash char(64) NOT NULL,
    masked_number varchar(19) NOT NULL CHECK (masked_number ~ '^[0-9]{6}[*]{2,9}[0-9]{4}$'),
    scheme varchar(32) NOT NULL,
    expiry char(4) NOT NULL,
    -- The attempt in which the buyer allowed charges without them.
    consent_attempt_id uuid REFERENCES attempts (attempt_id),
    state varchar(16) NOT NULL CHECK (state IN ('ACTIVE','DELETING','DELETED')),
    created_at timestamptz NOT NULL,
    CHECK ((token IS NULL) = (state = 'DELETED'))
);
CREATE UNIQUE INDEX saved_cards_active ON saved_cards (processing_merchant_id, customer_id, token_hash) WHERE state = 'ACTIVE';
CREATE INDEX saved_cards_deleting ON saved_cards (created_at) WHERE state = 'DELETING';
