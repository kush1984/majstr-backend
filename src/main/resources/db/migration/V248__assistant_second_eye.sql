-- V248: «Помічник» 2b — «Перевірка» and «Друге око» (iteration-assistant-2b).
--
-- assistant_session gains the CHECK step (between PRICE and SEND).
-- assistant_hint — what «Друге око» found for one run, and what became of it: SHOWN (offered in full), TEASED (FREE:
--   counted in the teaser, its words behind PRO), ACCEPTED («Так» — the line was added or changed), REJECTED
--   («Лишити»). The data for learning which hints help and for the teaser's conversion. `payload` is what «Так»
--   does (add a catalog row / set a line's price or quantity) — figures computed by code, never by a model.

ALTER TABLE assistant_session DROP CONSTRAINT assistant_session_step_check;
ALTER TABLE assistant_session ADD CONSTRAINT assistant_session_step_check
    CHECK (step IN ('TELL', 'PRICE', 'CHECK', 'SEND', 'DONE'));

CREATE TABLE assistant_hint (
    id          uuid PRIMARY KEY,
    session_id  uuid           NOT NULL REFERENCES assistant_session (id) ON DELETE CASCADE,
    owner_id    uuid           NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind        varchar(10)    NOT NULL,
    hint_key    varchar(120)   NOT NULL,
    title       varchar(255)   NOT NULL,
    detail      varchar(255),
    amount      numeric(15, 2) NOT NULL,
    payload     jsonb          NOT NULL,
    state       varchar(10)    NOT NULL,
    created_at  timestamptz    NOT NULL DEFAULT now(),
    decided_at  timestamptz,
    CONSTRAINT assistant_hint_kind_check CHECK (kind IN ('FORGOT', 'CHEAP', 'MISMATCH')),
    CONSTRAINT assistant_hint_state_check CHECK (state IN ('SHOWN', 'TEASED', 'ACCEPTED', 'REJECTED')),
    CONSTRAINT ux_assistant_hint UNIQUE (session_id, hint_key)
);

CREATE INDEX ix_assistant_hint_owner ON assistant_hint (owner_id, created_at);
