-- =================================================================================================
-- V240 — the market price review of 2026-12-10, TILING and FLOORING: library prices, 3 unit
-- changes, 1 duplicate merged, 3 positions removed
--
-- Source: C:\Work\prompts\price-review-2026-12\report-TILING.md and report-FLOORING.md (each figure's
-- sources: URL, figure, date — rabotniki.ua recalculated 10.12.2026, rbk-alba.com 19.10.2026,
-- plitochnik.kiev.ua, podkluch.com.ua, budver.com, kabanchik.ua). Work-only prices. Owner ruling
-- 2026-12-10: «беремо все», plus the answers to the four open questions below.
--
-- 1. PRICES (V176's shape, trade-scoped as V220 files every position per trade): the library row
--    moves; a master whose LIBRARY copy still carries our old number gets ONE PRICE_DRIFT notice; a
--    price he set himself (`own_price`, V225) is never touched or nagged about. Owner rulings on top
--    of the reports: «Замір приміщення та схема розкладки плитки» 0 → 500; one price for one job —
--    self-levelling 320 in TILING, FLOORING and BUILDER, screed grinding 230 in TILING and FLOORING;
--    «Облицювання плиткою короба» 1100 per м.п. (rabotniki 1133-1145 грн/м.пог., rbk-alba 1000).
--
-- 2. UNIT CHANGES (V176's part 3 shape, plus the trade in every catalog_items match since V220):
--    «Монтаж демпферної стрічки» M2 → LINEAR_METER in FLOORING and BUILDER (the tape runs along the
--    walls; rbk-alba prices it per м.п.); «Облицювання плиткою короба» M2 → LINEAR_METER in TILING
--    (rabotniki, budver, rbk-alba price a box per м.п.). Norms in the new unit, exact, nothing guessed:
--      * damper tape: the shipped M2 norm asked the room's PERIMETER; per м.п. the line IS the
--        perimeter, so the new norm is QUANTITY with the same metres of tape per metre;
--      * короб: adhesive and grout were per m2 of tiled face; per м.п. that m2 is the box's розгортка,
--        which is exactly V131's SECTION basis (asked per position, no suggestion) — same coefficients.
--    The old M2 norms stay (estimates already written in m2).
--
-- 3. DUPLICATE (V167's shape): «Наливна підлога — вирівнювальний шар 10–50 мм» (FLOORING, one default
--    bundle) → «Вирівнювання підлоги самовирівнюючим розчином» (four default bundles; BUILDER ships it
--    too). Survivor = the row the bundles use (V167's rule). It has its own SELF_LEVELLING norm, so the
--    loser's stays on its key.
--
-- 4. REMOVED from the TILING library (owner: «як треба то додадуть собі»): «Гарантійний повторний
--    виїзд» (0 ₴; PAINTER keeps its own row), «Виготовлення та монтаж кріплення для раковини
--    (зварювання, фарбування)» (0 ₴, welding is not tiling), «Комплексне будівництво басейну» (145 000
--    per piece is not a priceable job). V176's ruling for deletes: the LIBRARY row only — masters'
--    copies and estimate lines are not touched. No default bundle carries any of them.
--
-- Nothing refuses on the live library's state (part 0): a row that is no longer where the review found
-- it is SKIPPED with a WARNING (V176 took prod down once by refusing). Self-checks `RAISE EXCEPTION`
-- only about THIS migration's own work (review B-50).
-- =================================================================================================

CREATE TEMP TABLE _reprice (trade varchar(50), name varchar(255), unit varchar(20),
                            old_price numeric(15,2), new_price numeric(15,2)) ON COMMIT DROP;
CREATE TEMP TABLE _unit (trade varchar(50), name varchar(255), from_unit varchar(20),
                         to_unit varchar(20)) ON COMMIT DROP;
CREATE TEMP TABLE _dup (trade varchar(50), loser varchar(255), survivor varchar(255),
                        unit varchar(20)) ON COMMIT DROP;
CREATE TEMP TABLE _del (trade varchar(50), name varchar(255), unit varchar(20)) ON COMMIT DROP;

INSERT INTO _reprice VALUES
    ('TILING', 'Укладання плитки 300х300', 'M2', 800.00, 900.00),
    ('TILING', 'Укладання плитки 600х600', 'M2', 830.00, 900.00),
    ('TILING', 'Укладання плитки 300х600', 'M2', 850.00, 950.00),
    ('TILING', 'Укладання плитки 200х200', 'M2', 746.00, 880.00),
    ('TILING', 'Облицювання кухонного фартуха плиткою', 'M2', 850.00, 950.00),
    ('TILING', 'Укладання ректифікованої плитки з мінімальним швом (1–1,5 мм)', 'M2', 1241.00, 1270.00),
    ('TILING', 'Укладання керамічного паркету, дрібної дошки', 'M2', 1000.00, 1300.00),
    ('TILING', 'Укладання декоративної плитки під «цеглу» або «камінь» (гіпсова, бетонна)', 'M2', 1000.00, 1130.00),
    ('TILING', 'Облицювання відкосів плиткою (за м.п.)', 'LINEAR_METER', 800.00, 870.00),
    ('TILING', 'Облицювання плиткою короба', 'M2', 900.00, 1100.00),
    ('TILING', 'Укладання плитки на сходи та підсходинок', 'LINEAR_METER', 950.00, 1200.00),
    ('TILING', 'Укладання плитки на радіусні сходинки', 'LINEAR_METER', 1000.00, 1600.00),
    ('TILING', 'Облицювання радіусних сходів (без підступка)', 'LINEAR_METER', 1467.00, 1550.00),
    ('TILING', 'Встановлення капіносу', 'LINEAR_METER', 445.00, 900.00),
    ('TILING', 'Укладання керамограніту 20 мм', 'M2', 1106.00, 1400.00),
    ('TILING', 'Укладання клінкерної підлогової плитки', 'M2', 1100.00, 1280.00),
    ('TILING', 'Укладання мозаїки', 'M2', 1115.00, 1650.00),
    ('TILING', 'Укладання натурального каменю граніту, мармуру', 'M2', 1333.00, 2000.00),
    ('TILING', 'Укладання "дикого каменю" піщаник, сланець', 'M2', 971.00, 1300.00),
    ('TILING', 'Заповнення швів епоксидною сумішшю', 'M2', 290.00, 260.00),
    ('TILING', 'Заповнення швів герметиком', 'LINEAR_METER', 220.00, 230.00),
    ('TILING', 'Ґрунтування поверхні', 'M2', 35.00, 43.00),
    ('TILING', 'Різ плитки під 90° зі шліфуванням (чистовий різ)', 'LINEAR_METER', 246.00, 300.00),
    ('TILING', 'Запил плитки під 45°', 'LINEAR_METER', 460.00, 480.00),
    ('TILING', 'Виріз отворів до 70 мм', 'PIECE', 240.00, 270.00),
    ('TILING', 'Свердління отвору в керамічній плитці', 'PIECE', 230.00, 270.00),
    ('TILING', 'Монтаж декоративного куточка для плитки', 'LINEAR_METER', 170.00, 200.00),
    ('TILING', 'Встановлення фризу, плінтуса', 'LINEAR_METER', 397.00, 450.00),
    ('TILING', 'Влаштування люка ревізії на магнітах', 'PIECE', 1927.00, 2150.00),
    ('TILING', 'Укладання плитки 600х1200', 'M2', 880.00, 1000.00),
    ('TILING', 'Укладання плитки 800х800', 'M2', 900.00, 950.00),
    ('TILING', 'Укладання плитки 1200х1200 мм', 'M2', 1300.00, 1440.00),
    ('TILING', 'Укладання плитки 1000х1000 мм', 'M2', 918.00, 1250.00),
    ('TILING', 'Укладання плитки 1600х1600 мм', 'M2', 1543.00, 1800.00),
    ('TILING', 'Укладання плитки 1000х2000 мм', 'M2', 1617.00, 1680.00),
    ('TILING', 'Укладання плитки 1200х2400 мм', 'M2', 1837.00, 1950.00),
    ('TILING', 'Порізка широкоформатної плитки', 'LINEAR_METER', 438.00, 480.00),
    ('TILING', 'Запил під 45° кута широкоформатної плитки', 'LINEAR_METER', 620.00, 690.00),
    ('TILING', 'Виріз отвору в плитці великого формату', 'PIECE', 520.00, 650.00),
    ('TILING', 'Укладання плитки дошка до 1200 мм', 'M2', 756.00, 1150.00),
    ('TILING', 'Укладання плитки дошка до 900 мм', 'M2', 730.00, 1100.00),
    ('TILING', 'Укладання плитки дошка до 1800 мм', 'M2', 968.00, 1300.00),
    ('TILING', 'Укладання плитки 300х900', 'M2', 625.00, 950.00),
    ('TILING', 'Укладання плитки 100х100', 'M2', 911.00, 1100.00),
    ('TILING', 'Демонтаж плитки', 'M2', 224.00, 250.00),
    ('TILING', 'Демонтаж штукатурки, стяжки', 'M2', 217.00, 250.00),
    ('TILING', 'Армування кутів гідроізоляційної стрічкою', 'LINEAR_METER', 119.00, 150.00),
    ('TILING', 'Монтаж трапу та формування ухилу до нього', 'PIECE', 1500.00, 2500.00),
    ('TILING', 'Набір малюнка з мозаїки', 'M2', 3637.00, 3000.00),
    ('TILING', 'Виїзд для прорахунку вартості робіт та матеріалів', 'PIECE', 1185.00, 500.00),
    ('TILING', 'Виїзд спеціаліста для консультації', 'PIECE', 1109.00, 500.00),
    ('TILING', 'Замір приміщення та схема розкладки плитки', 'PIECE', 0.00, 500.00),
    ('TILING', 'Влаштування наливної підлоги', 'M2', 255.00, 320.00),
    ('FLOORING', 'Укладання ламінату прямим способом', 'M2', 300.00, 320.00),
    ('FLOORING', 'Укладання ламінату по діагоналі', 'M2', 350.00, 360.00),
    ('FLOORING', 'Укладання паркетної / інженерної дошки на клей', 'M2', 520.00, 530.00),
    ('FLOORING', 'Настил лінолеуму ковроліну', 'M2', 200.00, 215.00),
    ('FLOORING', 'Настил лінолеуму ковроліну на клей', 'M2', 260.00, 235.00),
    ('FLOORING', 'Монтаж плінтуса пластик', 'LINEAR_METER', 150.00, 160.00),
    ('FLOORING', 'Монтаж плінтуса дерев''яного', 'LINEAR_METER', 250.00, 270.00),
    ('FLOORING', 'Монтаж плінтуса поліуретанового (під фарбування)', 'LINEAR_METER', 250.00, 260.00),
    ('FLOORING', 'Монтаж алюмінієвого плінтуса', 'LINEAR_METER', 370.00, 350.00),
    ('FLOORING', 'Монтаж плінтуса прихованого монтажу', 'LINEAR_METER', 226.00, 400.00),
    ('FLOORING', 'Монтаж міжкімнатного порога', 'LINEAR_METER', 210.00, 220.00),
    ('FLOORING', 'Монтаж перехідного (стикового) профілю між покриттями', 'LINEAR_METER', 200.00, 220.00),
    ('FLOORING', 'Циклювання паркету з лакуванням', 'M2', 737.00, 690.00),
    ('FLOORING', 'Брашування паркету', 'M2', 269.00, 285.00),
    ('FLOORING', 'Влаштування дерев''яних лаг', 'M2', 300.00, 270.00),
    ('FLOORING', 'Укладання фанери або OSB на стяжку чи лаги', 'M2', 210.00, 240.00),
    ('FLOORING', 'Укладання кварцвінілу на самоклеючій основі', 'M2', 250.00, 300.00),
    ('FLOORING', 'Демонтаж паркету / дерев''яної підлоги', 'M2', 150.00, 200.00),
    ('FLOORING', 'Укладання замкового кварцвінілу (SPC) на підкладку', 'M2', 350.00, 380.00),
    ('FLOORING', 'Стяжка з керамзитом', 'M2', 421.00, 450.00),
    ('FLOORING', 'Стяжка з пінополістиролбетону', 'M2', 450.00, 420.00),
    ('FLOORING', 'Вирівнювання підлоги самовирівнюючим розчином', 'M2', 300.00, 320.00),
    ('FLOORING', 'Встановлення маяків для стяжки', 'M2', 120.00, 115.00),
    ('FLOORING', 'Монтаж утеплювача', 'M2', 130.00, 145.00),
    ('FLOORING', 'Плівкова ізоляція під стяжку', 'M2', 60.00, 70.00),
    ('FLOORING', 'Ґрунтування основи підлоги', 'M2', 35.00, 43.00),
    ('FLOORING', 'Нанесення епоксидного покриття', 'M2', 400.00, 420.00),
    ('FLOORING', 'Шліфування бетонної основи', 'M2', 150.00, 230.00),
    ('FLOORING', 'Монтаж терасної дошки', 'M2', 650.00, 680.00),
    ('FLOORING', 'Укладання пароізоляційної плівки під ламінат', 'M2', 30.00, 40.00),
    ('FLOORING', 'Фарбування терасної дошки', 'M2', 120.00, 170.00),
    ('BUILDER', 'Вирівнювання підлоги самовирівнюючим розчином', 'M2', 300.00, 320.00);

INSERT INTO _unit VALUES
    ('FLOORING', 'Монтаж демпферної стрічки', 'M2', 'LINEAR_METER'),
    ('BUILDER',  'Монтаж демпферної стрічки', 'M2', 'LINEAR_METER'),
    ('TILING',   'Облицювання плиткою короба', 'M2', 'LINEAR_METER');

INSERT INTO _dup VALUES
    ('FLOORING', 'Наливна підлога — вирівнювальний шар 10–50 мм',
                 'Вирівнювання підлоги самовирівнюючим розчином', 'M2');

INSERT INTO _del VALUES
    ('TILING', 'Гарантійний повторний виїзд', 'PIECE'),
    ('TILING', 'Виготовлення та монтаж кріплення для раковини (зварювання, фарбування)', 'PIECE'),
    ('TILING', 'Комплексне будівництво басейну', 'PIECE');

-- -------------------------------------------------------------------------------------------------
-- 0. Reconcile with the live library: skip, with a WARNING, whatever is not where the review found it.
-- -------------------------------------------------------------------------------------------------
CREATE TEMP TABLE _live ON COMMIT DROP AS
SELECT r.trade, r.name, r.unit, ct.suggested_price AS live_price
  FROM _reprice r
  JOIN catalog_templates ct
    ON ct.trade = r.trade AND ct.type = 'WORK' AND ct.unit = r.unit
   AND lower(trim(ct.name)) = lower(trim(r.name));

DO $$
DECLARE v_bad text;
BEGIN
    SELECT string_agg(r.trade || ' / ' || r.name, '; ') INTO v_bad FROM _reprice r
     WHERE NOT EXISTS (SELECT 1 FROM _live l WHERE l.trade = r.trade AND l.name = r.name AND l.unit = r.unit);
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V240: repriced position(s) not in the library, skipped: %', v_bad;
        DELETE FROM _reprice r
         WHERE NOT EXISTS (SELECT 1 FROM _live l WHERE l.trade = r.trade AND l.name = r.name AND l.unit = r.unit);
    END IF;

    SELECT string_agg(r.trade || ' / ' || r.name || ' (' || l.live_price || ', expected ' || r.old_price || ')', '; ')
      INTO v_bad
      FROM _reprice r JOIN _live l ON l.trade = r.trade AND l.name = r.name AND l.unit = r.unit
     WHERE l.live_price <> r.old_price;
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V240: library price moved since the review, repriced anyway: %', v_bad;
    END IF;

    SELECT string_agg(u.trade || ' / ' || u.name, '; ') INTO v_bad FROM _unit u
     WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                         AND ct.unit = u.from_unit AND lower(trim(ct.name)) = lower(trim(u.name)))
        OR EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                     AND ct.unit = u.to_unit AND lower(trim(ct.name)) = lower(trim(u.name)));
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V240: unit change(s) not applicable to the live library, skipped: %', v_bad;
        DELETE FROM _unit u
         WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                             AND ct.unit = u.from_unit AND lower(trim(ct.name)) = lower(trim(u.name)))
            OR EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                         AND ct.unit = u.to_unit AND lower(trim(ct.name)) = lower(trim(u.name)));
    END IF;

    SELECT string_agg(d.loser, '; ') INTO v_bad FROM _dup d
     WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                         AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.loser)))
        OR NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                         AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.survivor)))
        OR EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade <> d.trade AND ct.type = 'WORK'
                     AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.loser)));
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V240: duplicate pair(s) not applicable to the live library, skipped: %', v_bad;
        DELETE FROM _dup d
         WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                             AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.loser)))
            OR NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                             AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.survivor)))
            OR EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade <> d.trade AND ct.type = 'WORK'
                         AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.loser)));
    END IF;

    -- A removed position a default bundle still uses would price at 0 ₴: keep it, say so.
    SELECT string_agg(d.name, '; ') INTO v_bad FROM _del d
     WHERE EXISTS (SELECT 1 FROM estimate_template_items i JOIN estimate_templates t ON t.id = i.template_id
                    WHERE t.owner_id IS NULL AND t.is_default AND i.type = 'WORK' AND i.unit = d.unit
                      AND lower(trim(i.name)) = lower(trim(d.name))
                      AND (t.trade IS NULL OR t.trade = d.trade));
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V240: removal(s) a default bundle still uses, skipped: %', v_bad;
        DELETE FROM _del d
         WHERE EXISTS (SELECT 1 FROM estimate_template_items i JOIN estimate_templates t ON t.id = i.template_id
                        WHERE t.owner_id IS NULL AND t.is_default AND i.type = 'WORK' AND i.unit = d.unit
                          AND lower(trim(i.name)) = lower(trim(d.name))
                          AND (t.trade IS NULL OR t.trade = d.trade));
    END IF;
