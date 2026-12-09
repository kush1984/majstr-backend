-- When a master last set his catalog price (owner, 2026-12-09): masters say prices move every month or
-- two, so a catalog price typed a year ago and never touched must stop counting as TODAY's market in
-- the weekly medians (RegionalPriceService, PriceInsightService). Only `own_price` rows are read there.
-- Backfill = the row's creation (owner's choice): an old untouched price drops out of the medians until
-- the master edits it; his own catalog and estimates are unaffected.

ALTER TABLE catalog_items ADD COLUMN price_set_at TIMESTAMPTZ NULL;

UPDATE catalog_items SET price_set_at = created_at WHERE own_price;

DO $$
DECLARE
    n integer;
BEGIN
    SELECT COUNT(*) INTO n FROM catalog_items WHERE own_price AND price_set_at IS NULL;
    IF n > 0 THEN
        RAISE EXCEPTION 'V239: % own-priced catalog row(s) without price_set_at', n;
    END IF;
END $$;
