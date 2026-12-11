-- =================================================================================================
-- V242 — the market price review of 2026-12, its second half: duplicates merged, wrong units fixed,
-- two library rows removed
--
-- Source: C:\Work\prompts\price-review-2026-12\SUMMARY.md groups 2–3 and the trade reports. Owner
-- rulings 2026-12-11 on a before → after table:
--
-- 1. MERGED (V167's shape: survivor = the row the default bundles use, else the clearer wording; the
--    loser leaves the library, a master's LIBRARY copy and his forks' lines take the survivor's name,
--    his own price kept). After V241 most pairs already carry one price:
--      Монтаж мауерлату → Монтаж маурлата (190); Настил з фанери або ОСП по кроквах → Монтаж
--      суцільного настилу з ОСБ на покрівлю (210); Обмазувальна гідроізоляція бітумною мастикою (1 шар)
--      → Гідроізоляція фундаменту мастикою (155); Установка диммера → Установка діммера
--      (світлорегулятора) (300); Влаштування арки з ГКЛ → Монтаж арки з гіпсокартону (1450); Монтаж
--      другого рівня стелі з ГКЛ (прямі / криволінійні елементи) → Перепад рівня стелі з ГКЛ (прямий /
--      радіусний) (575 / 690); Ґрунтування основи підлоги → Ґрунтування основи під стяжку (40 → 43);
--      Гідроізоляція плівкова → Плівкова ізоляція під стяжку (70) in BUILDER only — TILING keeps its
--      own «Гідроізоляція плівкова» row, so that wording is NOT recorded as renamed (the table is not
--      per trade, and the wording is still sold).
--    «Ґрунтування основи під епоксидну підлогу» (90) stays: another primer, another job.
--
-- 2. PRICE: «Гідроізоляція плівкою» (BUILDER, foundation) 220 → 120 — no source carried 220.
--
-- 3. UNIT CHANGES (V240's shape; the old unit's estimates are not touched). Two names said the old unit
--    in words and are reworded with it:
--      Обшивка інсталяції в т.ч. отвори          PIECE → M2            2000 → 2500 (market 2515–2690)
--      Встановлення лиштви (комплект)            SET   → PIECE         250 → 240  «Встановлення лиштви»
--      Монтаж дерев'яних віконних блоків         M2    → PIECE         700 → 1150 (market 1117–1188)
--      Монтаж гвинтових паль                     LINEAR_METER → PIECE  240 → 1700 (market ~1742 a pile)
--      Обв'язка радіатора (за точку; радіатор = 2 точки)  POINT → PIECE  750 → 700  «Обв'язка радіатора»
--    None of them has a material norm.
--
-- 4. REMOVED from the library (masters' copies and estimate lines untouched; no default bundle uses
--    them): «Армування кладки (сіткою, арматурою)» per м.п. (BUILDER — the M2 row is the one the
--    bundles use); «Монтаж вентиляції» per м.п. (CLIMATE, PLUMBING — too general; the duct positions
--    are separate rows).
--
-- Nothing refuses on the live library's state: whatever is not where the review found it is SKIPPED
-- with a WARNING (V176's production lesson). Self-checks `RAISE EXCEPTION` only about THIS migration's
-- own work (review B-50).
-- =================================================================================================

CREATE TEMP TABLE _reprice (trade varchar(50), name varchar(255), unit varchar(20),
                            old_price numeric(15,2), new_price numeric(15,2)) ON COMMIT DROP;
CREATE TEMP TABLE _unit (trade varchar(50), name varchar(255), from_unit varchar(20),
                         to_unit varchar(20), new_name varchar(255)) ON COMMIT DROP;
CREATE TEMP TABLE _dup (trade varchar(50), loser varchar(255), survivor varchar(255),
                        unit varchar(20), record_rename boolean) ON COMMIT DROP;
CREATE TEMP TABLE _del (trade varchar(50), name varchar(255), unit varchar(20)) ON COMMIT DROP;

-- Prices are matched on the row as it stands BEFORE the unit changes.
INSERT INTO _reprice VALUES
    ('BUILDER', 'Гідроізоляція плівкою', 'M2', 220.00, 120.00),
    ('FLOORING', 'Ґрунтування основи під стяжку', 'M2', 40.00, 43.00),
    ('DRYWALL', 'Обшивка інсталяції в т.ч. отвори', 'PIECE', 2000.00, 2500.00),
    ('DOORS_WINDOWS', 'Встановлення лиштви (комплект)', 'SET', 250.00, 240.00),
    ('DOORS_WINDOWS', 'Монтаж дерев''яних віконних блоків', 'M2', 700.00, 1150.00),
    ('BUILDER', 'Монтаж гвинтових паль', 'LINEAR_METER', 240.00, 1700.00),
    ('PLUMBING', 'Обв''язка радіатора (за точку; радіатор = 2 точки)', 'POINT', 750.00, 700.00);

INSERT INTO _unit VALUES
    ('DRYWALL', 'Обшивка інсталяції в т.ч. отвори', 'PIECE', 'M2', NULL),
    ('DOORS_WINDOWS', 'Встановлення лиштви (комплект)', 'SET', 'PIECE', 'Встановлення лиштви'),
    ('DOORS_WINDOWS', 'Монтаж дерев''яних віконних блоків', 'M2', 'PIECE', NULL),
    ('BUILDER', 'Монтаж гвинтових паль', 'LINEAR_METER', 'PIECE', NULL),
    ('PLUMBING', 'Обв''язка радіатора (за точку; радіатор = 2 точки)', 'POINT', 'PIECE', 'Обв''язка радіатора');

INSERT INTO _dup VALUES
    ('BUILDER', 'Монтаж мауерлату', 'Монтаж маурлата', 'LINEAR_METER', true),
    ('BUILDER', 'Настил з фанери або ОСП по кроквах', 'Монтаж суцільного настилу з ОСБ на покрівлю', 'M2', true),
    ('BUILDER', 'Обмазувальна гідроізоляція бітумною мастикою (1 шар)', 'Гідроізоляція фундаменту мастикою', 'M2', true),
    ('ELECTRICAL', 'Установка диммера', 'Установка діммера (світлорегулятора)', 'PIECE', true),
    ('DRYWALL', 'Влаштування арки з ГКЛ', 'Монтаж арки з гіпсокартону', 'PIECE', true),
    ('DRYWALL', 'Монтаж другого рівня стелі з ГКЛ (прямі елементи)', 'Перепад рівня стелі з ГКЛ (прямий)', 'LINEAR_METER', true),
    ('DRYWALL', 'Монтаж другого рівня стелі з ГКЛ (криволінійні елементи)', 'Перепад рівня стелі з ГКЛ (радіусний)', 'LINEAR_METER', true),
    ('FLOORING', 'Ґрунтування основи підлоги', 'Ґрунтування основи під стяжку', 'M2', true),
    ('BUILDER', 'Гідроізоляція плівкова', 'Плівкова ізоляція під стяжку', 'M2', false);

INSERT INTO _del VALUES
    ('BUILDER', 'Армування кладки (сіткою, арматурою)', 'LINEAR_METER'),
    ('CLIMATE', 'Монтаж вентиляції', 'LINEAR_METER'),
    ('PLUMBING', 'Монтаж вентиляції', 'LINEAR_METER');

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
        RAISE WARNING 'V242: repriced position(s) not in the library, skipped: %', v_bad;
        DELETE FROM _reprice r
         WHERE NOT EXISTS (SELECT 1 FROM _live l WHERE l.trade = r.trade AND l.name = r.name AND l.unit = r.unit);
    END IF;

    SELECT string_agg(r.trade || ' / ' || r.name || ' (' || l.live_price || ', expected ' || r.old_price || ')', '; ')
      INTO v_bad
      FROM _reprice r JOIN _live l ON l.trade = r.trade AND l.name = r.name AND l.unit = r.unit
     WHERE l.live_price <> r.old_price;
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V242: library price moved since the review, repriced anyway: %', v_bad;
    END IF;

    -- A unit change needs the old row, and nothing already standing where it would land.
    SELECT string_agg(u.trade || ' / ' || u.name, '; ') INTO v_bad FROM _unit u
     WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                         AND ct.unit = u.from_unit AND lower(trim(ct.name)) = lower(trim(u.name)))
        OR EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                     AND ct.unit = u.to_unit
                     AND lower(trim(ct.name)) = lower(trim(COALESCE(u.new_name, u.name))));
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V242: unit change(s) not applicable to the live library, skipped: %', v_bad;
        DELETE FROM _unit u
         WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                             AND ct.unit = u.from_unit AND lower(trim(ct.name)) = lower(trim(u.name)))
            OR EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = u.trade AND ct.type = 'WORK'
                         AND ct.unit = u.to_unit
                         AND lower(trim(ct.name)) = lower(trim(COALESCE(u.new_name, u.name))));
    END IF;

    -- A pair needs both rows in its trade; a recorded rename also needs the loser to be gone from
    -- every other trade (the rename table is not per trade).
    SELECT string_agg(d.loser, '; ') INTO v_bad FROM _dup d
     WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                         AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.loser)))
        OR NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                         AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.survivor)))
        OR (d.record_rename AND EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade <> d.trade
                         AND ct.type = 'WORK' AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.loser))));
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V242: duplicate pair(s) not applicable to the live library, skipped: %', v_bad;
        DELETE FROM _dup d
         WHERE NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                             AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.loser)))
            OR NOT EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = d.trade AND ct.type = 'WORK'
                             AND ct.unit = d.unit AND lower(trim(ct.name)) = lower(trim(d.survivor)))
            OR (d.record_rename AND EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade <> d.trade
                             AND ct.type = 'WORK' AND ct.unit = d.unit
                             AND lower(trim(ct.name)) = lower(trim(d.loser))));
    END IF;

    -- A removed position a default bundle still uses would price at 0 ₴: keep it, say so.
    SELECT string_agg(d.name, '; ') INTO v_bad FROM _del d
     WHERE EXISTS (SELECT 1 FROM estimate_template_items i JOIN estimate_templates t ON t.id = i.template_id
                    WHERE t.owner_id IS NULL AND t.is_default AND i.type = 'WORK' AND i.unit = d.unit
                      AND lower(trim(i.name)) = lower(trim(d.name))
                      AND (t.trade IS NULL OR t.trade = d.trade));
    IF v_bad IS NOT NULL THEN
        RAISE WARNING 'V242: removal(s) a default bundle still uses, skipped: %', v_bad;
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
  FROM (SELECT name FROM _unit UNION SELECT new_name FROM _unit WHERE new_name IS NOT NULL
        UNION SELECT loser FROM _dup UNION SELECT survivor FROM _dup) s(n);

