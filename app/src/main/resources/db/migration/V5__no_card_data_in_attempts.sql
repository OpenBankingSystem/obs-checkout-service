-- Drain pre-upgrade METHOD and CHALLENGE attempts first. Validation stops the upgrade
-- if a previous worker still holds a card. Never delete an in-flight payment here.
ALTER TABLE checkout.attempts ADD CONSTRAINT attempts_no_persisted_card CHECK (sealed IS NULL);
