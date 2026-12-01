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

## Step 3 — what the walk itself says (2026-11-30) 🛠 not committed

The owner's prod run of the lesson sketch came back as ONE nameless room with nothing in it, while its
warnings said the outlines were read. Locally (claude-sonnet-5-5, the same sketch, the same prompt) the
model returned all four rooms — so the prod answer is not reproduced; which model the sketch flow uses on
Railway (`AI_FLOW_SKETCH`, else `AI_PROVIDER`/`ANTHROPIC_MODEL`) is the owner's to check. The local
answer showed two real faults, fixed:

- **A side the model left 0 is computed when the walk says it** (`closeTheWalk`): along each axis the
  lengths must balance, so ONE unknown side per axis IS that balance. The room is then flagged low with
  «сторону N пораховано із замикання контуру — звірте з аркушем». Two unknowns on an axis stay unknown.
  The top room (R4,85 D2,95 L5,01 U? R? U1,95) becomes an L of 14,47 m².
- **An L is recognised on a tape-rounded walk** (5,01 against 5,00): the cut corner is the closest pair,
  within 2 × the closure tolerance of the gabarit's area — the middle and left rooms are Ls again.
- **A room that comes back empty logs the model's answer** (first 4000 chars), so the next one can be read.
- The bottom room genuinely does not close (Σ down 4,69 vs Σ up 4,27 on the sheet): it stays a contour
  with the gap shown, for the master to resolve.

## Step 4 — the same answer every time (2026-11-30, before lesson 2) ✅ pushed (`03446e3`, PWA `daeea4c`)

Owner: «ми до конкретного ескізу не привязуємось … завтра урок а воно працює через раз». Prod used the
default model for every AI flow (only `ANTHROPIC_API_KEY` is set on Railway): `claude-sonnet-5-5`.

**Measured** — the lesson sketch, 3 reads per model, through the real service:

