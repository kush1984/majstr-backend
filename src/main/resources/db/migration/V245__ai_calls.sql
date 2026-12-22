-- V245: what every model call costs (iteration-assistant-1-ai-calls).
--
-- ai_call      — one row per call to a model: whose bill it is, which flow, provider and model, the usage the
--                provider reported, the cost at the price of the day, how long it took and how it ended.
--                COUNTERS ONLY: no prompt, text, photo or audio is ever stored here.
-- ai_model_price — the price list, by (provider, model) and valid_from; a new price is a new row, so a past
--                call keeps the price it was made at (its price_snapshot) and the history stays readable.
-- ai_settings  — one row: the USD → UAH rate the admin screen converts with.
--
-- No JPA entity reads these tables (JdbcTemplate only), so ddl-auto: validate has nothing to check.

CREATE TABLE ai_call (
    id                 uuid PRIMARY KEY,
    -- Whose bill: the master; for the client portal and the bot, the owner of the object / the chat.
    user_id            uuid REFERENCES users (id) ON DELETE SET NULL,
    actor              varchar(20)    NOT NULL,
    flow               varchar(30)    NOT NULL,
    provider           varchar(20)    NOT NULL,
    model              varchar(80)    NOT NULL,
    -- input_tokens are the UNcached ones; cached = read from the prompt cache, cache_write = written to it.
    input_tokens       bigint         NOT NULL DEFAULT 0,
    output_tokens      bigint         NOT NULL DEFAULT 0,
    cached_tokens      bigint         NOT NULL DEFAULT 0,
    cache_write_tokens bigint         NOT NULL DEFAULT 0,
    audio_seconds      numeric(10, 2) NOT NULL DEFAULT 0,
    image_count        integer        NOT NULL DEFAULT 0,
    -- NULL = no price for this model on that day (the admin screen says so and offers to enter one).
    cost_usd           numeric(12, 6),
    price_snapshot     jsonb,
    duration_ms        integer        NOT NULL,
    status             varchar(20)    NOT NULL,
    retries            integer        NOT NULL DEFAULT 0,
    project_id         uuid REFERENCES projects (id) ON DELETE SET NULL,
    created_at         timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT ai_call_actor_check CHECK (actor IN ('MASTER', 'CLIENT', 'BOT', 'SYSTEM')),
    CONSTRAINT ai_call_status_check CHECK (status IN ('OK', 'ERROR', 'TIMEOUT', 'REFUSED_BY_BUDGET')),
    CONSTRAINT ai_call_counts_check CHECK (input_tokens >= 0 AND output_tokens >= 0 AND cached_tokens >= 0
        AND cache_write_tokens >= 0 AND audio_seconds >= 0 AND image_count >= 0 AND retries >= 0
        AND duration_ms >= 0)
);

CREATE INDEX ix_ai_call_created ON ai_call (created_at);
CREATE INDEX ix_ai_call_user_created ON ai_call (user_id, created_at);

CREATE TABLE ai_model_price (
    id                   uuid PRIMARY KEY,
    provider             varchar(20)    NOT NULL,
    model                varchar(80)    NOT NULL,
    -- USD per 1 000 000 tokens; audio in USD per minute.
    input_per_mtok       numeric(12, 6) NOT NULL DEFAULT 0,
    output_per_mtok      numeric(12, 6) NOT NULL DEFAULT 0,
    cached_per_mtok      numeric(12, 6) NOT NULL DEFAULT 0,
    cache_write_per_mtok numeric(12, 6) NOT NULL DEFAULT 0,
    audio_per_minute     numeric(12, 6) NOT NULL DEFAULT 0,
    valid_from           timestamptz    NOT NULL,
    note                 varchar(255),
    created_at           timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT ux_ai_model_price UNIQUE (provider, model, valid_from),
    CONSTRAINT ai_model_price_nonneg CHECK (input_per_mtok >= 0 AND output_per_mtok >= 0 AND cached_per_mtok >= 0
        AND cache_write_per_mtok >= 0 AND audio_per_minute >= 0)
);

CREATE TABLE ai_settings (
    id         integer PRIMARY KEY,
    usd_uah    numeric(10, 4) NOT NULL,
    updated_at timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT ai_settings_singleton CHECK (id = 1),
    CONSTRAINT ai_settings_rate_check CHECK (usd_uah > 0)
);

INSERT INTO ai_settings (id, usd_uah) VALUES (1, 42);
