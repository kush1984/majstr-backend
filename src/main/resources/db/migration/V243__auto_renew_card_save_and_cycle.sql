-- V243 — auto-renew that actually saves the card, and one charge per cycle (iteration-auto-renew-2).
--
-- On prod 4 of 7 payers ticked «Продовжувати автоматично» and 0 cards were saved: monobank sent no
-- walletData (tokenization is off for the merchant by default), and the code only ever asked the
-- wallet by OUR wallet id, silently. Two columns make both halves visible and safe:
--
-- card_save — what this checkout asked for and what came of it: NULL = the master did not ask to
-- save the card; PENDING = asked, no token yet (the hourly reconcile asks monobank again);
-- SAVED / FAILED = settled. The payment row is the only place the opt-in survives a later checkout.
ALTER TABLE payments ADD COLUMN card_save VARCHAR(10);
ALTER TABLE payments ADD CONSTRAINT payments_card_save_check
    CHECK (card_save IN ('PENDING', 'SAVED', 'FAILED'));

-- renews_until — for an AUTO_RENEW charge, the plan_expires_at it renews. One cycle = one value, so
-- the unique index below lets at most ONE charge per master per cycle be in flight or succeed; a
-- failed one does not count, so the retries can run. Older AUTO_RENEW rows stay NULL (distinct).
ALTER TABLE payments ADD COLUMN renews_until TIMESTAMPTZ;
CREATE UNIQUE INDEX ux_payments_auto_renew_cycle ON payments (user_id, renews_until)
    WHERE kind = 'AUTO_RENEW' AND status IN ('PENDING', 'PROCESSING', 'SUCCESS');
