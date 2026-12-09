-- A material expense the CLIENT repays (iteration-final-act, owner 2026-12-09): «коли я додаю витрату і
-- вказую за матеріал, то воно бере гроші з моїх власних, а не пише це як борг клієнта». Material bought
-- OUTSIDE the estimate for the client; the till-receipt path (project_receipt «клієнт поверне») needs a
-- photo, an expense does not. A flagged row is the client's material: out of «Витрачено», into what he
-- owes for material (the same receivable the till receipts feed), and his «на матеріал» money covers it.
-- Only a MATERIALS expense may carry it; a receipt-posted or act-posted row never does.

ALTER TABLE object_expenses
    ADD COLUMN client_repays BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT object_expenses_client_repays_materials
        CHECK (NOT client_repays OR (category = 'MATERIALS' AND source = 'MANUAL' AND work_act_id IS NULL));

DO $$
DECLARE
    n integer;
BEGIN
    SELECT COUNT(*) INTO n FROM object_expenses WHERE client_repays;
    IF n > 0 THEN
        RAISE EXCEPTION 'V237: % expense(s) came out client-repaid', n;
    END IF;
END $$;
