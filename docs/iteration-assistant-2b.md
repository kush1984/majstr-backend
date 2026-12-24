# «Помічник», етап 2b — «Перевірка» («Друге око») (V248, PWA 1.117.0)

- **Status:** ✅ code + tests + live check, NOT committed (owner's OK pending, the stage stops here). Ships together
  with 2a in one PWA version (1.117.0).
- **Migration:** V248 — `assistant_session.step` CHECK adds `CHECK`; `assistant_hint` (one row per hint per run,
  `UNIQUE(session_id, hint_key)`, state SHOWN / TEASED / ACCEPTED / REJECTED).
- **Feature:** `Feature.SECOND_EYE` — PRO + TEAM.
- **Next:** stage 3 — a sketch → estimates by trade (only after the owner's OK).

## Goal (owner, 2026-12-22)

A third step between «Ціна» and «Клієнту»: a second pair of eyes that says what is usually forgotten, what is priced
below his oblast, and what does not add up — every hint is a «Так» / «Лишити», nothing is changed without «Так».
FREE sees a little, the rest is an honest teaser for PRO.

## What it does

- **FORGOT** — floor protection, clean-up, debris removal after a demolition, waterproofing in a bathroom. Only when the
  estimate has ≥ 2 work lines; the row is HIS catalog's, at his price. The quantity is the floor from the room's sizes
  he said (2 × 2 → 4 m²), else the «підлога» lines; unknown → no hint by area. Debris = 1 m³. The quantity is editable.
- **CHEAP** — a line ≥ 15 % below the OBLAST median (`regional_price`, his region) → «Так» raises it to the median.
- **MISMATCH** — grout / washing quantity vs the tile area.
- **FREE** — two hints in full out of FORGOT + CHEAP together (the most useful by sum) and every MISMATCH (owner,
  2026-12-23; it was «the top 2 plus CHEAP/MISMATCH when ≤ 2 of that kind», up to 6); the rest are stored TEASED and
  shown as one line «Ще N підказки ≈ X ₴ — у PRO» (upgrade trigger `SECOND_EYE`). A TEASED hint cannot be accepted (403).
- «Додати всі» (PRO) — every open hint at once. «Так» goes through the estimate's own doors (append / update item).
- Admin «🤖 ШІ-виклики» → «Помічник»: funnel started → priced → checked → sent, the median time, hints shown / accepted
  by kind, teaser clicks, masters who paid after a teaser.

## Found in the live check and fixed (2026-12-22)

- **The model counted areas differently each run** («2 × (2 + 2) × 2,5» → 20 m² once, nothing the next). Now the model
  copies the room's SIZES and tags each position with its surface (WALLS / FLOOR / CEILING); code computes the area
  (`AssistantExtractor.Room`). A number he said wins; openings are not subtracted (shown, editable).
- **The size of a work varied** («Укладання плитки 100×100 / 300×600» picked at random). When he named no size, code
  picks the size HE uses most in his estimates, else the cheapest (an ordinary format, not a mosaic), and «Ціна» says
  «Не сказав, яка — взяв: … Зміниш у кошторисі.» (`AssistantView.assumed`). Three runs in a row now give the same sum.
- **FORGOT took the largest m² line as the floor** (24 m² of demolition → waterproofing ×6). Now the room's floor or the
  «підлога» lines only.
- **The FREE estimate cap of the object stopped the run silently** — now the object's own «Зняти ліміт» line
  (`ReadOnlyObjectBanner reason="estimates"`) shows on «Розкажи», the words kept.

## Owner's test and a full walk-through as a new master (2026-12-23)

The owner: «надиктував демонтаж плитки 14 кв. м і монтаж нової — в кошторис пішов тільки демонтаж; немає ніяких
підказок». Then a walk-through from registration (FREE, tiling + plumbing, Lviv) through every step, at 375 px and
1536 px. Found and fixed:

- **An area said once now covers the next job on that surface.** The prompt says so («зняти плитку 14 квадратів і
  покласти нову» → both 14) and trade synonyms are the same job (монтаж = укладання = покласти); words that only
  qualify a job («врахувати зарізки», «з підрізкою») are not positions. Live: 4 of 4 runs of his phrase → demolition +
  laying, 16 800 ₴ (before: demolition only). Safety net in code: a quantity question is PRE-FILLED with the one number
  said on the same surface (else in the same unit) — «Як у «Демонтаж плитки» — перевір і додай»; he still taps.
- **A surface is m²** even when it is not in his catalog («фарбування стін — скільки, шт?» was wrong).
- **«Ціна» shows the lines** under each section — «14 м² × 250 ₴» — and the quantity is corrected on the row
  (`POST …/lines/{itemId}`, through `updateItem`; PRICE / CHECK only). The «typical size» note sits on its line.
- **A price question after a quantity answer started with the quantity in it** (the row kept its state: one tap = 25 ₴
  per m²). Keyed by kind now.
- **«Перевірка» with no room sizes**: grout and primer take the tile being laid (`tileArea`); waterproofing, protection
  and clean-up are shown with an empty «?» field — «Так» waits for his number, the sum follows it; «Додати всі N»
  counts only cards with a number. Debris, grout, primer and waterproofing are offered for a single job.
- **Waterproofing was offered in a kitchen**: «облицювання / фарбування / ґрунтування» contain «ванн». A bathroom is now
  a word that STARTS so (`BATHROOM` pattern).
- **FREE teaser said «≈ 0 ₴»** when the teased cards had no sum — now «Ще 3 підказки — у PRO».
- **The client's message lists the works** («• Демонтаж плитки — 3 500 ₴») while there are ≤ 8; by section beyond.
  His name typed on the link sheet now signs the message at once.
- **«Надіслано текстом»** — the marker was written (V247) but shown nowhere; the object's list now says it
  (`EstimateSummary.textSentAt`, read-only on the entity).
- **A view-only object** (past the FREE objects) said nothing — a toast that vanished; now the object's own «Лише
  перегляд — Розблокувати» line shows on «Розкажи» before he speaks (and the estimate cap's line, as before).
- **Telling the same object again** ends the run left half-way, so the home card does not offer to «перевірити й
  надіслати» a price he has since remade (its draft stays on the object).
- Header over «Клієнту» = the object (it was a hint text); the link wraps inside the bubble; his own words become a
  capitalised line name; the question row stays on one line at 375 px; «Не розчув N речі» → «Ще N числа — і ціна
  готова»; the «Розкажи» screen opened from an object names it and asks only for the job.

Seen and left (for the owner): the home screen has no assistant entry of its own (it is one tap away, behind «Новий
об'єкт»); the e-mail wait screen does not show his words; a position his catalog lacks asks two numbers (how many,
then the price); kopecks in the client's message when a hint's area is fractional; «Ціну надіслано!» also after «Скопіювати».

## Not in 2b (said so, not hidden)

- «Скільки лишиться тобі» — needs a tax setting (open-questions).
- «Картинка» format; the client's heard name is not saved as a client (as in 2a).
- Rules are a fixed set in code (`SecondEyeService`) — no AI here; new rules only by a release.

## Tests

Backend: `SecondEyeIntegrationTest` (4: forgot rows from his catalog at his price; CHEAP vs the oblast median; FREE top-2
+ teaser, TEASED refused; accept-all), `AssistantExtractorTest` (areas from the sizes, a said number wins, a missing size
asks), `AssistantServiceTest` (+ the size rule: history → cheapest, a said size kept), `AssistantIntegrationTest`, the
IDOR matrix (+ to-check, hints/{hintId}, accept-all). PWA: `Assistant.test.tsx` (13).

## UI check

375 px: «Перевірка» PRO (4 cards, «Додати всі»), FREE (2 cards + the teaser line), «Так» → «✓ Додано в кошторис», the
total updates; «Ціна» with the «взяв типове» line. 1536 px: «Перевірка» FREE (one centred column, bar pinned).

## Owner's fixes, part 1 (2026-12-23, not committed)

- **One tile predicate** (`TileWork.laying` / `grout` / `washing`) for «Схоже, забув», the tile area and «Не
  сходиться»: a laying verb + a tile noun, minus preparation, repair, sorting, protective covering, siding, brick
  masonry, paving, primer / screed under tile, a «(плюс % до м.кв.)» surcharge, gypsum decorative tile. Every library
  name a tile word reaches is sorted by `TileWorkLibraryReportIntegrationTest` (build/tile-work-library.txt).
- **Grout present** when «Заповнення швів…» is there (a sealant is not grout).
- **The floor once**: one floor per room (its largest «підлога» line), rooms added; with no rooms, floors that
  disagree are asked, not summed. **Waterproofing** takes the wet rooms' floor (a room named bathroom / WC), not the
  whole flat's floor the sketch hands over.
- **His catalog's WORK rows only**; a row not in m² is asked (never a silent 1), debris stays 1 m³.
- **«Не сходиться»** per room (no rooms → the estimate's sums); grout and washing apart; several lines that do not add
  up → no hint (which one is wrong is not ours to guess).
- **FREE** — two of FORGOT + CHEAP together, every MISMATCH (see above).

Tests: `SecondEyeServiceTest` (+13 — the owner's cases: bath 20/20 + WC 8/8, preparing old tile, clinker + walls, 14 vs
41, filled joints, preparation not doubled, siding, waterproofing 4 not 12, the wet room's floor, WORK rows and the
non-m² row, FREE 2 + MISMATCH), each failing before the fix (11 of them shown red first).

**Item 0 (2026-12-23):** «кладк» in the exclusions matched inside «уКЛАДКа» — every «Укладка плитки…» was not laying.
Brick masonry is now matched only where a WORD starts with «кладк» (`TileWork.MASONRY`, `(?<!\p{L})кладк`).
`TileWorkTest` (Укладка плитки на підлогу / 600х600 → yes; Кладка цегли / Цегляна кладка під плитку → no) and
`SecondEyeServiceTest.mismatch_ukladkaIsTile_fourteenVersusFortyOne_isAHint` — both red before the fix.

## Owner's fixes, part 2 (2026-12-23, no migration, not committed)

- **Hints as the estimate is NOW (5).** `SecondEyeService.find` stored the hints once at «Далі — перевірити». Now
  `refresh` runs on every look at «Перевірка» (`AssistantService.view` on CHECK, and before «Додати всі»): a hint he
  decided (ACCEPTED / REJECTED) is never offered again; an undecided one that no longer holds is deleted; one that
  still holds is updated in place (same id, `ON CONFLICT … WHERE state IN ('SHOWN','TEASED')`); a new one is added.
  FREE's two count the FORGOT / CHEAP he already decided, so deciding never opens a teased hint.
- **«Так» on a line that changed (5).** A PRICE / QUANTITY action carries the line as the hint saw it
  (`Action.baseQuantity` / `basePrice`); a different line now, or a gone one → 409, nothing written; the PWA says
  «Рядок змінився — підказки оновлено» and reads the run again. **A price he raised is never lowered**: CHEAP only
  raises (409 when the line is already at / above the figure). **«Додати всі»** skips a hint whose line changed or is
  gone and adds the rest. TEASED stays closed on the server (`requireFeature`) — unchanged.
- **Double tap (7).** `decide` locks the hint row (`FOR UPDATE`) and writes the estimate AND the state in one
  transaction; a decided hint returns without writing. `answer` locks the session row and adds the line and rewrites
  `questions` in one transaction; a second identical answer finds the question gone. No model call is inside either.
  PWA «Ціна»: while one answer / quantity saves, every other button waits.
- **The way back (8).** `POST /api/assistant/sessions/{id}/back {step: PRICE|CHECK}` — only backwards, never from
  DONE; answers and decisions stay. PWA «Назад»: Клієнту → Перевірка → Ціна → the object; a passed step at the top
  («Ціна», «Перевірка») is a button to it; «Розкажи» is not (the words are already an estimate).
- **Sending (6).** The link goes with the text only while the tick is on (a link minted then unticked is not sent);
  `markShared` (→ SENT) only when the text with the link left — a PDF or a plain text stays DRAFT + `text_sent_at`;
  the client text is fetched afresh on every visit to «Клієнту» (`gcTime 0`, `refetchOnMount: 'always'`).
- **A reopened estimate (9).** `applyReopen` clears `sent_at` (entity) and `text_sent_at` + `client_viewed_at`
  (`EstimateRepository.clearClientMarks`, native — neither is written by the entity).
- **Small (10).** «Прибрати» clears `heard_text`; `AssistantCleanupJob` (daily 03:40 Kyiv) deletes a TELL run with no
  estimate untouched for 30 days and clears the words of any other run that old. CHEAP compares with the EXACT
  median; the figure is rounded only for showing and «Так» (to tens from 100 ₴, to the hryvnia below — a 25 ₴ median
  is 25, not 30) and a rounded figure that is not above his price offers nothing. «1 майстер / 3 майстри / 5
  майстрів». The home card on CHECK says «Лишилось вирішити підказки й надіслати» while a hint waits.

Tests: `AssistantReviewFixesIntegrationTest` (9: recomputed / raised price / changed line; decided stay decided +
«Додати всі» past a line gone between the look and the tap; FREE — a decided hint keeps its slot; an older hint
without its line never lowers a raised price; two answers and two «Так» at once; back; reopen; «Прибрати» + cleanup; the exact
median + «3 майстри»), `SecondEyeServiceTest.mastersWord_andTheShownFigure`, the IDOR matrix (+1 `…/back`), PWA
`AssistantReview.test.tsx` (7). Each fix was undone one at a time and its test went red (backend 11 mutations, PWA 7; three backend guards first
slipped through — guarded twice — and got their own tests).

## Deep review, block A (2026-12-23)

- **A5** — «Дешевше за ринок» says «у вас … в області зазвичай …» (the app speaks to the master as «ви»); the told
  run's attempt id comes from `newUuid()` — `crypto.randomUUID` is missing on Safari before 15.4 and the button
  threw there. Tests: `AssistantReviewFixesIntegrationTest`, `AssistantFixes.test.tsx` (no `crypto.randomUUID`).
