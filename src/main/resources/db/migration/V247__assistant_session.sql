-- V247: «Помічник» — the assistant's steps kept on the server (iteration-assistant-2a).
--
-- assistant_session — one run of «Розкажи → Ціна → Клієнту»: where it stands, the object and estimate it made,
--   the 1–2 things it did not hear and asks about, and the times (first word → sent) the «Готово» screen reads.
--   A master who leaves half-way finds it on the home screen («Продовжити — крок N»), on any device.
--   `heard_text` is the master's own words, kept ONLY until they became an estimate (the verified-email wait
--   needs them); it is cleared as soon as the estimate exists.
--
-- estimates.text_sent_at — the estimate went to the client as TEXT without a link (owner's decision,
--   2026-12-22): the status stays DRAFT (DRAFT → SENT is still «the link left the app»), but «Клієнт мовчить»
--   (stage 4) has a date to count from. No entity maps it: the assistant writes it with SQL.

CREATE TABLE assistant_session (
    id            uuid PRIMARY KEY,
    owner_id      uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    project_id    uuid        REFERENCES projects (id) ON DELETE SET NULL,
    estimate_id   uuid        REFERENCES estimates (id) ON DELETE SET NULL,
    step          varchar(10) NOT NULL,
    heard_text    text,
    waiting_email boolean     NOT NULL DEFAULT false,
    questions     jsonb,
    started_at    timestamptz NOT NULL DEFAULT now(),
    priced_at     timestamptz,
    sent_at       timestamptz,
    sent_as       varchar(10),
    dismissed_at  timestamptz,
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT assistant_session_step_check CHECK (step IN ('TELL', 'PRICE', 'SEND', 'DONE')),
    CONSTRAINT assistant_session_sent_as_check CHECK (sent_as IS NULL OR sent_as IN ('TEXT', 'LINK', 'PDF')),
    CONSTRAINT assistant_session_text_length CHECK (heard_text IS NULL OR length(heard_text) <= 4000)
);

CREATE INDEX ix_assistant_session_owner ON assistant_session (owner_id, updated_at DESC);

ALTER TABLE estimates ADD COLUMN text_sent_at timestamptz;
