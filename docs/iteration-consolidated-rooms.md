# A consolidated estimate keeps its rooms (2026-12-07, V232, PWA 1.100.0)

**Status:** SHIPPED 2026-12-07 — backend `68c6003`, PWA `923c6f8` (1.100.0); live on prod (portal serves the
room grouping, readiness 200). Shipped ahead of the unshipped local work (photo markup, act photos,
receipt link — they renumber to V233–V235), from worktrees off `origin/master`. The owner tested it on a
separate local stack (backend 8081 on a copy DB `majstr_rooms`, PWA 5181) before the push.

**A master's request** (Telegram group «Кошториси з Majstr», 2026-12-06): «В мене 1 об'єкт, але три
приміщення. Щоб не скидати кошторис по одному приміщенні то зробити зведений. Чи можна зробити так???
коли зробив зведений щоб там показувалось теж по приміщеннях, вартість за кожне приміщення, і потім
загальна вартість по об'єкту, бо так вийшло що всі позиції перемішалися і замовник не баче вартість по
приміщеннях, і 15 чи 3 позиція не зрозуміло з якого приміщення». His object: «Кухня» 21 740 ₴ (13 lines),
«Коридор» 7 510 ₴ (8), «Ванна» 43 030 ₴ (22) → «Зведений кошторис» 72 280 ₴ (43), a DRAFT.

**Owner:** «робимо одразу повну нормальну версію» — each room shown as its own small estimate inside
the one document, not just «category = room name». Agreed rules for the editor: a line added under a
room goes into it, a line added by the general «＋» goes to «Інше» at the end; a line moves to another
room from its sheet.

## Why the lines mixed

Sections are categories. `copyForConsolidation` copied each line's category, so the kitchen's «Демонтаж»
and the bathroom's «Демонтаж» became one section (sections group by first appearance), and nothing on a
rollup line said which source it came from.

## What was built

- **V232 `estimate_items.room`** (`VARCHAR(255)`, nullable, self-check: no existing line gets one). NULL on
  every ordinary estimate — they render exactly as before, on every surface.
- **Consolidation** stamps each line with its source estimate's name (`ClientSafeName`: a markup copy
  «Кухня +20%» becomes the room «Кухня»); a rollup of rollups keeps the rooms it had. Duplicate (with or
  without markup) copies `room`.
- **Write doors** — `room` is **three-valued** where a line already exists, like `note`: absent = stays in
  its room (an older build or its offline queue must not empty rooms), blank = out of every room, text =
  that room. `EstimateItemRequest.room` (add / update), `EstimateItemFromCatalogRequest.room`,
  `AddCatalogItemsBatchRequest.Entry.room`, `EstimateItemsOrderRequest.Line.room`. Old record shapes kept
  as convenience constructors. Request contract snapshot updated (copied to the PWA).
- **Reads** — `EstimateItemResponse.room`, `PublicEstimateItemView.room` (client-safe), the signed snapshot
  line (`SignedSnapshot.SCHEMA` 2 → 3; a signed rollup re-renders its rooms from the snapshot).
- **PDF** (`EstimatePdfService.rooms`) — per room: heading, its РОБОТИ and МАТЕРІАЛИ tables (categories and
  «Разом по розділу» inside as before), «Разом по приміщенню «…»»; the room-less lines last under «Інше»;
  above the grand total each room's cost once more.
- **Portal** (`static/portal/index.html`, `toRooms`) — the same: a room band, its tables, «Разом по
  приміщенню»; fold memory per room; «Зведення» lists each room's sum under the estimate.
- **PWA board** (`estimateRooms.ts` `toRooms` / `placeRoom` / `moveToRoom`, `EstimateItemsBoard`) — a room
  heading with its total, the existing works/materials + category board inside (drag stays inside the
  room), «+ Додати позицію: Кухня» under each room (the add sheet's title names the room), «Разом по
  приміщенню»; numbering runs 1..N across rooms. The general dashed add button is hidden on a roomed
  estimate (the room buttons replace it), the «＋» stays and adds to «Інше».
- **Move to another room** — a compact «Приміщення» picker on top of the line's sheet («⋯»). It is one
  arrangement request (`PUT …/items/order` now carries every line's room), the line lands last in its new
  room. **Not by dragging:** each room's sections are their own drag area, so a drag cannot reach the next
  room — the owner agreed «drag between rooms», this is the deviation, reported.

## Not changed

- Acts, the economy, «За договором» — a rollup line's room is presentation only.
- «%» lines in a rollup stay frozen (V92); live percent inside a room is the rest of the open question.
- An existing rollup gets no rooms (its lines never recorded a source). The master re-consolidates: delete
  the old DRAFT, «+ Зведений», tick the rooms in the order wanted.

## Tests

- `ConsolidatedRoomsIntegrationTest` — consolidate (order, client-safe name), duplicate, update without room,
  add into a room, arrange without / with / blank room, portal view, PDF text, signed snapshot.
- PWA `estimateRooms.test.tsx` — grouping, `placeRoom`, `moveToRoom`, board headings/totals, room add,
  no add on a signed estimate.
- UI looked at: editor 375 / 1536 / 1920 (top, a room, bottom + FAB, open cell, «⋯» sheet with the picker,
  room add sheet); portal 375 / 1536 — fixed a wrapping «11 400,00 / грн» in the room total.

## Gotchas

- Merging the local work after this ships: its migrations V232–V234 become **V233–V235**, its
  `SignedSnapshot.SCHEMA` 3 (act photos) becomes **4**, and the local DB needs the history rows moved
  (see memory «local-flyway-renumbered-migration»).
- `PdfTextExtractor` in tests reads Latin reliably — room names in the IT are ASCII.
