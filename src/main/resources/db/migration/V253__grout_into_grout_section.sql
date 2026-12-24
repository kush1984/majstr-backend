-- «Затирання швів від 3 мм цементною сумішшю» is the ordinary grout of a tile floor or wall, not a stairs job: the
-- library filed it under «Облицювання сходів» (V82), so «Помічник» showed a bathroom's grout under the stairs section.
-- It moves to «Затирання швів» — in the library and in every master's catalog row still in the old section (a row he
-- re-filed himself is his choice and stays). Estimates are snapshots and are not touched.
UPDATE catalog_templates
SET category = 'Затирання швів'
WHERE trade = 'TILING' AND name = 'Затирання швів від 3 мм цементною сумішшю' AND category = 'Облицювання сходів';

UPDATE catalog_items
SET category = 'Затирання швів'
WHERE trade = 'TILING' AND name = 'Затирання швів від 3 мм цементною сумішшю' AND category = 'Облицювання сходів';

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM catalog_templates
               WHERE trade = 'TILING' AND name = 'Затирання швів від 3 мм цементною сумішшю'
                 AND category = 'Облицювання сходів') THEN
        RAISE EXCEPTION 'V253: the library grout row is still under «Облицювання сходів»';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM catalog_templates
                   WHERE trade = 'TILING' AND name = 'Затирання швів від 3 мм цементною сумішшю') THEN
        RAISE WARNING 'V253: no library row «Затирання швів від 3 мм цементною сумішшю» — nothing to move';
    END IF;
END $$;