END $$;

CREATE TEMP TABLE _key ON COMMIT DROP AS
SELECT DISTINCT n AS name,
       lower(btrim(replace(replace(regexp_replace(n, '\s+', ' ', 'g'), '( ', '('), ' )', ')'))) AS k
  FROM (SELECT name FROM _unit UNION SELECT loser FROM _dup UNION SELECT survivor FROM _dup) s(n);

-- -------------------------------------------------------------------------------------------------
-- 1. Prices, and at most one notice per master's row, by the trade the row is filed under.
-- -------------------------------------------------------------------------------------------------
UPDATE catalog_templates ct
   SET suggested_price = r.new_price
  FROM _reprice r
 WHERE ct.trade = r.trade AND ct.type = 'WORK' AND ct.unit = r.unit
   AND lower(trim(ct.name)) = lower(trim(r.name));

CREATE TEMP TABLE _notified (user_id uuid, position_name varchar(255)) ON COMMIT DROP;

WITH ins AS (
    INSERT INTO catalog_update_notices (id, user_id, kind, positions_added, positions_removed,
                                        position_name, old_price, new_price)
    -- One notice per master and NAME, not per row: «Оновити мою ціну» moves every LIBRARY row of
    -- that name in his catalog, whatever the trade (acceptUpdateNotice), and self-levelling is
    -- repriced in FLOORING and BUILDER alike (300 → 320 both), so a master with both gets one.
    SELECT DISTINCT ON (ci.owner_id, lower(trim(r.name))) gen_random_uuid(), ci.owner_id, 'PRICE_DRIFT', 0, 0, r.name,
           ci.default_price, r.new_price
      FROM _reprice r
      JOIN catalog_items ci
        ON lower(trim(ci.name)) = lower(trim(r.name))
       AND ci.type = 'WORK' AND ci.unit = r.unit AND ci.trade = r.trade
     WHERE ci.source = 'LIBRARY' AND NOT ci.own_price AND ci.default_price <> r.new_price
       AND (ci.default_price = r.old_price
            OR ci.default_price IN (SELECT l.live_price FROM _live l
                                     WHERE l.trade = r.trade AND l.name = r.name AND l.unit = r.unit))
       AND NOT EXISTS (SELECT 1 FROM catalog_update_notices n
                        WHERE n.user_id = ci.owner_id AND n.kind = 'PRICE_DRIFT'
                          AND n.dismissed_at IS NULL
                          AND lower(trim(n.position_name)) = lower(trim(r.name)))
     ORDER BY ci.owner_id, lower(trim(r.name)), ci.id
    RETURNING user_id, position_name)
