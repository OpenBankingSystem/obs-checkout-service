-- Stolen cards are tested on many payments at once, so attempts are also counted by the buyer's address, kept only as a keyed hash.
ALTER TABLE attempts ADD COLUMN client_hash char(64);
CREATE INDEX attempts_client ON attempts (client_hash, created_at) WHERE client_hash IS NOT NULL;
ALTER TABLE sessions ADD COLUMN wallet_tries int NOT NULL DEFAULT 0;
-- Which service key has sealed the token; null means the key that was used before this column.
ALTER TABLE saved_cards ADD COLUMN key_id char(16);
