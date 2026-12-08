-- «Розмітка на фото», step 1 (iteration-photo-markup): dimensions, openings, numbered points and
-- labels drawn over an object photo, plus the «Приховані роботи» stamp. A BETA, switched on per master
-- by the admin.
--
-- The photo itself is never touched. The markup is a separate VECTOR layer (the PWA's JSON document,
-- kept as text: the server checks its outer shape and size, the app owns its meaning), and the picture
-- the client sees — portal, photos link, PDF — is a composite the app rendered from it, stored beside
-- the original. One markup per photo; it goes with the photo (cascade). Its composite blob is deleted
-- by the service AFTER the row, like every other file (StorageCleanup).

ALTER TABLE users
    ADD COLUMN beta_photo_markup BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE photo_markup (
    id            UUID PRIMARY KEY,
    photo_id      UUID NOT NULL UNIQUE REFERENCES project_photo(id) ON DELETE CASCADE,
    layer         TEXT NOT NULL,
    hidden_works  BOOLEAN NOT NULL DEFAULT FALSE,
    composite_key TEXT,
    version       BIGINT NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- 256 KB of JSON is ~1500 elements; the app stops at 300. A runaway client is refused here too.
    CONSTRAINT photo_markup_layer_size_check CHECK (length(layer) <= 262144)
);

-- What a beta tester tells us from inside a beta feature («Написати відгук»). Kept apart from
-- app_review (V218): a review is stars for the whole app and may be published on majstr.pro; this is
-- a working note about one unfinished feature and is never published.
CREATE TABLE beta_feedback (
    id         UUID PRIMARY KEY,
    user_id    UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    feature    VARCHAR(40) NOT NULL,
    text       TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT beta_feedback_feature_check CHECK (feature IN ('PHOTO_MARKUP')),
    CONSTRAINT beta_feedback_text_check CHECK (length(text) BETWEEN 1 AND 2000)
);

CREATE INDEX idx_beta_feedback_created ON beta_feedback(created_at DESC);

DO $$
DECLARE
    on_count integer;
BEGIN
    -- Our own work only: nobody is a beta tester until the admin says so.
    SELECT COUNT(*) INTO on_count FROM users WHERE beta_photo_markup;
    IF on_count > 0 THEN
        RAISE EXCEPTION 'V233: % user(s) came out with the photo-markup beta on', on_count;
    END IF;
END $$;