INSERT INTO _notified SELECT user_id, position_name FROM ins;

-- -------------------------------------------------------------------------------------------------
-- 2. Unit changes: library row, default bundle lines of that trade, every master's LIBRARY copy filed
--    under that trade (his price kept; one who already owns the name in the new unit is left alone),
--    his forks' lines where his catalog now carries the new unit. Then the norms (see the header).
-- -------------------------------------------------------------------------------------------------
UPDATE catalog_templates ct
   SET unit = u.to_unit
  FROM _unit u
 WHERE ct.trade = u.trade AND ct.type = 'WORK' AND ct.unit = u.from_unit
   AND lower(trim(ct.name)) = lower(trim(u.name));

UPDATE estimate_template_items i
   SET unit = u.to_unit
  FROM _unit u, estimate_templates t
 WHERE t.id = i.template_id AND t.owner_id IS NULL AND t.is_default
   AND (t.trade IS NULL OR t.trade = u.trade)
   AND i.type = 'WORK' AND i.unit = u.from_unit
   AND lower(trim(i.name)) = lower(trim(u.name));

UPDATE catalog_items ci
   SET unit = u.to_unit
  FROM _unit u
 WHERE ci.source = 'LIBRARY' AND ci.type = 'WORK' AND ci.unit = u.from_unit AND ci.trade = u.trade
   AND lower(trim(ci.name)) = lower(trim(u.name))
   AND NOT EXISTS (SELECT 1 FROM catalog_items x
                    WHERE x.owner_id = ci.owner_id AND x.trade = ci.trade AND x.type = 'WORK'
                      AND x.unit = u.to_unit AND lower(trim(x.name)) = lower(trim(u.name)));

