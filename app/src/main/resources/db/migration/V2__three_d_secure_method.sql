-- Before the authentication the issuer may look at the browser in a hidden frame. The card waits sealed, as during a challenge.
ALTER TABLE attempts ADD COLUMN method_url varchar(2048), ADD COLUMN method_data varchar(4096);
ALTER TABLE attempts DROP CONSTRAINT attempts_state_check, DROP CONSTRAINT attempts_check;
ALTER TABLE attempts ADD CONSTRAINT attempts_state_check CHECK (state IN ('AUTHENTICATING','METHOD','CHALLENGE','AUTHORIZING','APPROVED','DECLINED','ABANDONED')),
    ADD CONSTRAINT attempts_sealed_check CHECK (sealed IS NULL OR state IN ('METHOD','CHALLENGE'));
DROP INDEX attempts_one_active, attempts_due;
CREATE UNIQUE INDEX attempts_one_active ON attempts (session_id) WHERE state IN ('AUTHENTICATING','METHOD','CHALLENGE','AUTHORIZING','APPROVED');
CREATE INDEX attempts_due ON attempts (due_at) WHERE state IN ('AUTHENTICATING','METHOD','CHALLENGE','AUTHORIZING');
