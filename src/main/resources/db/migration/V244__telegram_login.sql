-- «Увійти через Telegram» (iteration-telegram-login): Telegram's own OpenID Connect sign-in.
--
-- 1. users.telegram_id / telegram_username — the Telegram account he signs in with (the numeric id from the
--    ID token's `id` claim, which for a private chat with our bot equals telegram_link.chat_id). Unique: one
--    Telegram account opens one Majstr account. The name and username are what we keep; the photo never is
--    (owner, 2026-12-22).
-- 2. users.password_set — whether he knows a password of his own. An account made through Google or
--    Telegram gets a random one he never sees; «Відв'язати Telegram» is refused while Telegram is his only way
--    in. Every existing account counts as «set» — we cannot tell, and Google is another way in anyway.
-- 3. telegram_login_request — one sign-in under way: the state's hash, the browser's secret hash (the tab
--    that started it), the PKCE verifier, the nonce; one-time, 10 minutes. mode LINK = «Прив'язати Telegram»
--    from the profile, user_id is who asked.
-- 4. telegram_signup_pending — a Telegram account the server has checked that is not yet a Majstr account:
--    waits for the one email field, one-time, 15 minutes.

ALTER TABLE users ADD COLUMN telegram_id BIGINT;
ALTER TABLE users ADD COLUMN telegram_username VARCHAR(64);
ALTER TABLE users ADD COLUMN password_set BOOLEAN NOT NULL DEFAULT TRUE;
CREATE UNIQUE INDEX ux_users_telegram_id ON users (telegram_id) WHERE telegram_id IS NOT NULL;

COMMENT ON COLUMN users.telegram_id IS 'The Telegram account he signs in with (V244); NULL = never.';
COMMENT ON COLUMN users.telegram_username IS 'Its @username as Telegram sent it at sign-in (V244); no photo is kept.';
COMMENT ON COLUMN users.password_set IS
    'He knows a password of his own (V244). FALSE for an account made through Google or Telegram until he sets one.';

CREATE TABLE telegram_login_request (
    state_hash    VARCHAR(64) PRIMARY KEY,
    browser_hash  VARCHAR(64) NOT NULL,
    code_verifier VARCHAR(128) NOT NULL,
    nonce         VARCHAR(64) NOT NULL,
    mode          VARCHAR(10) NOT NULL CHECK (mode IN ('LOGIN', 'LINK')),
    user_id       UUID REFERENCES users(id) ON DELETE CASCADE,
    expires_at    TIMESTAMPTZ NOT NULL,
    CHECK ((mode = 'LINK') = (user_id IS NOT NULL))
);
CREATE INDEX idx_telegram_login_request_expires ON telegram_login_request (expires_at);

CREATE TABLE telegram_signup_pending (
    token_hash  VARCHAR(64) PRIMARY KEY,
    telegram_id BIGINT NOT NULL,
    full_name   VARCHAR(255),
    username    VARCHAR(64),
    expires_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_telegram_signup_pending_expires ON telegram_signup_pending (expires_at);