UPDATE estimate_template_items i
   SET unit = u.to_unit
  FROM _unit u, estimate_templates t, template_default_override o
 WHERE t.id = i.template_id AND t.owner_id IS NOT NULL
   AND o.forked_template_id = t.id AND o.user_id = t.owner_id
   AND (t.trade IS NULL OR t.trade = u.trade)
   AND i.type = 'WORK' AND i.unit = u.from_unit
   AND lower(trim(i.name)) = lower(trim(u.name))
   AND EXISTS (SELECT 1 FROM catalog_items ci
                WHERE ci.owner_id = t.owner_id AND ci.type = 'WORK' AND ci.unit = u.to_unit
                  AND lower(trim(ci.name)) = lower(trim(u.name)))
   AND NOT EXISTS (SELECT 1 FROM estimate_template_items x
                    WHERE x.template_id = i.template_id AND x.unit = u.to_unit
                      AND lower(trim(x.name)) = lower(trim(u.name)));

-- Damper tape: per м.п. the line is the perimeter — QUANTITY, the same metres of tape per metre.
INSERT INTO material_norm (id, owner_id, trade, name_key, unit, material_id, qty_per_unit,
                           waste_percent, sort_order, basis, default_param, baseline_param)
SELECT gen_random_uuid(), NULL, n.trade, n.name_key, 'LINEAR_METER', n.material_id, n.qty_per_unit,
       n.waste_percent, n.sort_order, 'QUANTITY', NULL, n.baseline_param
  FROM material_norm n
 WHERE n.owner_id IS NULL AND n.unit = 'M2' AND n.basis = 'PERIMETER'
   AND n.name_key = 'монтаж демпферної стрічки'
   AND EXISTS (SELECT 1 FROM _unit u WHERE u.name = 'Монтаж демпферної стрічки')
   AND NOT EXISTS (SELECT 1 FROM material_norm x
                    WHERE x.owner_id IS NULL AND x.trade IS NOT DISTINCT FROM n.trade
                      AND x.name_key = n.name_key AND x.unit = 'LINEAR_METER'
                      AND x.material_id IS NOT DISTINCT FROM n.material_id);

