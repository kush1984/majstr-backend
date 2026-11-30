-- V230 — an object remembers whether it took one of the FREE cap's slots (iteration-read-only-objects).
--
-- On FREE only the first objects that took a slot can change (ObjectWriteGuard). A manual create always
-- takes one (LimitService.reserveProjectSlot), unless it was paid for. Until now an object «Перенести в
-- Majstr» made (V201) never did, so a newcomer who moved 10 jobs in and made nothing by hand found all
-- ten view-only (owner, 2026-11-30: «перші 2 будь-якого походження»). From here a transferred object
-- takes a slot while the master still has one, and stays outside the cap after that.
--
-- Which rows took a slot cannot be derived later (it depends on the counter at the time), so it is stored.

ALTER TABLE projects ADD COLUMN counts_in_cap boolean NOT NULL DEFAULT true;

-- Outside the cap: the training sample, a one-off paid object and every object transferred so far.
UPDATE projects SET counts_in_cap = false
 WHERE sample OR paid_at IS NOT NULL OR transferred_at IS NOT NULL;

-- Give a transferred object the slot it would have taken under the new rule: per master, while his
-- lifetime counter is below the FREE cap (2), his OLDEST transferred objects take the free slots and the
-- counter grows with them. A master who already made 2 by hand gets none — nothing he works in today
-- becomes view-only; only transferred objects that were view-only become writable.
WITH free_slots AS (
    SELECT u.id AS owner_id, GREATEST(0, 2 - u.lifetime_project_count) AS free
      FROM users u
     WHERE u.lifetime_project_count < 2
), ranked AS (
    SELECT p.id, p.owner_id,
           ROW_NUMBER() OVER (PARTITION BY p.owner_id ORDER BY p.created_at, p.id) AS rn
      FROM projects p
     WHERE p.transferred_at IS NOT NULL AND NOT p.sample AND p.paid_at IS NULL
), granted AS (
    UPDATE projects p SET counts_in_cap = true
      FROM ranked r JOIN free_slots f ON f.owner_id = r.owner_id
     WHERE p.id = r.id AND r.rn <= f.free
    RETURNING p.owner_id
)
UPDATE users u SET lifetime_project_count = u.lifetime_project_count + g.n
  FROM (SELECT owner_id, COUNT(*) AS n FROM granted GROUP BY owner_id) g
 WHERE u.id = g.owner_id;

DO $$
DECLARE
    over_cap integer;
BEGIN
    -- Our own work only: no master may hold more transferred slots than the cap.
    SELECT COUNT(*) INTO over_cap FROM (
        SELECT owner_id FROM projects
         WHERE counts_in_cap AND transferred_at IS NOT NULL
         GROUP BY owner_id HAVING COUNT(*) > 2) x;
    IF over_cap > 0 THEN
        RAISE EXCEPTION 'V230: % master(s) got more than 2 transferred slots', over_cap;
    END IF;
END $$;
