# «Помічник», етап 3 — «Скласти кошторис» з ескізу (V249, PWA 1.117.0)

- **Status:** ✅ code + tests + live check, NOT committed (owner's OK pending, the stage stops here). Ships with 2a/2b
  in 1.117.0.
- **Migration:** V249 — `assistant_session.source` (VOICE / SKETCH).
- **Feature:** `Feature.SKETCH_IMPORT` (PRO + TEAM), as the sketch itself; FREE sees the button with «PRO» (painted door,
  trigger `SKETCH_ESTIMATE`).

## Goal (owner, 2026-12-22)

After a sketch is recognised and saved, «Скласти кошторис?»: his trades ticked first, the others as chips with «how
many questions I will still ask». For each trade a list of «what to know» lives in CODE; what the sketch already says
is never asked. No prices → the oblast figures «орієнтовно». Then the same «Ціна» → «Перевірка» → «Клієнту» as 2a.

## Owner's decisions (2026-12-23)

1. **One estimate, by rooms** (V232 `estimate_items.room` = the measured room's name); inside a room the lines are
   grouped by the kind of work — the line's category is the trade group's name («Електрика», «Плитка»), no new
   entity. The macro's «Скласти 3 кошториси» reads «Скласти кошторис». «Split the estimate by trade» (for a master
   who needs electrical separately for another crew) → open-questions, later, if masters ask.
2. **Electrical metres** (chases, cable) — one number each on «Ціна», «Не треба» beside it. If the object has a
   «Розмітка на фото» with electrical routes, their sum is pre-filled «з розмітки» (his own measurement, computed by
   the PWA with the markup's own `routeTotals` — no second copy of the geometry); otherwise empty, no figure of ours.
3. **«Підлоги»** joins as a chip: the floor area from the sketch, one question «Яке покриття?» (ламінат / кварцвініл
   / стяжка / інше). Screed thickness is not asked — the library's screed positions do not depend on it (they split
   by AREA: «до 20 м²» / «понад 20 м²», picked by code). Skirting = perimeter minus doors, only when the sketch gave
   the perimeter.
4. Version: together with 2a/2b in 1.117.0, one «Що нового».

## The flow

1. Sketch saved → (the photo question) → **«Скласти кошторис?»**: the summary card (rooms · floor m² · walls · ceilings
   · windows / doors · height), «Твоє» (his trades, ticked), «Ще можна» (chips with the number of questions), the
   main button «Скласти кошторис ›», «Ні, лише зберегти заміри». The same entry sits on «Заміри» when rooms exist.
2. **Questions**, one screen, only for the ticked trades that have any: Так/Ні, chips, «−/+» with typical numbers
   («типово — виправ»). Walls without a height (the sketch had none) → one question «Висота стель», pre-filled 2,7
   «типово — виправ»; the answer is written into those walls in «Заміри» (through `MeasurementService.updateItem`),
   so the estimate lines stay tied to the measurements.
3. Code builds the estimate — **no model call** (0 ₴ of AI). Lines carry `measurementRefs` to their room's elements
   (the quantity is the server's `sumForRefs`), a count line (points) carries the count. Price: his row → the market
   figure «орієнтовно» (`PriceHintService`) → a one-number question; never 0 ₴.
4. «Ціна» → «Перевірка» → «Клієнту» → «Готово» — 2a/2b unchanged; the home card «Продовжити».

## «What to know» per trade, and the lines (library names; where several fit, the one HE uses most, else the first)

Surfaces per room come from the measurement names: «Підлога» = FLOOR, «Стеля» = CEILING, «Стін…» = WALLS (net of
openings), «Периметр» = PERIMETER. A door = an opening ≥ 1,9 m high. Protection and clean-up are one line per room
whatever trades ask for them (first and last in the room).

| Trade group (category) | Questions | Lines per room (surface) |
|---|---|---|
| 🎨 Малярні роботи | «Стелі теж фарбуємо?» (Так) | Захист підлоги (floor) · Грунтування перед шпаклівкою · Шпаклювання фінішне (2–4 рази) · Шліфування стін/стель (фінішне) · Грунт-фарба (праймер під фарбу) · Фарбування стін/стель (білий) (walls + ceilings) · Прибирання (floor) |
| Штукатурка | «Стелі теж штукатуримо?» (Ні) | Грунтування основи перед штукатуркою, армуванням · Штукатурні роботи (стелі: Ручна штукатурка стелі по маяках) · Шліфування штукатурки |
| 🧱 Гіпсокартон | «Що обшиваємо?» стелю / стіни / обидва (стелю) | Монтаж гіпсокартону на стелю рівну / на стіни · Шпаклювання швів ГКЛ та шурупів зі шліфуванням |
| Плитка | «Де плитка?» per room (ванна, санвузол: підлога + стіни; кухня: фартух; інші: ні) · «Висота плитки на стінах» (room height) · «Формат» (his most used, else 300х600) | Ґрунтування поверхні · Нанесення гідроізоляційної мастики у 2 шари (bathroom floor) · Укладання плитки {формат} · Заповнення швів цементною сумішшю; фартух = one quantity question |
| Підлоги | «Яке покриття?» ламінат / кварцвініл / стяжка / інше (ламінат); rooms without a tiled floor, not bath / WC / balcony | ламінат: Укладання ламінату прямим способом · кварцвініл: Укладання замкового кварцвінілу (SPC) на підкладку · плінтус (perimeter − doors) · стяжка: Ґрунтування основи під стяжку · Встановлення маяків для стяжки · Цементно-піщана стяжка до 20м2 / понад 20м2 · інше: «Укладання покриття підлоги», price asked |
| ⚡ Електрика | points per room «−/+» (typical by room name) · «Щит міняємо?» (Ні) · «Штроби в чому?» бетон / цегла / газоблок (цегла) · «Світильники вішаємо?» (Ні) | Отвір для підрозетника в {бетоні/цеглі/газоблоці} · Монтаж підрозетника · Установка та підключення розеток та вимикачів (bathroom sockets: вологозахищеної розетки IP44) · світильники: Так → підвісного світильника, люстри простої; Ні → Вивід кабелю під світильник; object-wide: Штроблення під електрокабель 20х20 (в …) м? · Прокладка кабелю до 2,5 мм² в гофрованій трубі м? · щит: Демонтаж старого, Монтаж накладного 12-36 модулів, Збірка за 1 модуль (модулів?) |
| 🚰 Сантехніка | water / drain points per wet room «−/+» | Виводи по точках з кінцевим елементом · Виводи каналізації по точках |

Typical points (shown, corrected with «−/+»): kitchen 6 sockets / 1 switch / 2 lights, room 4/1/1, hall 2/2/2,
bathroom 1/1/2, WC 0/1/1, balcony 1/1/1, storage 0/1/1; water / drain: bathroom 5/4, WC 1/1, kitchen 3/2.

Group order in a room follows the work: plaster, drywall, electrical, plumbing, tiling, painting, floors.

## Where it lives

- Backend: `SketchRecipes` (pure: room kinds, questions, typical answers, the lines), `SketchEstimateService` (the plan,
  his rows by `CatalogNameKey` — the wording he uses most — prices, the height written back, lines joined per row),
  `AssistantService.startFromSketch`, `EstimateService.appendMeasured` (the one door: catalog description / note /
  trade copied, `measurementRefs` summed by the server, `room`), `GET /api/assistant/sessions/sketch-plan`,
  `POST /api/assistant/sessions/sketch`; `AssistantView.source`, `Question.suggestedVia` (MARKUP); admin funnel
  «з ескізу: N, надіслали M».
- PWA: `SketchEstimatePage` (`/projects/assistant/sketch?project=`), `markupMetres.ts` (the markup's own `routeTotals`
  over the object's marked photos, sockets + lighting + power), `SketchReviewSheet.onCommitted` → the page after the
  photo question, «🧾 Скласти кошторис із замірів» on «Заміри» (FREE: «PRO», trigger `SKETCH_ESTIMATE`), «З розмітки на
  фото — перевір і додай» on «Ціна», «Від замірів до клієнта —» on «Готово», «Що нового» 1.117.0 third point.

## Live check (2026-12-23, dev DB, a fresh PRO master: painter + tiler, library catalog)

A kitchen 3 × 4 (walls 2,7, a door, a window, perimeter 14), a bathroom 2 × 2 with walls WITHOUT a height, a bedroom
3,5 × 4; painting + tiling + electrical + floors, height answered 2,5, markup 31,25 m. V249 applied; 37 lines by room,
114 515 ₴; the bathroom walls got 2,5 m in «Заміри» (18,6 m² = 8 × 2,5 − 0,7 × 2); skirting = perimeter − door
(13,2 / 14,2); the apron and chase / cable asked (31,3 «з розмітки»); electrical «орієнтовно» (not his trade); the PDF
prints room → sections → «Разом по приміщенню». Found and fixed on the way:

- **The bathroom's walls were tiled AND painted** — painting now skips walls under tile (none when tiled to the
  ceiling, the area above a lower tile line otherwise).
- **Tile 2,7 m high in a 2,5 m room** (the typical height came from the tallest room) — a tile line at or above the
  room's height is the whole wall, tied to the walls.
- **Two «Шпаклювання фінішне» lines in one room** (walls and ceiling have different candidate lists, the same row was
  picked) — lines are joined after the row is picked.
- **«Захист підлоги» under «Плитка»** in a kitchen with only an apron — protection and clean-up read «Загальні роботи».

## Not in 3 (said so, not hidden)

- «Познач точки на фото» as the source of the counts — markup points are per photo, not per room; the counts are «−/+»
  with typical numbers, the markup gives the metres. Open-questions.
- A separate estimate per kind of work (owner: later, if masters ask). Open-questions.
- The apron's size, the panel's modules — one number on «Ціна» each, never ours.
- Openings in tiled walls at a lower tile line: a window is taken on a 0,9 m sill.

## Tests

Backend: `SketchRecipesTest` (17: room kinds by word start, surfaces by name, painting / plaster / drywall / tiling /
floors / electrical / plumbing lines, a measured 0 asked, tile height, skirting, paint not under tile, lines joined,
«Загальні роботи», the height written in the wall's unit), `SketchEstimateIntegrationTest` (3: the plan; one estimate by
rooms tied to the measurements, the height in «Заміри», market «орієнтовно», chase / cable «з розмітки», answers →
lines, then «Перевірка»; FREE refused, a foreign object not found, no run written), IDOR matrix (+2: sketch-plan,
sketch), the contract snapshot (`AssistantSketchRequest`). PWA: `SketchEstimate.test.tsx` (5).

## UI check

375 px and 1536 px, backend mocked: «Скласти кошторис?» (his two trades ticked, chips; with Електрика + Плитка ticked
the «своїх цін нема» line), «Кілька питань» top / middle / bottom (height, drywall chips, points «−/+», Так/Ні, rooms
for tile, formats), «Ціна» with two «з розмітки» questions, the «Заміри» tab with the new entry. Fixed because of it: the
«своїх цін нема» sentence (wrong case), «Ціна» opened scrolled to the questions' bottom.

## Deep review, block A (2026-12-23, not committed)

- **A4 — one attempt, one run.** `AssistantSketchRequest.id` (made by the phone once per attempt, `newUuid()`): a
  retry returns the run it already made, someone else's id is 404. The heights written into «Заміри», the run, its
  estimate and its lines are one transaction (`tx()`; the sketch is code, no model call inside) — a failure half way
  leaves none of them; two copies at once land on the primary key and answer with the other. After an error the page
  asks the server for its attempt's run and opens it if it exists. Tests: `SketchEstimateIntegrationTest` (same id
  twice, two at once, a foreign id, a failure half way via a test trigger), `SketchEstimate.test.tsx` (the retry
  sends the same id; a run made though the answer was lost opens).
