-- V250: «Помічник» 4 — nudges for the master (iteration-assistant-4).
--
-- estimates.sent_at — when the estimate left the app as a link (DRAFT → SENT). Until now only the status said it was
--   sent, never when; «Клієнт мовчить» counts from it (or from text_sent_at, V247, whichever came first). Backfilled
--   from updated_at for SENT rows — an approximation that only matters inside the 14-day window, and those rows are
--   older than that in practice.
-- estimates.client_viewed_at — the last time a client page showing this estimate was opened (the public estimate or
--   the project portal); «відкрив учора, але не підписав». Never stamped by the master's own preview.
-- estimates.agreed_offline — SIGNED by the master's «Погоджено усно» (owner, 2026-12-23), not by the client online:
--   the client's page and the PDF say so, the admin counts it apart.
--
-- nudge_state — one row per (kind, thing): reminders delivered (a DAY it was shown or pushed), the last such day,
--   «Завтра» (snoozed_until), «Не нагадувати про цей» (muted). nudge_pref — a kind switched off or on («Я →
--   Підказки»); no row = the kind's default. nudge_event — what happened, for the admin (no client data in any of them).

ALTER TABLE estimates ADD COLUMN sent_at timestamptz;
ALTER TABLE estimates ADD COLUMN client_viewed_at timestamptz;
ALTER TABLE estimates ADD COLUMN agreed_offline boolean NOT NULL DEFAULT false;

UPDATE estimates SET sent_at = updated_at WHERE status = 'SENT' AND sent_at IS NULL;

CREATE TABLE nudge_state (
    id            uuid PRIMARY KEY,
    owner_id      uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind          varchar(20) NOT NULL,
    entity_id     uuid        NOT NULL,
    reminders     integer     NOT NULL DEFAULT 0,
    last_shown_on date,
    pushed_on     date,
    snoozed_until timestamptz,
    muted         boolean     NOT NULL DEFAULT false,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT nudge_state_kind_check
        CHECK (kind IN ('ESTIMATE_NOT_SENT', 'CLIENT_SILENT', 'ACT_NOT_SIGNED', 'CLIENT_OWES')),
    CONSTRAINT nudge_state_reminders_check CHECK (reminders BETWEEN 0 AND 2),
    CONSTRAINT ux_nudge_state UNIQUE (owner_id, kind, entity_id)
);

CREATE TABLE nudge_pref (
    owner_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind     varchar(20) NOT NULL,
    enabled  boolean     NOT NULL,
    PRIMARY KEY (owner_id, kind),
    CONSTRAINT nudge_pref_kind_check
        CHECK (kind IN ('ESTIMATE_NOT_SENT', 'CLIENT_SILENT', 'ACT_NOT_SIGNED', 'CLIENT_OWES'))
);

CREATE TABLE nudge_event (
    id         uuid PRIMARY KEY,
    owner_id   uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind       varchar(20) NOT NULL,
    entity_id  uuid,
    action     varchar(20) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT nudge_event_kind_check
        CHECK (kind IN ('ESTIMATE_NOT_SENT', 'CLIENT_SILENT', 'ACT_NOT_SIGNED', 'CLIENT_OWES')),
    CONSTRAINT nudge_event_action_check
        CHECK (action IN ('SHOWN', 'PUSHED', 'SNOOZED', 'MUTED', 'UNMUTED', 'KIND_OFF', 'KIND_ON', 'REMIND_CLIENT',
                          'OPENED', 'AGREED'))
);

CREATE INDEX ix_nudge_event_created ON nudge_event (created_at);
CREATE INDEX ix_estimates_sent_at ON estimates (sent_at) WHERE status = 'SENT';
