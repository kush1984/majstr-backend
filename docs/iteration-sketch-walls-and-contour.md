# Sketch walls without a height, and «Контур по сторонах»

- **Status:** ✅ PUSHED 2026-11-30 — backend `97e7bc4`, PWA `871228c` (1.97.0).
- **Migrations:** none.
- **PWA:** 1.97.0.
- **Goal (owner, 2026-11-30, preparing lesson 2 «Заміри»):** two failures on a real master's sketch
  (`C:\Work\Trainings\Lesson2\Приклади ескізів\1_…png`):
  1. «висоту приміщень не вказано, тому стіни не заповнено» — the walls should come anyway, with
     the length the sketch gives; the master types one height, or deletes a wall he does not need.
  2. A room with niches and steps came back as «прочитано лише габарит 6,43 × 2,68 як
     прямокутник» — the wrong floor and no walls at the steps. «тут треба подумати» → a contour
     walked side by side, directions as arrows («стрілками»).

## 1. Walls without a height

- **The prompt** (`SketchImportService`): every room gets its walls, one per side of its outline,
  even when no height is written — a «rect» with `a` = the side, `b` = 0, confidence low, note
  «висоту не вказано». A wall is never dropped for a missing height.
- **Saved incomplete:** `MeasurementService.importedResult` — on the sketch and project-import commits
  a SURFACE whose planes are not all measured is kept with result 0 instead of failing the commit.
  Any other type, or a payload that is not a surface, still refuses. The manual editor still saves
  only an element with an area.
- **Review (PWA `SketchReviewSheet`):** a room with walls missing a height shows one field «Висота стін»
  (the sheet's unit) + «Підставити»: every such wall gets it (`withHeight`, the wall's editor
  remounts). Left empty, those walls are still committed (`MeasurementItemForm.allowPending`).
- **Afterwards:** in «Заміри» such a wall reads «впишіть висоту» instead of «0 м²»; the room's
  breakdown leaves it out; «Взяти із замірів» shows it greyed and not pickable (a 0 never slips into a
  line). Opening it shows the length filled and the height empty (`toDraft` reads a stored 0 as blank).
- `features/measurements/pendingHeight.ts`: `missingHeight` (one rect, a > 0, no b), `withHeight`,
  `isToMeasure` (result ≤ 0).

## 2. «Контур по сторонах» — shape `poly`

- **Data, no schema change:** a surface segment `{shape: "poly", mode: "RDLDLU", values: {s1…sN}}` —
  the mode IS the walk, one letter per side (R →, D ↓, L ←, U ↑), `s<i>` side i's length, in the
  surface's unit.
- **Formula (mirrored — change both):** `Shapes.poly` ↔ `shapes.ts` `polyVariant`. Walk the sides,
  shoelace the vertices. At least 4 sides, every one measured, and the walk must return to its start
  within **1 % of the perimeter** (`POLY_CLOSE_TOLERANCE`, tape rounding) — else refused (server) /
  «Контур не замикається на X м — перевірте довжини й стрілки» (PWA). The PWA walks y up (its diagram's
  axis), the server down; |shoelace| is the same.
- **Editor (`PolySidesInput` inside `ShapeInput`):** a row per side — its number (as on the drawing),
  four arrows, the length, ✕ (not below 4 sides); «+ Сторона» turns clockwise from the last side.
  Shows the perimeter («для плінтуса, профілю»). The diagram draws the actual walk, unmeasured sides
  at the average of the measured ones, so an open contour shows where it fails to close.
  Available everywhere `ShapeInput` is: «Заміри» and the line's «Порахувати за розмірами».
- **Sketch:** the schema's plane gains `sides: [{dir, len}]`; the prompt: a room whose outline is
  neither a rectangle nor one L is NEVER its gabarit — floor and ceiling are one «poly», walked
  clockwise from the top-left corner, short sides included; R lengths must equal L, D equal U, else
  low confidence and the sides named; walls one per side. `SketchImportService.polySegment` turns
  `sides` into the segment; an unknown direction drops the plane, an unread length is a blank field.

## Not built

- «Стіни з контуру» in the manual editor (a floor contour → one wall per side) — the sketch does it;
  by hand the master adds walls. Offer if asked.
- Non-right angles (a slanted wall) — the contour is orthogonal; a bay or a diagonal stays
  «Зі зрізаним кутом» / planes.

## Also in this batch (not yet committed)

- `offlinePrefetch`: measurements are prefetched on FREE too while they are open to FREE
  (`TEMP_FREE_GETS_MEASUREMENTS_AND_ECONOMY`) — a FREE master on a site with no signal found an object he
  had not opened online with no measurements.

## Step 2 — the model reads, the system builds (2026-11-30, PWA 1.97.1) ✅ pushed (`3f6f687`, PWA `5861b91`)

Owner, testing step 1 on the lesson sketch: the same kind of room came back once as «Г-подібна», once as
a contour; «нам треба в ШІ брати тільки те що застосунок сам не може знайти чи обчислити … щоб якщо 2 рази
кинули на обрахунок замірів … не отримуємо інший результат». And the wall he gave a height kept saying
«висоту не вказано»; «де майстер може пагонаж поглянути?».

- **The model returns per room only what is written:** `height` (0 if none), `outline` — the floor walked
  clockwise, each side `{dir, len, openings}` — and `items` only for what the outline does not give
  (a partition, a separate skirting run, a gable; or the whole room when it cannot be walked at right
  angles). Never floor, ceiling or walls for an outlined room.
- **The server builds** (`SketchImportService.roomFromOutline`): floor and ceiling one plane each; the
  figure is decided by `simplestFigure` — 4 sides → rectangle, 6 sides with one corner stepped in → L
  (A×B gabarits, a×b the corner, checked against the walk's area), anything else → «Контур по сторонах»;
  one wall per side, its length × the height, with that side's openings (no height → b = 0, flagged
  «висоту не вказано»); and a «Периметр» run in м.п. (`perimeterOf`, only when every side was read) — what
  skirting, a ceiling profile or a cornice line takes via «Взяти із замірів». A floor/ceiling/wall the model
  adds anyway for an outlined room is dropped (`isRoomShell`), never counted twice.
- **PWA:** «Підставити» clears the wall's «перевірте» and «висоту не вказано».
- The same reading always gives the same figures; only a misread digit can differ between two runs.

