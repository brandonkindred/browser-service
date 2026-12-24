-- Which instance owns an ACTIVE session, and until when. Both are nullable and have no default,
-- so the previous revision can keep inserting rows that omit them; its rows stay NULL.
ALTER TABLE browser_sessions
    ADD COLUMN owner_id         VARCHAR(64),
    ADD COLUMN lease_expires_at TIMESTAMPTZ;

-- For the recovery query: ACTIVE rows whose lease has lapsed.
CREATE INDEX idx_browser_sessions_status_lease ON browser_sessions (status, lease_expires_at);