| | rooms 1, 2 (L) | room 3 (L) | room 4 (contour) |
|---|---|---|---|
| Sonnet 5.5 ×3 | identical | 6,28 / 6,30 / 6,28 — a digit read two ways | open ×2, once «closed» at 23,45 with a side missed |
| Opus 5.5 ×3 | identical | identical | open ×3 (the sheet's own sides disagree by ~0,4 m) |

No read came back with an empty room (the owner's prod screenshot was not reproduced).

- **The sketch flow is pinned to Opus** (`ai.flows.sketch` default `anthropic:claude-opus-5-5`, owner's
  decision); `AI_FLOW_SKETCH` still overrides it.
- **One more read when the model fails** (`needsSecondRead`): no rooms, or a room with nothing in it.
  The better of the two (more complete rooms) is shown. An outline that does not close is NOT read
  again — on this sketch it was the sheet in 5 of 6 reads, and a second read only doubled the wait
  (~40 s → ~75 s).

**The pre-lesson check (PWA 1.97.2, `daeea4c`)** — the measurement chain walked end to end; found and fixed:
- **A sketch with one room that does not close could not be saved at all**: its floor and ceiling had no
  area, so «Додати до замірів» stayed off until the master deleted them. Now an open contour
  (`isOpenContour`) and a wall with only one of its two sizes (`isPartialRect`) are saved «to measure»
  and finished in «Заміри» (the server already kept them at 0). Checked: 9 elements, two rooms, one
  open — the button is on.
- **Offline, a length-mode run read double** when «Низ» was ticked: the PWA's `measurementCalc.linear`
  ignored `mode: 'length'` that the server honours. Mirrored now (test pins it, and a «poly» offline).
- Confirmed, no change: FREE sees «Взяти із замірів» (`TEMP_FREE_GETS_MEASUREMENTS_AND_ECONOMY`); the
  manual editor offers «Контур по сторонах»; a «to measure» element is greyed and not pickable; the
  room's header area reads its «Підлога».
- Known, not changed: switching the sheet's unit dial in the review rescales surfaces only — a
  «Периметр», partition or reveal stays in the unit the model guessed (as before this work).


## Step 5 — a БТІ passport is read, not refused (2026-12-01, lesson 2 day) ✅ pushed (`cc3f126`, PWA `02a1035`)

Owner: «не має бути мега складно отакі фото техпаспортів також розпізнавати … по максимуму робимо нашим
кодом, щоб не було після двох прогонів кожен раз різний результат». Since `f62b67d` (2026-08) every
printed sheet was named `PRINTED_PLAN` and refused, because the passport read then lost its printed areas
(rooms built as rect of two chains, 8 % / 16 % off on prod with nothing on screen to say so) and the
import conveyor it was handed to is switched off. Steps 2-4 gave this path what it lacked: the model only
copies, the system builds the room from the walk.

- **`sheetKind` has three values** — `HAND_DRAWN`, `PASSPORT` (read here), `PRINTED_PLAN` (a designer's
  millimetre plan: still named, not read). Anything else still leans `PRINTED_PLAN`.
- **The model copies, per room:** `number` («7», «1а», «III»), `name` only where a sheet spells the purpose
  (the ЕКСПЛІКАЦІЯ, matched to the plan BY NUMBER), the outline walk (usually two printed sizes → a
  rectangle R a, D b, L a, U b), the height printed in that room, and `printedArea` (the fraction or the
  explication's column 6). Openings on a passport have no sizes → none. The old «Стеля/Підлога rect, Стіни
  perimeter × height» passport instruction is gone (it contradicted the walk).
- **The system decides, the same way every read:** unit forced to metres (п.60, never the model's guess);
  «H=2850» read as millimetres (> 10 ⇒ mm, `passportHeight`); the room named «N Назва» / «Приміщення N»
  (`roomName`); rooms sorted by number (`numberKey`: 1, 1а, 2, 10, then Roman shared premises) — Opus
  listed them 1, 3, 2, 4 on one read; walls, perimeter and floor shape as for кроки.
- **The floor is held to the printed area** (`areaCheck`): within 3 % (at least 0,1 m²) → note «збігається
  з техпаспортом (14,8 м²)»; outside → floor + ceiling + room `low`, note «за розмірами X м², у
  техпаспорті Y м² — кімната не прямокутна або цифру прочитано не так». This is the August failure made
  visible instead of silent. A balcony / loggia / terrace / veranda never matches — its area is printed
  reduced by a coefficient (п.73) — and always asks for a tape. Applies to any sheet that writes an area.
- **A failed passport read is read again**, like a sketch (`needsSecondRead` skips only `PRINTED_PLAN`).
- **PWA:** `sheetKind` union gains `PASSPORT` (an older PWA already reviews anything but `PRINTED_PLAN`, so
  the backend can ship alone); `sketch.printedPlanOnly` now names a designer's plan and says passports are read.

**Measured** (Opus 5.5, through the real service, lesson files):

| Sheets | Result |
|---|---|
| 4 plan, ×3 | identical: 14,83 / 13,28 / 11,26 / 9,58 m² — all «збігається»; walls of 1 and 4 at H 2,57 / 2,50, of 2 and 3 waiting for a height; order 1,3,2,4 once → now sorted |
| 4 + 4а explication | «1 Тамбур», «2 Коридор», «3 Кімната», «4 Кухня», same figures; the model also flagged the sample's own error (col. 8 of room 2 = 2,4 against 13,3; «Всього 38,1» ≠ 49,0) |
| 3 printed scheme | still `PRINTED_PLAN`, refused |
| 1 hand sketch | unchanged: 14,47 / 13,76 / 6,30, bottom room open (the sheet's own sides) |

Not done: a passport window/door has no size, so walls carry no openings; a room whose own chain is not
printed comes back with sides 0 and a floor «розміри прочитано не всі». A designer's plan stays refused.

## Step 6 — a second sketch goes after the first, not between (2026-12-01) ✅ pushed (`f4189e4`, PWA `03bcd72`)

Owner: «взяв ескіз 4 і добавив 4 приміщення, потім взяв ескіз 1 … я не отримав 8 приміщень … тихо
перезатирає?». Reproduced end to end (local backend + PWA, real Opus, file 4 then file 1 into one object):
nothing is overwritten — 8 rooms, 48,95 + 34,53 = 83,48 m². But every imported batch numbered its rooms
from 0 and the list sorts by that number, so the second sketch came back INTERLEAVED (П1, К1, П2, К2 …),
with the sketch's open bottom room at 0 m² — on a phone that reads as rooms replaced.
- `createFromSketch` / `createImported` start the batch at the object's highest room order + 1
  (`nextRoomOrder`); a manual room is unaffected. Rooms already interleaved stay as they are.
- PWA: `ShapeDiagram` keyed contour vertex labels by name, and a contour's corners have none — every
  label was `vundefined` (React duplicate-key warnings on each contour room). Keyed by index.