-- -------------------------------------------------------------------------------------------------
-- 1. Prices, and at most one notice per master and name (V240's statements).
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
-- 2. Unit changes (V240's statements, with the reworded name where there is one): library row,
--    default bundle lines of that trade, every master's LIBRARY copy filed under that trade (his price
--    kept; one who already owns the new row is left alone), his forks' lines where his catalog now
--    carries the new row. A notice still open under the old wording follows it.
-- -------------------------------------------------------------------------------------------------
UPDATE catalog_templates ct
   SET unit = u.to_unit, name = COALESCE(u.new_name, ct.name)
  FROM _unit u
 WHERE ct.trade = u.trade AND ct.type = 'WORK' AND ct.unit = u.from_unit
   AND lower(trim(ct.name)) = lower(trim(u.name));

UPDATE estimate_template_items i
   SET unit = u.to_unit, name = COALESCE(u.new_name, i.name)
  FROM _unit u, estimate_templates t
 WHERE t.id = i.template_id AND t.owner_id IS NULL AND t.is_default
   AND (t.trade IS NULL OR t.trade = u.trade)
   AND i.type = 'WORK' AND i.unit = u.from_unit
   AND lower(trim(i.name)) = lower(trim(u.name));

UPDATE catalog_items ci
   SET unit = u.to_unit, name = COALESCE(u.new_name, ci.name)
  FROM _unit u
 WHERE ci.source = 'LIBRARY' AND ci.type = 'WORK' AND ci.unit = u.from_unit AND ci.trade = u.trade
   AND lower(trim(ci.name)) = lower(trim(u.name))
   AND NOT EXISTS (SELECT 1 FROM catalog_items x
                    WHERE x.owner_id = ci.owner_id AND x.trade = ci.trade AND x.type = 'WORK'
                      AND x.unit = u.to_unit
                      AND lower(trim(x.name)) = lower(trim(COALESCE(u.new_name, u.name))));

UPDATE estimate_template_items i
   SET unit = u.to_unit, name = COALESCE(u.new_name, i.name)
  FROM _unit u, estimate_templates t, template_default_override o
 WHERE t.id = i.template_id AND t.owner_id IS NOT NULL
   AND o.forked_template_id = t.id AND o.user_id = t.owner_id
   AND (t.trade IS NULL OR t.trade = u.trade)
   AND i.type = 'WORK' AND i.unit = u.from_unit
   AND lower(trim(i.name)) = lower(trim(u.name))
   AND EXISTS (SELECT 1 FROM catalog_items ci
                WHERE ci.owner_id = t.owner_id AND ci.type = 'WORK' AND ci.unit = u.to_unit
                  AND lower(trim(ci.name)) = lower(trim(COALESCE(u.new_name, u.name))))
   AND NOT EXISTS (SELECT 1 FROM estimate_template_items x
                    WHERE x.template_id = i.template_id AND x.unit = u.to_unit
                      AND lower(trim(x.name)) = lower(trim(COALESCE(u.new_name, u.name))));

UPDATE catalog_update_notices n
   SET position_name = u.new_name
  FROM _unit u
 WHERE u.new_name IS NOT NULL AND n.kind = 'PRICE_DRIFT' AND n.dismissed_at IS NULL
   AND lower(trim(n.position_name)) = lower(trim(u.name));

INSERT INTO catalog_renamed_position (old_name_key, new_name_key, unit, renamed_in)
SELECT DISTINCT ko.k, kn.k, u.from_unit, 'V242'
  FROM _unit u JOIN _key ko ON ko.name = u.name JOIN _key kn ON kn.name = COALESCE(u.new_name, u.name)
ON CONFLICT DO NOTHING;

-- -------------------------------------------------------------------------------------------------
-- 3. The duplicates (V240's part 3, a master's copy matched in the loser's trade).
-- -------------------------------------------------------------------------------------------------
INSERT INTO catalog_renamed_position (old_name_key, new_name_key, unit, renamed_in)
SELECT kl.k, ks.k, d.unit, 'V242'
  FROM _dup d JOIN _key kl ON kl.name = d.loser JOIN _key ks ON ks.name = d.survivor
 WHERE d.record_rename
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
  FROM _moved m, _dup d
 WHERE d.loser = m.loser AND d.record_rename
   AND n.user_id = m.owner_id AND n.kind = 'PRICE_DRIFT' AND n.dismissed_at IS NULL
   AND lower(trim(n.position_name)) = lower(trim(m.loser));

UPDATE catalog_items ci SET name = m.survivor FROM _moved m WHERE ci.id = m.id;

DELETE FROM estimate_template_items i
 USING _dup d, estimate_templates t
 WHERE t.id = i.template_id AND i.type = 'WORK' AND i.unit = d.unit
   AND (t.trade IS NULL OR t.trade = d.trade)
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
   AND (t.trade IS NULL OR t.trade = d.trade)
   AND i.type = 'WORK' AND i.unit = d.unit AND lower(trim(i.name)) = lower(trim(d.loser));

UPDATE estimate_template_items i
   SET name = d.survivor
  FROM _dup d, estimate_templates t, template_default_override o
 WHERE t.id = i.template_id AND t.owner_id IS NOT NULL
   AND o.forked_template_id = t.id AND o.user_id = t.owner_id
   AND (t.trade IS NULL OR t.trade = d.trade)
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
               AND (ct.unit, lower(trim(ct.name))) = COALESCE(
                       (SELECT (x.to_unit, lower(trim(COALESCE(x.new_name, x.name)))) FROM _unit x
                         WHERE x.trade = r.trade AND x.from_unit = r.unit
                           AND lower(trim(x.name)) = lower(trim(r.name))),
                       (r.unit, lower(trim(r.name)))));
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V242: price(s) did not land: %', v_bad;
    END IF;

    SELECT string_agg(DISTINCT d.position_name, '; ') INTO v_bad FROM (
        SELECT n.user_id, lower(trim(n.position_name)) AS position_name FROM _notified n
         GROUP BY 1, 2 HAVING count(*) > 1) d;
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V242: a master was handed two notices for one position: %', v_bad;
    END IF;

    SELECT string_agg(DISTINCT u.trade || ' / ' || u.name, '; ') INTO v_bad FROM _unit u
     WHERE EXISTS (SELECT 1 FROM catalog_templates ct
                    WHERE ct.trade = u.trade AND ct.type = 'WORK' AND ct.unit = u.from_unit
                      AND lower(trim(ct.name)) = lower(trim(u.name)))
        OR EXISTS (SELECT 1 FROM catalog_items ci
                    WHERE ci.source = 'LIBRARY' AND ci.type = 'WORK' AND ci.trade = u.trade
                      AND ci.unit = u.from_unit AND lower(trim(ci.name)) = lower(trim(u.name))
                      AND NOT EXISTS (SELECT 1 FROM catalog_items x
                                       WHERE x.owner_id = ci.owner_id AND x.trade = ci.trade AND x.type = 'WORK'
                                         AND x.unit = u.to_unit
                                         AND lower(trim(x.name)) = lower(trim(COALESCE(u.new_name, u.name)))))
        OR EXISTS (SELECT 1 FROM estimate_template_items i JOIN estimate_templates t ON t.id = i.template_id
                    WHERE t.owner_id IS NULL AND t.is_default AND (t.trade IS NULL OR t.trade = u.trade)
                      AND i.unit = u.from_unit AND lower(trim(i.name)) = lower(trim(u.name)));
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V242: a library row, copy or bundle line was left on the old unit: %', v_bad;
    END IF;

    SELECT string_agg(DISTINCT i.name, '; ') INTO v_bad
      FROM estimate_template_items i JOIN estimate_templates t ON t.id = i.template_id
      JOIN _dup d ON lower(trim(i.name)) = lower(trim(d.loser)) AND i.unit = d.unit
     WHERE t.owner_id IS NULL AND t.is_default AND (t.trade IS NULL OR t.trade = d.trade);
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V242: default bundle lines still on a removed wording: %', v_bad;
    END IF;

    SELECT string_agg(x.name, '; ') INTO v_bad FROM (
        SELECT d.trade, d.loser AS name, d.unit FROM _dup d
        UNION ALL SELECT d.trade, d.name, d.unit FROM _del d) x
     WHERE EXISTS (SELECT 1 FROM catalog_templates ct WHERE ct.trade = x.trade AND ct.unit = x.unit
                     AND lower(trim(ct.name)) = lower(trim(x.name)));
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'V242: a removed position is still in the library: %', v_bad;
    END IF;

    RAISE NOTICE 'V242: % prices, % price notice(s), % unit change(s), % merged, % removed',
        (SELECT count(*) FROM _reprice), (SELECT count(*) FROM _notified),
        (SELECT count(*) FROM _unit), (SELECT count(*) FROM _dup), (SELECT count(*) FROM _del);
END $$;
