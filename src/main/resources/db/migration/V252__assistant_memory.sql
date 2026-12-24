-- «Помічник» remembers the master (iteration-assistant-6). Nothing is learned silently and no model is trained: every
-- row below is something he did (a correction, «Лишити» three times) or a counter.
--
-- assistant_session gains:
--   line_words        — his heard words per line ({"<item id or question key>": "words"}): what a «Це не та робота»
--                       correction teaches; cleared when the price is sent, put away, or after 30 days.
--   composed          — the lines as «Помічник» made them ([{"itemId", "name", "quantity"}]); compared with the
--                       estimate when it is sent, then cleared — only the counters stay (assistant_quality).
--   skipped_questions — questions he answered «Не треба».
--   undo              — the last correction, so «Скасувати» returns both the line and the memory.
--   sample            — a run on the training sample («Спробувати на прикладі»): no figure, nudge or memory reads it.
ALTER TABLE assistant_session ADD COLUMN line_words jsonb;
ALTER TABLE assistant_session ADD COLUMN composed jsonb;
ALTER TABLE assistant_session ADD COLUMN skipped_questions integer NOT NULL DEFAULT 0;
ALTER TABLE assistant_session ADD COLUMN undo jsonb;
ALTER TABLE assistant_session ADD COLUMN sample boolean NOT NULL DEFAULT false;

-- The line an accepted FORGOT hint added — «Ви додали забуте» counts it only while it is still in the estimate.
ALTER TABLE assistant_hint ADD COLUMN item_id uuid;

-- «Більше не раджу»: three «Лишити» in a row on the same hint in different estimates. FORGOT by its rule, CHEAP by the
-- work's name; MISMATCH is never muted. «Так» resets the count, «Повернути» deletes the row.
CREATE TABLE assistant_hint_mute (
    id               uuid         PRIMARY KEY,
    owner_id         uuid         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind             varchar(10)  NOT NULL,
    rule_key         varchar(300) NOT NULL,
    label            varchar(255) NOT NULL,
    rejections       integer      NOT NULL DEFAULT 0,
    last_estimate_id uuid,
    muted_at         timestamptz,
    updated_at       timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT assistant_hint_mute_kind_check CHECK (kind IN ('FORGOT', 'CHEAP')),
    CONSTRAINT ux_assistant_hint_mute UNIQUE (owner_id, rule_key)
);

-- What became of «Помічник»'s lines by the time the price was sent — counters only, no words, no names, no sums.
CREATE TABLE assistant_quality (
    id               uuid        PRIMARY KEY,
    owner_id         uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    session_id       uuid        UNIQUE REFERENCES assistant_session (id) ON DELETE SET NULL,
    sent_at          timestamptz NOT NULL DEFAULT now(),
    unchanged        integer     NOT NULL,
    quantity_changed integer     NOT NULL,
    replaced         integer     NOT NULL,
    deleted          integer     NOT NULL,
    added            integer     NOT NULL,
    skipped          integer     NOT NULL,
    CONSTRAINT assistant_quality_counts_check CHECK (unchanged >= 0 AND quantity_changed >= 0 AND replaced >= 0
        AND deleted >= 0 AND added >= 0 AND skipped >= 0)
);

CREATE INDEX ix_assistant_quality_sent ON assistant_quality (sent_at);
