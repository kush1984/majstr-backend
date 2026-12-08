-- «Фото до акта» (iteration-photo-markup, follow-up): the master picks object photos to go WITH an act —
-- above all the «Приховані роботи» ones, the pipes and cables before the wall was closed — and the client
-- sees them on the act's page and in its PDF.
--
-- A link, not a copy, while the act is open: the photo and its markup stay the master's to edit, and a
-- photo deleted from the object leaves the act (cascade). At the SIGNATURE the picture the client was
-- shown is copied into the signed document's own file (its key lives in the snapshot, like the logo), so
-- what was signed never changes after; these rows are then never written again (the act is immutable).

CREATE TABLE work_act_photo (
    id          UUID PRIMARY KEY,
    work_act_id UUID NOT NULL REFERENCES work_act(id) ON DELETE CASCADE,
    photo_id    UUID NOT NULL REFERENCES project_photo(id) ON DELETE CASCADE,
    sort_order  INT  NOT NULL,
    CONSTRAINT ux_work_act_photo UNIQUE (work_act_id, photo_id)
);

CREATE INDEX idx_work_act_photo_photo ON work_act_photo(photo_id);

DO $$
DECLARE
    n integer;
BEGIN
    SELECT COUNT(*) INTO n FROM work_act_photo;
    IF n > 0 THEN
        RAISE EXCEPTION 'V234: work_act_photo came out with % row(s)', n;
    END IF;
END $$;
