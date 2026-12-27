-- Wisp Server v2.3.0 — Persistent Runtime Server Settings (Registration Policy)

CREATE TABLE IF NOT EXISTS server_settings (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    require_invite BOOLEAN NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
