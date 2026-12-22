-- V246: the official list prices for the models our flows use (iteration-assistant-1-ai-calls), taken from the
-- providers' pricing pages on 2026-12-22. USD per 1 000 000 tokens, Standard tier.
--
-- Sources:
--   Anthropic — https://platform.claude.com/docs/en/about-claude/pricing
--     Sonnet 5.5: input 2, output 10, cache hits 0.10 (0.05× input), 5-minute cache write 2.50 (1.25×).
--     Opus 5.5:   input 4, output 20, cache hits 0.20, 5-minute cache write 5.
--     Haiku 5.5:  prompts up to 100 000 tokens — input 0.10, output 0.50, cache hits 0.01, 5-minute write 0.125
--                 (over 100 000 tokens it is 0.50 / 2.50 / 0.05 / 0.625; our Haiku flows read a receipt or a few
--                 titles, far below that, so the short-prompt row is the one that applies).
--     Our prompt cache is `ephemeral` = the 5-minute one.
--   OpenAI — https://developers.openai.com/api/docs/pricing
--     gpt-4o-mini-transcribe: audio input 3.00, text input 1.25, text output 5.00 (≈ $0.003 / minute). Billed by
--     token; the transcription's input is the audio (plus a short text hint), so input is priced at the audio rate.
--     gpt-5.6 (the OpenAI default, used only when a flow is switched to openai) is NOT on the page — it lists
--     gpt-5.6-sol / -terra / -luna — so no row is invented for it.
--
-- A later price is a new row with its own valid_from (the admin screen adds one); these rows stay for the calls
-- made at them. Idempotent: a row that already exists for the same model and moment is left alone.

INSERT INTO ai_model_price (id, provider, model, input_per_mtok, output_per_mtok, cached_per_mtok,
                            cache_write_per_mtok, audio_per_minute, valid_from, note)
VALUES
    ('7b1f6c2e-5a3d-4e8b-9f10-2a6c4d8e0b01', 'anthropic', 'claude-sonnet-5-5', 2, 10, 0.10, 2.50, 0,
     '2026-12-01T00:00:00Z', 'Anthropic list price, platform.claude.com/docs/en/about-claude/pricing, read 2026-12-22'),
    ('7b1f6c2e-5a3d-4e8b-9f10-2a6c4d8e0b02', 'anthropic', 'claude-opus-5-5', 4, 20, 0.20, 5, 0,
     '2026-12-01T00:00:00Z', 'Anthropic list price, platform.claude.com/docs/en/about-claude/pricing, read 2026-12-22'),
    ('7b1f6c2e-5a3d-4e8b-9f10-2a6c4d8e0b03', 'anthropic', 'claude-haiku-5-5', 0.10, 0.50, 0.01, 0.125, 0,
     '2026-12-01T00:00:00Z', 'Anthropic list price, prompts up to 100K tokens, read 2026-12-22'),
    ('7b1f6c2e-5a3d-4e8b-9f10-2a6c4d8e0b04', 'openai', 'gpt-4o-mini-transcribe', 3.00, 5.00, 0, 0, 0,
     '2026-12-01T00:00:00Z', 'OpenAI list price (audio input / text output), developers.openai.com/api/docs/pricing, read 2026-12-22')
ON CONFLICT ON CONSTRAINT ux_ai_model_price DO NOTHING;
