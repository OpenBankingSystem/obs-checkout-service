CREATE TABLE sessions (
    session_id uuid PRIMARY KEY DEFAULT uuidv7(),
    payment_id uuid NOT NULL UNIQUE,
    fingerprint char(64) NOT NULL,
    link_hash char(64) NOT NULL UNIQUE,
    processing_merchant_id varchar(64) NOT NULL,
    merchant_name varchar(255) NOT NULL,
    mcc char(4) NOT NULL,
    merchant_url varchar(1000) NOT NULL,
    order_id varchar(128) NOT NULL,
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency char(3) NOT NULL,
    description varchar(1000) NOT NULL,
    return_url varchar(1000) NOT NULL,
    expires_at timestamptz NOT NULL,
    state varchar(16) NOT NULL CHECK (state IN ('OPEN','PAID','REVERSED')),
    version bigint NOT NULL DEFAULT 0
);
-- The full number and CVV are never written here in the clear. "sealed" exists only during a 3-D Secure challenge
-- and cannot be opened without the secret kept by the buyer's browser.
CREATE TABLE attempts (
    attempt_id uuid PRIMARY KEY DEFAULT uuidv7(),
    session_id uuid NOT NULL REFERENCES sessions,
    state varchar(16) NOT NULL CHECK (state IN ('AUTHENTICATING','CHALLENGE','AUTHORIZING','APPROVED','DECLINED','ABANDONED')),
    masked_number varchar(19) NOT NULL CHECK (masked_number ~ '^[0-9]{6}[*]{2,9}[0-9]{4}$'),
    scheme varchar(32) NOT NULL,
    sealed bytea,
    transaction_id varchar(128),
    acs_url varchar(2048),
    creq varchar(8192),
    secure_version varchar(8),
    secure_status char(1),
    secure_eci varchar(2),
    authorization_code varchar(12),
    rrn varchar(12),
    decline_code varchar(64),
    created_at timestamptz NOT NULL,
    due_at timestamptz NOT NULL,
    CHECK (sealed IS NULL OR state = 'CHALLENGE')
);
CREATE INDEX attempts_session ON attempts (session_id, attempt_id);
-- A buyer cannot be charged by two attempts at once.
CREATE UNIQUE INDEX attempts_one_active ON attempts (session_id) WHERE state IN ('AUTHENTICATING','CHALLENGE','AUTHORIZING','APPROVED');
CREATE INDEX attempts_due ON attempts (due_at) WHERE state IN ('AUTHENTICATING','CHALLENGE','AUTHORIZING');
CREATE TABLE reports (
    session_id uuid NOT NULL REFERENCES sessions,
    version bigint NOT NULL,
    attempt_id uuid REFERENCES attempts,
    state varchar(16) NOT NULL CHECK (state IN ('PAID','DECLINED','REVERSED')),
    occurred_at timestamptz NOT NULL,
    tries int NOT NULL DEFAULT 0,
    available_at timestamptz NOT NULL,
    delivered_at timestamptz,
    PRIMARY KEY (session_id, version)
);
CREATE INDEX reports_waiting ON reports (available_at) WHERE delivered_at IS NULL;
