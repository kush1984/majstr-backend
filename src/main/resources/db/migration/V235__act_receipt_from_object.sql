-- «Взяти з чеків обʼєкта» (iteration-receipt-link): an act receipt may name the object receipt it was
-- TAKEN from, so the same paper is one paper on both sides even when it carries no fiscal QR — a market
-- stall, a building base, a handwritten invoice. Until now the printed fn + id was the only link
-- (V134), and a paper without it was billed on the act AND kept in «клієнт винен за матеріал», or its
-- cost counted twice in «Витрачено».
--
-- source_project_receipt_id: set when the master takes an object receipt into the act (a copy BY VALUE,
-- photo included under its own storage key), or when he answers «Так, це він» to a possible twin.
-- ON DELETE SET NULL: deleting the object receipt leaves the act's copy whole — the act row is the
-- billing truth after the copy.
-- twin_dismissed: he answered «Ні, інший» — the possible-twin question is never asked again.

ALTER TABLE work_act_receipt
    ADD COLUMN source_project_receipt_id UUID NULL REFERENCES project_receipt(id) ON DELETE SET NULL,
    ADD COLUMN twin_dismissed BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_work_act_receipt_source ON work_act_receipt(source_project_receipt_id)
    WHERE source_project_receipt_id IS NOT NULL;

DO $$
DECLARE
    n integer;
BEGIN
    SELECT COUNT(*) INTO n FROM work_act_receipt
     WHERE source_project_receipt_id IS NOT NULL OR twin_dismissed;
    IF n > 0 THEN
        RAISE EXCEPTION 'V235: % act receipt(s) came out linked or dismissed', n;
    END IF;
END $$;