-- Короб: per м.п. the tiled m2 is the box's розгортка — V131's SECTION, same per-m2 coefficients.
INSERT INTO material_norm (id, owner_id, trade, name_key, unit, material_id, qty_per_unit,
                           waste_percent, sort_order, basis, default_param, baseline_param)
SELECT gen_random_uuid(), NULL, n.trade, n.name_key, 'LINEAR_METER', n.material_id, n.qty_per_unit,
       n.waste_percent, n.sort_order, 'SECTION', NULL, n.baseline_param
  FROM material_norm n
 WHERE n.owner_id IS NULL AND n.unit = 'M2' AND n.basis = 'QUANTITY'
   AND n.name_key = 'облицювання плиткою короба'
   AND EXISTS (SELECT 1 FROM _unit u WHERE u.name = 'Облицювання плиткою короба')
   AND NOT EXISTS (SELECT 1 FROM material_norm x
                    WHERE x.owner_id IS NULL AND x.trade IS NOT DISTINCT FROM n.trade
                      AND x.name_key = n.name_key AND x.unit = 'LINEAR_METER'
                      AND x.material_id IS NOT DISTINCT FROM n.material_id);

INSERT INTO catalog_renamed_position (old_name_key, new_name_key, unit, renamed_in)
SELECT DISTINCT k.k, k.k, u.from_unit, 'V240' FROM _unit u JOIN _key k ON k.name = u.name
ON CONFLICT DO NOTHING;

