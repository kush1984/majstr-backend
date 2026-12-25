-- =================================================================================================
-- V254 — calculator norms review, step 2 (docs/calc-norms-review-2.md, owner 2026-12-25).
--
-- LIBRARY ROWS ONLY (`owner_id IS NULL`), the shape of V175 / V189. A master's own norm is his answer and
-- is never rewritten: his fork sits beside the row changed here and keeps hiding it for him
-- (MaterialNormService.saveOwn). No `catalog_templates` row is touched, so V118's ranking need not be
-- re-run; no name / unit / trade moves, so no fork needs re-filing.
--
-- Every figure has two independent sources (manufacturers' sheets), listed in the review doc:
--   * mosaic grout 0,6 → 1,3 kg/m² at a 2 mm joint (baseline_param 2): Mapei Ultracolor Plus prints
--     20×20×4 / 2 mm = 1,3; Sika CleanGrout (05.2021) glass mosaic 2×2×0,4 cm / 2 mm = 1300 g/m². Ceresit
--     CE 40 prints ≈ 0,6 for 2×2 / 2 mm, which is a shallow joint; 1,3 is the full depth — the error,
--     if any, is on the high side. Five positions; «затирання швів у декоративній плитці, мозаїці» names
--     no format and stays. The master's TILE_JOINT_MM habit does not rescale these rows — the sheet's
--     grid sets the joint (MaterialCalculatorService.gridSetsTheJoint).
--   * clinker floor tile grout 0,8 → 2,1 kg/m² (joint 10 mm, not rescaled): 240×115×10 by the Mapei and
--     Atlas formulas, 2,06 / 2,12 — one figure, erring high (300×300×10 is 1,1).
--   * outdoor porcelain (20 mm slab) grout 0,2 → 0,33 kg/m² at 3 mm: 600×600×20 by the same formulas.
--   * glass-fibre plaster mesh 1,1 m²/m² as a companion of the two plasters «по сітці» (Ceresit CT 325,
--     Baumit, akurit GM, MALFA AW-10: 10 cm overlap on a 110 cm roll). Neither system bundle that holds them
--     carries a separate mesh line.
--
-- Precondition (review B-50, the V176 lesson): a coefficient moves only while it is still at its
-- shipped figure; a row that has moved since is reported with a WARNING and left as it is. A mesh row is
-- added only where the position has none.
-- =================================================================================================

DO $$
DECLARE
    moved integer;
BEGIN
    SELECT count(*) INTO moved
      FROM material_norm n JOIN material m ON m.id = n.material_id
     WHERE m.code = 'TILE_GROUT' AND n.owner_id IS NULL
       AND ((n.name_key IN ('укладання мозаїки', 'облицювання мозаїкою обсягів',
                            'облицювання мозаїкою (великі обсяги)', 'облицювання радіусних поверхонь мозаїкою',
                            'ремонт облицювання з мозаїки')
             AND n.qty_per_unit NOT IN (0.6, 1.3))
         OR (n.name_key = 'укладання клінкерної підлогової плитки' AND n.qty_per_unit NOT IN (0.8, 2.1))
         OR (n.name_key = 'укладання керамограніту на вулиці' AND n.qty_per_unit NOT IN (0.2, 0.33)));
    IF moved > 0 THEN
        RAISE WARNING 'V254: % library grout norm(s) are no longer at their shipped figure; left as they are', moved;
    END IF;
END $$;

-- Mosaic: the figure moves together with the joint it is written for.
UPDATE material_norm n
SET qty_per_unit = 1.3,
    baseline_param = 2
FROM material m
WHERE m.id = n.material_id
  AND m.code = 'TILE_GROUT'
  AND n.owner_id IS NULL
  AND n.qty_per_unit = 0.6
  AND n.name_key IN ('укладання мозаїки',
                     'облицювання мозаїкою обсягів',
                     'облицювання мозаїкою (великі обсяги)',
                     'облицювання радіусних поверхонь мозаїкою',
                     'ремонт облицювання з мозаїки');

UPDATE material_norm n
SET qty_per_unit = 2.1
FROM material m
WHERE m.id = n.material_id
  AND m.code = 'TILE_GROUT'
  AND n.owner_id IS NULL
  AND n.qty_per_unit = 0.8
  AND n.name_key = 'укладання клінкерної підлогової плитки';

UPDATE material_norm n
SET qty_per_unit = 0.33
FROM material m
WHERE m.id = n.material_id
  AND m.code = 'TILE_GROUT'
  AND n.owner_id IS NULL
  AND n.qty_per_unit = 0.2
  AND n.name_key = 'укладання керамограніту на вулиці';

-- The mesh beside each plaster «по сітці»: same trade, name and unit as the plaster's own library row,
-- after it in the list.
INSERT INTO material_norm (id, owner_id, trade, name_key, unit, material_id, qty_per_unit, waste_percent,
                           sort_order, basis)
SELECT gen_random_uuid(), NULL, p.trade, p.name_key, p.unit, mesh.id, 1.1, NULL,
       (SELECT coalesce(max(x.sort_order), 0) + 1 FROM material_norm x
         WHERE x.owner_id IS NULL AND x.name_key = p.name_key AND x.unit = p.unit
           AND x.trade IS NOT DISTINCT FROM p.trade),
       'QUANTITY'
FROM material_norm p
JOIN material pm ON pm.id = p.material_id
CROSS JOIN material mesh
WHERE mesh.code = 'MESH_FIBERGLASS'
  AND p.owner_id IS NULL
  AND pm.code IN ('PLASTER_GYPSUM', 'PLASTER_CEMENT_LIME')
  AND p.name_key IN ('штукатурка стін ручна понад 5 см (у кілька шарів, по сітці)',
                     'штукатурка фасаду цементно-вапняна по сітці')
  AND NOT EXISTS (SELECT 1 FROM material_norm e
                   WHERE e.owner_id IS NULL AND e.material_id = mesh.id
                     AND e.name_key = p.name_key AND e.unit = p.unit
                     AND e.trade IS NOT DISTINCT FROM p.trade);

-- Self-check about this migration's OWN work only (review B-50).
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM material_norm n JOIN material m ON m.id = n.material_id
               WHERE m.code = 'TILE_GROUT' AND n.owner_id IS NULL
                 AND ((n.name_key IN ('укладання мозаїки', 'облицювання мозаїкою обсягів',
                                      'облицювання мозаїкою (великі обсяги)',
                                      'облицювання радіусних поверхонь мозаїкою', 'ремонт облицювання з мозаїки')
                       AND n.qty_per_unit = 0.6)
                   OR (n.name_key = 'укладання клінкерної підлогової плитки' AND n.qty_per_unit = 0.8)
                   OR (n.name_key = 'укладання керамограніту на вулиці' AND n.qty_per_unit = 0.2))) THEN
        RAISE EXCEPTION 'V254: a library grout norm was left at its old figure';
    END IF;
    IF EXISTS (SELECT 1 FROM material_norm p JOIN material pm ON pm.id = p.material_id
               WHERE p.owner_id IS NULL AND pm.code IN ('PLASTER_GYPSUM', 'PLASTER_CEMENT_LIME')
                 AND p.name_key IN ('штукатурка стін ручна понад 5 см (у кілька шарів, по сітці)',
                                    'штукатурка фасаду цементно-вапняна по сітці')
                 AND NOT EXISTS (SELECT 1 FROM material_norm e JOIN material em ON em.id = e.material_id
                                  WHERE e.owner_id IS NULL AND em.code = 'MESH_FIBERGLASS'
                                    AND e.name_key = p.name_key AND e.unit = p.unit
                                    AND e.trade IS NOT DISTINCT FROM p.trade)) THEN
        RAISE EXCEPTION 'V254: a plaster «по сітці» has no mesh row';
    END IF;
END $$;
