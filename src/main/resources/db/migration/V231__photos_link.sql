-- The photos link (iteration-photos-link): a fifth share-link kind that opens the object's photos and
-- receipts the master marked «Показати клієнту», and nothing else — no estimate, no price, no money.
-- A master asked for exactly that: «просто окремо фото», without handing over the quote. Same
-- CHECK-widening shape as V75/V102/V105.

ALTER TABLE project_share_links DROP CONSTRAINT project_share_links_kind_check;
ALTER TABLE project_share_links
    ADD CONSTRAINT project_share_links_kind_check
    CHECK (kind IN ('PORTAL', 'MESSAGE', 'ECONOMY', 'ACT', 'PHOTOS'));

-- «Чеки обʼєкта» (V129) get the same per-paper switch a project photo has (V47). PRIVATE for every
-- existing row: nothing the master filed before today becomes visible to anyone by this migration.
ALTER TABLE project_receipt
    ADD COLUMN visibility VARCHAR(20) NOT NULL DEFAULT 'PRIVATE',
    ADD CONSTRAINT project_receipt_visibility_check CHECK (visibility IN ('PRIVATE', 'SHARED'));

DO $$
DECLARE
    shared integer;
BEGIN
    -- Our own work only: the new column must start private everywhere.
    SELECT COUNT(*) INTO shared FROM project_receipt WHERE visibility <> 'PRIVATE';
    IF shared > 0 THEN
        RAISE EXCEPTION 'V231: % receipt(s) came out shared', shared;
    END IF;
END $$;