-- -------------------------------------------------------------------------------------------------
-- 3. The duplicate (V167's statements, a master's copy matched in the loser's trade).
-- -------------------------------------------------------------------------------------------------
INSERT INTO catalog_renamed_position (old_name_key, new_name_key, unit, renamed_in)
SELECT kl.k, ks.k, d.unit, 'V240'
  FROM _dup d JOIN _key kl ON kl.name = d.loser JOIN _key ks ON ks.name = d.survivor
ON CONFLICT DO NOTHING;

CREATE TEMP TABLE _moved ON COMMIT DROP AS
SELECT ci.id, ci.owner_id, d.loser, d.survivor
  FROM _dup d
  JOIN catalog_items ci
    ON ci.source = 'LIBRARY' AND ci.type = 'WORK' AND ci.unit = d.unit AND ci.trade = d.trade
   AND lower(trim(ci.name)) = lower(trim(d.loser))
 WHERE NOT EXISTS (SELECT 1 FROM catalog_items x
                    WHERE x.owner_id = ci.owner_id AND x.trade = ci.trade AND x.type = 'WORK'
                      AND x.unit = d.unit AND lower(trim(x.name)) = lower(trim(d.survivor)));

UPDATE catalog_update_notices n
   SET position_name = m.survivor
  FROM _moved m
 WHERE n.user_id = m.owner_id AND n.kind = 'PRICE_DRIFT' AND n.dismissed_at IS NULL
   AND lower(trim(n.position_name)) = lower(trim(m.loser));

UPDATE catalog_items ci SET name = m.survivor FROM _moved m WHERE ci.id = m.id;

DELETE FROM estimate_template_items i
 USING _dup d, estimate_templates t
 WHERE t.id = i.template_id AND i.type = 'WORK' AND i.unit = d.unit
   AND lower(trim(i.name)) = lower(trim(d.loser))
   AND (t.owner_id IS NULL OR EXISTS (SELECT 1 FROM template_default_override o
                                        WHERE o.forked_template_id = t.id AND o.user_id = t.owner_id))
   AND EXISTS (SELECT 1 FROM estimate_template_items s
                WHERE s.template_id = i.template_id AND s.unit = d.unit
                  AND lower(trim(s.name)) = lower(trim(d.survivor)));

UPDATE estimate_template_items i
   SET name = d.survivor
  FROM _dup d, estimate_templates t
 WHERE t.id = i.template_id AND t.owner_id IS NULL AND t.is_default
   AND i.type = 'WORK' AND i.unit = d.unit AND lower(trim(i.name)) = lower(trim(d.loser));

UPDATE estimate_template_items i
   SET name = d.survivor
  FROM _dup d, estimate_templates t, template_default_override o
 WHERE t.id = i.template_id AND t.owner_id IS NOT NULL
   AND o.forked_template_id = t.id AND o.user_id = t.owner_id
   AND i.type = 'WORK' AND i.unit = d.unit AND lower(trim(i.name)) = lower(trim(d.loser))
   AND EXISTS (SELECT 1 FROM catalog_items ci WHERE ci.owner_id = t.owner_id AND ci.type = 'WORK'
                 AND ci.unit = d.unit AND lower(trim(ci.name)) = lower(trim(d.survivor)));

DELETE FROM catalog_templates ct
 USING _dup d
 WHERE ct.trade = d.trade AND ct.type = 'WORK' AND ct.unit = d.unit
   AND lower(trim(ct.name)) = lower(trim(d.loser));

-- -------------------------------------------------------------------------------------------------
-- 4. Removed positions leave the LIBRARY only.
-- -------------------------------------------------------------------------------------------------
DELETE FROM catalog_templates ct
 USING _del d
 WHERE ct.trade = d.trade AND ct.type = 'WORK' AND ct.unit = d.unit
   AND lower(trim(ct.name)) = lower(trim(d.name));

-- -------------------------------------------------------------------------------------------------
-- 5. Self-checks, each about THIS migration's own work (review B-50).
-- -------------------------------------------------------------------------------------------------
DO $$
DECLARE v_bad text;
BEGIN
    SELECT string_agg(r.trade || ' / ' || r.name, '; ') INTO v_bad FROM _reprice r
     WHERE NOT EXISTS (
            SELECT 1 FROM catalog_templates ct
             WHERE ct.trade = r.trade AND ct.type = 'WORK' AND ct.suggested_price = r.new_price
               AND lower(trim(ct.name)) = lower(trim(r.name))
               AND ct.unit = COALESCE((SELECT x.to_unit FROM _unit x WHERE x.trade = r.trade
                                          AND x.from_unit = r.unit
                                          AND lower(trim(x.name)) = lower(trim(r.name))), r.unit));
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V240: price(s) did not land: %', v_bad;
    END IF;

    SELECT string_agg(DISTINCT d.position_name, '; ') INTO v_bad FROM (
        SELECT n.user_id, lower(trim(n.position_name)) AS position_name FROM _notified n
         GROUP BY 1, 2 HAVING count(*) > 1) d;
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V240: a master was handed two notices for one position: %', v_bad;
    END IF;

    SELECT string_agg(DISTINCT u.trade || ' / ' || u.name, '; ') INTO v_bad FROM _unit u
     WHERE EXISTS (SELECT 1 FROM catalog_items ci
                    WHERE ci.source = 'LIBRARY' AND ci.type = 'WORK' AND ci.trade = u.trade
                      AND ci.unit = u.from_unit AND lower(trim(ci.name)) = lower(trim(u.name))
                      AND NOT EXISTS (SELECT 1 FROM catalog_items x
                                       WHERE x.owner_id = ci.owner_id AND x.trade = ci.trade AND x.type = 'WORK'
                                         AND x.unit = u.to_unit AND lower(trim(x.name)) = lower(trim(u.name))))
        OR EXISTS (SELECT 1 FROM estimate_template_items i JOIN estimate_templates t ON t.id = i.template_id
                    WHERE t.owner_id IS NULL AND t.is_default AND (t.trade IS NULL OR t.trade = u.trade)
                      AND i.unit = u.from_unit AND lower(trim(i.name)) = lower(trim(u.name)));
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V240: a library copy or bundle line was left on the old unit: %', v_bad;
    END IF;

    -- A unit change answers in the new unit whenever it answered in the old one.
    SELECT string_agg(DISTINCT u.name, '; ') INTO v_bad
      FROM _unit u JOIN _key k ON k.name = u.name
     WHERE EXISTS (SELECT 1 FROM material_norm n WHERE n.owner_id IS NULL AND n.unit = u.from_unit AND n.name_key = k.k)
       AND NOT EXISTS (SELECT 1 FROM material_norm n WHERE n.owner_id IS NULL AND n.unit = u.to_unit AND n.name_key = k.k);
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V240: a unit change lost its norm: %', v_bad;
    END IF;

    SELECT string_agg(DISTINCT i.name, '; ') INTO v_bad
      FROM estimate_template_items i JOIN estimate_templates t ON t.id = i.template_id
      JOIN _dup d ON lower(trim(i.name)) = lower(trim(d.loser)) AND i.unit = d.unit
     WHERE t.owner_id IS NULL AND t.is_default;
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V240: default bundle lines still on a removed wording: %', v_bad;
    END IF;

    SELECT string_agg(x.name, '; ') INTO v_bad FROM (
        SELECT d.trade, d.loser AS name, d.unit FROM _dup d
        UNION ALL SELECT d.trade, d.name, d.unit FROM _del d) x
     WHERE EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = x.trade AND ct.unit = x.unit
                     AND lower(trim(ct.name)) = lower(trim(x.name)));
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V240: a removed position is still in the library: %', v_bad;
    END IF;

    RAISE NOTICE 'V240: % prices, % price notice(s), % unit change(s), % merged, % removed',
        (SELECT count(*) FROM _reprice), (SELECT count(*) FROM _notified),
        (SELECT count(*) FROM _unit), (SELECT count(*) FROM _dup), (SELECT count(*) FROM _del);
END $$;
