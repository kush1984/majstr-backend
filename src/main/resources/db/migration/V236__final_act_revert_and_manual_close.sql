-- iteration-final-act (2026-12-09).
--
-- 1. work_act.final_reverted_at: «Зробити проміжним». A master picked «Фінальний» by mistake, the client
--    signed it, and the object was closed with three estimates never touched by an act. The signed
--    snapshot (doc_hash, stamped PDF) stays exactly what the client signed; only the act's kind on the
--    object becomes INTERIM, and this stamp says when.
--
-- 2. estimate_item_manual_close: «Закрити позиції» — a master who does not close work with acts marks a
--    position done (whole or part) himself. Owner-only: it counts as done for the acts' remainder, the
--    estimate's «закрито» chip and the owner's economy, and never reaches the client (no snapshot, no
--    portal, no «ДОВІДКОВО»). One row per estimate line; removing it is «відкрити знову».
--    ON DELETE CASCADE: the line going (estimate deleted) takes its mark with it.

ALTER TABLE work_act
    ADD COLUMN final_reverted_at TIMESTAMPTZ NULL;

CREATE TABLE estimate_item_manual_close (
    estimate_item_id UUID PRIMARY KEY REFERENCES estimate_items(id) ON DELETE CASCADE,
    quantity         NUMERIC(15, 3) NOT NULL CHECK (quantity > 0),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

DO $$
DECLARE
    n integer;
BEGIN
    SELECT COUNT(*) INTO n FROM work_act WHERE final_reverted_at IS NOT NULL;
    IF n > 0 THEN
        RAISE EXCEPTION 'V236: % act(s) came out reverted', n;
    END IF;
END $$;
