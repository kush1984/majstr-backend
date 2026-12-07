-- A consolidated estimate keeps its rooms (iteration-consolidated-rooms). A master rolled «Кухня»,
-- «Коридор» and «Ванна» into one estimate and the lines came out mixed: sections are categories, so
-- the kitchen's «Демонтаж» and the bathroom's «Демонтаж» merged, and the client could not tell which
-- room a line belonged to or what each room cost.
--
-- `room` is the part of a consolidated estimate a line belongs to — the source estimate's name,
-- copied at consolidation (a snapshot, like category: renaming the source later changes nothing
-- here). NULL on every ordinary estimate, which then renders exactly as before. Inside a room the
-- category sections stay as they were.

ALTER TABLE estimate_items ADD COLUMN room VARCHAR(255);

DO $$
DECLARE
    roomed integer;
BEGIN
    -- Our own work only: no existing line may come out in a room.
    SELECT COUNT(*) INTO roomed FROM estimate_items WHERE room IS NOT NULL;
    IF roomed > 0 THEN
        RAISE EXCEPTION 'V232: % line(s) came out with a room', roomed;
    END IF;
END $$;
