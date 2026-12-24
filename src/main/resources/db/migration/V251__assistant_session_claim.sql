-- V251: «Помічник» — a run is claimed before the model is called (owner's fixes, 2026-12-23).
--
-- assistant_session.claimed_until — set atomically by the one request that reads the words; a second request (a
--   double tap, a retry while the first is still reading) finds it claimed and does not read them again. It expires,
--   so a request that died half-way never locks the run for good; a retry then goes on with the object and the
--   estimate the first one already made.

ALTER TABLE assistant_session ADD COLUMN claimed_until timestamptz;
