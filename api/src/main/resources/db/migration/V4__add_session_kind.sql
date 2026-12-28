-- Which surface opened the session. The default lets the previous revision keep inserting rows
-- that omit the column: it records /v1 sessions only.
ALTER TABLE browser_sessions
    ADD COLUMN session_kind VARCHAR(16) NOT NULL DEFAULT 'V1';
