# «Розмітка на фото», step 1 — dimensions, openings and points over an object photo (beta)

**Status:** shipped 2026-12-08 (backend `8862385`, PWA `d498aa2`). Migrations **V233**
and **V234** (the follow-ups below). PWA 1.101.0 (1.100.0 went to the rooms change, shipped first). Beta: off for everyone until the admin switches it on
per master.

**Access changed 2026-12-07 (owner):** open to every PRO/TEAM master by plan (`Feature.PHOTO_MARKUP`); the
admin's beta flag still opens it for anyone else (a FREE master). `PhotoMarkupAccess.allowed` is the one rule —
the write guard, the beta feedback and `/me`'s `betaPhotoMarkup` (which the PWA already reads) all ask it.

**Where it came from.** A master in the group already uses ImageMeter (Android): he photographs a wall
and draws the sizes on it, and wants that inside Majstr. ImageMeter is the quality bar; its interface,
graphics and brand are not copied. Our advantage is that the markup lives INSIDE the object, next to the
measurements, the estimate, the acts and the client's portal.

## Research (2026-12-03)

Read: imagemeter.com manual (basics, editor overview, snapping, rectangles, counters, Area-sum template,
FAQ, changelog), magicplan's photo markup help, Photo Measures (App Store, PCWorld). Bosch MeasureOn,
Leica DISTO Plan and the Play-store reviews only through search snippets (403 / unreadable pages).

What the others do, and what we took:
- **ImageMeter**: a bottom toolbar whose «add» half REPEATS the last tool; counters numbered per group
  with a count list on the image; Area-sum = wall outline + openings with a **Count** field instead of
  drawing each one; values typed by tapping the label, or filled by a Bluetooth laser; each value shows
  its source; snapping with a visible guide. → our sticky tool, per-type point numbers + legend counts,
  the opening's count, `source` on a dimension.
- **Photo Measures**: the magnifier sits in a CORNER, not under the finger; the camera original is kept.
  → our loupe in the corner away from the finger; the original is never touched.
- **Leica DISTO Plan**: users complain that typing a value is select → keyboard → type → «add». → our
  keypad opens itself after the second tap; «Наступний» saves and starts the next one.
- **magicplan**: a markup menu under the photo, markups go into the report PDF. → our PDF/portal use the
  composite.

What hurts on a small screen (reviews): arrows not landing where meant, a magnifier that fails, lost work
after a crash, users who expected the app to MEASURE from the photo (ImageMeter 3.2★ largely for that),
paywalls on the 5th measure, a missing crop. → we never call it «вимірювання» and never suggest a
calibration; the work survives in the outbox; no per-measure limits.

## UX specification (what was built)

- **Full-screen editor** `/projects/:projectId/photos/:photoId/markup` (lazy chunk). Top: ✕, «Розмітка»,
  «БЕТА», ↶ «Скасувати», «Готово» — always visible. One hint line says what the next tap does.
- **Four big buttons** (≥56 px, icon + word): «Розмір», «Проріз», «Точка», «Ще». At the bottom in portrait,
  on the RIGHT edge in a phone's landscape (`phone-land:` Tailwind screen — a raw orientation query,
  because a landscape phone is wider than `sm`).
- **Розмір** — two taps (start → end), never a drag. While the finger is down a **loupe** (×2.5 of the
  current zoom, with a cross) shows the spot in the top corner AWAY from the finger; the point lands where
  the finger lifts, so it can be nudged under the loupe. The second end **snaps** level/plumb within 6°.
  Then the keypad opens on its own: big digits, «,», ⌫, **см / м** (cm by default), «Наступний →» (saves
  and starts the next size at this one's END — a wall measured piece by piece) and «Готово».
  The first key after opening REPLACES a stored value (a calculator, not a text field).
- **The tool stays chosen**: three sizes in a row are three pairs of taps.
- **Editing**: a tap on a NUMBER opens its keypad; a tap anywhere else places with the current tool —
  only the number, not the whole line, so a new size can start right at the end of the last one.
  A selected element shows handles at its ends; dragging an end moves it (one undo step per drag).
- **Проріз** — two opposite corners, then «Ширина / Висота / Кількість» on the same keypad («×2» drawn).
- **Точка** — one tap each; a row of types (Розетка, Вимикач, Світло, Вода, Каналізація, Інше) with live
  counts; numbered per type; the type brings its colour (electrics yellow, water blue).
- **Ще** — Підпис (a text label), Колір (recolours the selected mark and is used for the next ones),
  Видалити позначене, Розміри в см/м, **Приховані роботи**, **Показати клієнту**, Написати відгук,
  Прибрати всю розмітку. Only short bottom panels — never a dialog over the photo.
- **Colours with a meaning**, named in an automatic legend: green — sizes, blue — cold water, red — hot
  water, yellow — electrics, black — other.
- **Readability**: every number on a dark plate with a coloured border, turned with its line but never
  upside down; lines on a contrasting halo; all sizes a share of the PHOTO (4.5 % of its short side), so a
  number reads the same zoomed, on a desktop and on the composite. A plate on the photo's edge is pulled
  inside the frame.
- **Legend and stamp live in a band UNDER the photo**, never over it (the first cut drew them in the
  corner and three sockets disappeared under them — caught on the 375 px check).
- **Two fingers** move and zoom (0.8×–10× of «fit»); a mouse wheel zooms on a desktop; one finger draws.
- **«Додати розміри?»**: straight after ONE photo is taken/added (beta, not «Чеки»), the toast carries
  «Додати розміри» into the editor. Ignored, it goes away.
- The photos tab: «📐 Розмітка» under each tile; a drawn-on tile shows its composite with «📐 Є розмітка» or
  «🔒 Приховані роботи»; the viewer shows the composite too. Not on a view-only object.

### «Приховані роботи»
A switch on the photo. On: the band under it gets a stamp — «Приховані роботи», «Додано dd.MM.yyyy» (the
photo's `created_at`; «Знято» until the review), «Обʼєкт: …», «Майстер: …». The photo starts PRIVATE; «Показати клієнту» (in «Ще»,
and the tile's usual switch) is the existing `PATCH …/photos/{id}` visibility.

**Where the client sees it** — the existing rules, unchanged: a photo linked to an estimate under that
estimate, an unlinked one in «Фото обʼєкта», both on the photos link. **Under an ACT** — since the
follow-ups: the photos the master put with the act («Фото до акта», below).

## Scenarios

1. **Tiler**: photographs the bathroom wall → «Додати розміри» → 245 «Наступний» 150 along the wall,
   «Проріз» on the door 90 × 210 → «Готово». The composite goes to the client under the estimate.
2. **Plumber / electrician before the wall is closed**: photographs the open chase → «Точка → Вода» on
   each outlet, «Ще → Колір → Гаряча вода» for the hot line's labels, «Приховані роботи» on → the stamp
   says when, where and who → «Показати клієнту». Offline in a basement: saved on the phone, sent later.
3. **Client**: opens the portal / photos link and sees the picture with the marks, the legend and the
   stamp — never the clean original, never an editor.

## Data model

- `users.beta_photo_markup` (V233) — the admin's switch; `/me` carries `betaPhotoMarkup`.
- `photo_markup` — one per photo (`photo_id` UNIQUE, FK cascade): `layer` (the app's JSON as text, ≤256 KB
  CHECK), `hidden_works`, `composite_key` (the rendered JPEG), `@Version`, timestamps.
- The layer (`markupModel.ts`, `v: 1`): `{v, w, h, unit, items[]}` in the photo's own pixels; items
  `dim {a, b, mm, source: manual|laser, color}`, `opening {a, b, widthMm, heightMm, count, color}`,
  `point {p, type, color}`, `label {p, text, color}`. Values in millimetres.
  Laid down for later, not built: `source = laser` for a Bluetooth meter; per-element values for
  «стіна мінус прорізи» → measurements; colours as trades for a «траса» with metres per colour.
- The server checks the outer shape only (`v` ≥ 1, `w`/`h` > 0, `items` array ≤ 300) — a newer app can add
  an element without a backend release; an older app refuses to SAVE over a newer layer (`isNewer`).
- `beta_feedback` (V233) — `{user, feature PHOTO_MARKUP (CHECK), text ≤ 2000}`.

## Backend

- `PhotoMarkupController` `/api/projects/{projectId}/photos/{photoId}/markup`: `GET` (204 = none),
  `PUT` multipart `layer` + `hiddenWorks` + `composite` (JPEG only), `DELETE` (idempotent),
  `GET …/composite` (owner stream, 10-min private cache; `markupUrl`/`compositeUrl` carry `?v=<version>`).
- `PhotoMarkupService`: writes need the beta (403 `BETA_NOT_ENABLED`) and a writable object; a bad layer or
  a non-JPEG composite is 400 `PHOTO_MARKUP_INVALID`. Storage outside the transaction; the old composite
  goes after the commit, the new one on any failure. Reads (his own markup, a shared composite) are NOT
  beta-gated: what was made in the beta keeps showing after it.
- **The client gets the composite**: `ProjectPhotoService.readSharedFile` → `clientKey(photo)` — one door
  for the portal, the single-estimate page, the economy page, the previews and the photos link. The PDF
  appendix (`EstimateService.pdfImageKeys`) takes the composite too.
- Blob hygiene: photo delete reads the composite key before the cascade; `ProjectService.blobKeysOf`
  collects `findCompositeKeysByProjectId` (the sixth key source).
- `ProjectPhotoResponse` gains `markupUrl` + `hiddenWorks` (one query per gallery, `findByPhotoIdIn`).
- Admin: `PATCH /api/admin/users/{id}/beta {photoMarkup}` + the card's checkbox «Бета «Розмітка на
  фото»»; `GET /api/admin/beta-feedback` → «💡 Від майстрів → 🧪 Бета» (newest 200, the author's name opens
  his card). Why not «⭐ Відгуки»: a review is stars for the whole app and may be published on majstr.pro;
  a beta note is a working note about one unfinished screen.
- `POST /api/beta-feedback {feature, text}` — only with the beta on.

## PWA

- `features/photos/markup/`: `markupModel.ts` (layer, parse, lengths, snapping), `markupScene.ts` (layer →
  draw ops, PURE; the same list draws the editor and the composite; hit test; `renderComposite`),
  `editorState.ts` (the reducer — every rule of a tap, tested without a canvas), `PhotoMarkupEditor.tsx`,
  `MarkupKeypad.tsx`, `PhotoMarkupPage.tsx` (route, loading, save), `offlineMarkup.ts`.
- **Offline**: a save goes over the wire, or into the outbox as ONE op per photo (`enqueueLatest`, entity
  `photoMarkup`) carrying the layer AND the composite's bytes — the composite is drawn on the device. A
  queued save wins over the server's copy when the editor reopens. The ORIGINAL photo is kept in the Cache
  API the first time it is opened online, so a later offline open works; a photo never opened online says
  «розмітити можна, щойно зʼявиться звʼязок». Taking a NEW photo offline is still not possible (O6).
- Compression: uploads are already ≤ 2048 px; the editor decodes at most 2560 px (`createImageBitmap`
  resize) and the composite is a JPEG at the photo's size (q 0.86) plus the band.
- PostHog (no personal data, no values or words): `markup_opened`, `markup_element_added {kind}`,
  `markup_hidden_works_on`, `markup_shown_to_client`, `markup_saved {elements, queued}`,
  `beta_feedback_sent`. The editor root is `ph-mask`.

## Tests

Backend: `PhotoMarkupIntegrationTest` (beta gate, save/read-back, the gallery knows it, the client gets
the composite only for a shared photo, replace drops the old file, remove, photo/object delete takes the
file, bad layer / PNG refused, the beta switched off keeps what was made, beta notes), the IDOR matrix
(4 routes × own/foreign), `ProjectPhotoServiceTest`, the request-contract snapshot.
PWA: `markupModel.test.ts` (lengths, snapping, numbering, parse/round-trip, scene geometry, the band,
plates inside the frame, hit test), `editorState.test.ts` (every tap rule), `offlineMarkup.test.ts` (online,
offline, coalescing, network drop, refusal, replay), `PhotosSection.test.tsx` (no beta → nothing; beta →
the door, the badge, «Додати розміри?»; view-only → nothing).
Hand-checked in Chromium at 375×812, 812×375 and 1536×864 against a local backend: the whole flow, the
saved composite, the tile.

## Follow-ups after the review (2026-12-04, V234)

The owner put five of step 1's own decisions to a second opinion; the answer was «keep 1 and 2, do 3–5».
All of it was then built («по максимуму все поправити»).

1. **Legend and stamp in a band UNDER the photo — kept.** What actually broke in print was not the size
   (on an A4 page the band's text comes out ~7–12 pt, narrow portrait photos included) but the WIDTH: with a
   legend beside it, the stamp's column is half the photo, and «Обʼєкт: …» / «Майстер: …» were cut with «…».
   Stamp lines now **wrap** onto as many rows as they need and the band grows (`footerRows`/`wrap` in
   `markupScene.ts`); only a legend line, or a single word wider than its column, is still fitted. The band is
   measured with the same canvas font it is drawn in (`canvasMeasure`) — the editor and the composite agree.
2. **«🧪 Бета» kept apart from the public reviews** — no change.
3. **«Фото до акта».** In the act editor, under «Чеки та рахунки»: a block with the act's photos and
   «Додати з фото обʼєкта» → a bottom sheet of the object's photos («Чеки» left out, they have their own block),
   **«Приховані роботи» first**, ticked by tap; «Готово · N фото» saves the list (what was on the act keeps its
   place, newly ticked ones go after it). Online only (`useOnlineGuard`). Offered with the photo-markup beta;
   an act that HAS photos shows them to everyone. Locked on a signed act or a view-only object.
   - Backend: `work_act_photo` (V234; act × photo, ordered, both FKs cascade). `PUT /api/acts/{id}/photos
     {photoIds}` replaces the list (≤30, each a photo of the act's object, else 404) behind `requireNotSigned`
     and the writable-object guard, and `touch`es the act — the photos are part of what the client signs, so a
     client reading the act while they change is asked to read it again (B-61). `GET …/photos`,
     `GET …/photos/{photoId}/file` (owner).
   - **`ActPhotos` is the one read** for every door: a SIGNED act reads its snapshot's copies, any other act
     its live links, each as the client is shown it (`clientKey` — the composite when drawn on).
   - The client: the act page (`?a=`) shows «Фото до акта» above the signature (🔒 «Приховані роботи» captions),
     `PublicActView.photos` + `GET /api/public/acts/{token}/photos/{photoId}/file` (only a photo of THIS act,
     SENT/SIGNED only). The PDF gets «ДОДАТОК: ФОТО ДО АКТА» after the signatures — not behind the receipt-photo
     toggle, because each was picked for the client.
   - **The signature keeps its own copy** (`SignedDocumentService.copyPhoto`, fail-soft like the logo):
     `signed-photos/…` + `SignedSnapshot.ActPhoto{photoId, caption, hiddenWorks, storageKey, sha256}`.
     Redrawing the markup or deleting the photo afterwards changes nothing that was signed (tested). `photos`
     is written only when non-empty, so every older snapshot keeps its canonical text; SCHEMA 3 → 4 (3 went to the rooms change, V232, shipped first). A whole
     object delete finds the copies inside the snapshot JSON (`findStorageKeysByProjectId`).
4. **A new photo offline (O6, the photo half).** The Фото tab no longer says «потрібен інтернет»: a photo
   taken with no signal (or when the upload drops) is kept on the phone as a `projectPhoto` outbox CREATE with
   its downscaled bytes, under an id the PHONE chose — the backend now keeps `X-Entity-Uuid` as the photo's id
   (`ProjectPhotoService.upload(…, requestedId)`; a replay answers with the landed photo, the same id on another
   object is 404). It shows in its folder as «⏳ Чекає звʼязку» (counted in the folder and against the cap),
   can be deleted (drops the op and any markup waiting on it), and — with the beta — **drawn on at once**: the
   editor reads its bytes from the queue, and the markup op (same entityId, later seq) waits behind the photo
   even online, because the outbox replays one entity's ops in order. «Показати клієнту» waits until it lands
   («Фото ще на телефоні…»). One toast: «Фото збережено на телефоні — надішлеться саме…» (+ «Додати розміри»).
5. **Public photo cache.** The client's photo doors stay cached 10 min, but their URLs now change with the
   markup: `PublicEstimateView.SharedPhoto.v` / `PublicPhotosView.Item.v` = the markup's `updated_at` (epoch
   ms), appended as `?v=` by the portal and the photos page (`ProjectPhotoService.markupStamps`, one query per
   page). A corrected figure reaches the client at once.

Tests: `WorkActPhotoIntegrationTest` (order + de-dup, the composite on the client's page and file door, a photo
not with the act refused, the PDF grows, another object's photo refused, the signature's copy survives a
redraw AND a delete, signed = 409, the copy is in `blobKeysOf`), `PhotoMarkupIntegrationTest` (+ the stamp
moves with every save; an offline photo lands under the phone's id, a replay adds nothing, its markup follows,
another object's id is 404), `SignedSnapshotTest` (no `photos` key without photos; round trip with them), IDOR
matrix (+3 direct, +2 two-hop incl. A's photo in the body of B's PUT), request-contract snapshot. PWA:
`ActPhotosSection.test.tsx`, `offlinePhotos.test.ts` (online/offline/drop/refusal, markup behind its photo
even online, waits while the photo cannot get through, delete takes the markup), `PhotosSection.test.tsx`
(+ kept-on-phone toast with «Додати розміри», the queued tile), `markupModel.test.ts` (+ the stamp wraps).

## Code review of the beta (2026-12-04)

A second review of the whole beta, each point checked against the code before acting:

- **A queued save could overwrite a newer one, or bring back a removed drawing** — an ONLINE save or
  removal never looked at the queue. Now `outbox.replaceQueued` (whatever is queued for the photo goes,
  in-flight ops excepted) runs on every markup write: an online save/removal drops what was queued, an
  offline one REPLACES it. A removal is its own op (`type: 'delete'` → `DELETE …/markup`), so «Прибрати
  всю розмітку» and «Готово» on an emptied drawing work offline too and no longer leave an empty markup
  behind (the tile used to keep «📐 Є розмітка»). A queued removal opens the editor clean.
- **Android «Назад» / a swipe / a closed tab dropped unsaved work** — the ✕ asked, nothing else did. The
  page now uses `useLeaveGuard` (same dialog), and the drawing is kept on the phone as a DRAFT on every
  change (`localStorage`, per photo; restored with «Відновили розмітку…», cleared on save or discard) — a
  phone call that makes Android close the app no longer costs the work.
- **Originals of clients' rooms stayed on the phone after a logout, unbounded** — the Cache API copy
  (`MARKUP_PHOTO_CACHE`) now goes with `clearPersistedCache` (logout, a dead session, a new login) and is
  trimmed to the newest 50 (`trimCache`).
- **«Знято dd.MM.yyyy» claimed a shooting date it does not know** — it is the upload's date (an upload is
  re-encoded; the camera date is not kept). The line now says **«Додано»**. Reading the camera date before
  the downscale and sending it is a separate change, not made.
- **The master's login email could land on the client's picture** (no name) — the stamp's master line is
  the name, else the company, else left out.
- **A beta switched off left a queued save retrying eight times** — `BETA_NOT_ENABLED` is now a refusal
  (blocked at once, in the sync sheet).
- **Two first saves of one photo at once → 500** — the write retries once on a unique / version conflict
  (`PhotoMarkupService.writeOnce`); `twoFirstSavesAtOnce_bothLand_onOneRow`.
- **A handle touched without moving added an undo step that did nothing** — `undo`/`canUndo` skip steps
  identical to the current layer.
- PWA `.gitignore` gains `.claude/settings.local.json` (it was ignored only by a machine-wide rule).
- **Not done: removing a markup without the beta.** Without the beta the PWA has no door to a markup at
  all, so relaxing the server alone would change nothing; the admin can switch the beta back on.

## Owner's test round (2026-12-07)

- **Marks too big on a plan.** Every mark was 4.5 % of the photo's short side — right on a wall, far too
  big on a scanned plan where the drawing is a small part of the sheet. The layer now carries an optional
  `size` (`s`/`m`/`l` = 0.4 / 0.65 / 1 × `baseSize`, `markSize`), chosen in «⋯» → «Позначки: Дрібні /
  Середні / Великі», undoable. New layers and layers saved before the choice read as `m`; the band under
  the photo keeps `baseSize`. A stored composite changes only when the master saves again. No
  `MARKUP_VERSION` bump: the server checks the outer shape only, an older app reads it as before.
- **No markup on receipts.** A till slip has nothing to measure: no «Розмітка» on a `RECEIPT` photo or in
  the «Чеки» folder (UI only; the server does not refuse it, an existing markup still shows).
- **Access** — PRO/TEAM by plan, the admin flag for anyone else (`PhotoMarkupAccess`).

### «Траса» — routes with metres per trade (2026-12-07, PWA only)

The owner: an electrician draws where the cables run, a plumber the pipes to the manifold — that has to
count. Step 1 of three (2 = «В кошторис з фото»: points and routes become estimate lines; 3 = dimensions
→ room measurements).

- **Item `route`** (`RouteItem`: `pts` 2..60, `mm`, `source`, `color`). `MARKUP_VERSION` = 2: an older app
  would drop routes on save, so it refuses to save over a v2 layer; a v1 layer is read as v2.
- **Drawing:** tool «Траса» (5th button). Each tap a corner (snapped level/plumb like a dimension), a tap
  on a point lands ON it (a cable runs to the socket), the last corner tapped again or «✓ Завершити» ends
  it, «↶» takes back one corner. A row of trade chips (Електрика / Холодна вода / Гаряча вода / Інше);
  default yellow. The selected route's corners drag.
- **Length:** his own figure, else ESTIMATED from the photo's scale — `mmPerPx` = the median of typed
  dimensions' mm/px (≥ 20 px each); shown «≈ 7,4 м», never silently stored as typed. No typed dimension
  → the length panel opens at once («Поставте на фото хоч один розмір…»). Honest limit: square-on wall
  or a plan is close, a room shot at an angle is not — hence «≈» and the override.
- **Legend:** «Електрика — ≈ 18,6 м» (`routeTotals`, the one sum step 2 will read; «+ ?» when a route
  has no length).
- **Electronic tape, laid in:** `source: 'manual' | 'laser'` on dimensions and routes; `setDim` /
  `setRoute` take `source`, so a Bluetooth meter's reading enters through the same action as the keypad,
  into the element whose panel is open. Nothing Bluetooth is built.
- Tests: `markupRoute.test.ts` (scale, length, totals, legend, plate, hit, drawing, snap to a point,
  undo, panel, colour, corner drag, laser source, version).

**Route types (same day).** A colour says whose work, a type says what runs there — each its own estimate
line: `ROUTE_TYPES` sockets / lighting / power / cold / hot / drain / heating / other, each with its colour
(`ROUTE_TYPE_COLOR`; two colours added: `orange` Опалення, `gray` Каналізація — a drain POINT is now gray
too). The chips above the bar pick the type (its colour follows; a hand-picked colour is reset); the
route's length panel retypes it. The legend names routes by TYPE with metres («Кабель розеток — ≈ 18,6 м»);
a colour only routes use is not listed again. A route without a type is read by its colour. No
cross-section / diameter per route on purpose (the type nearly always decides it).

### «В кошторис з фото» — step 2 (2026-12-07, PWA only)

«⋯» → «📋 В кошторис з фото» opens a sheet (`PhotoToEstimateSheet`, logic in `toEstimate.ts`):
- **What the photo counts** (`photoQuantities`): points per type in pieces, routes per type in metres
  (0,1 m; «≈ з фото — перевірте» when estimated; «ще N траси без довжини» → row at 0, unticked).
- **Which estimate:** the object's DRAFT/SENT estimates (never SIGNED/REJECTED), newest first, a select when
  several. None → «Створіть кошторис» + a link to the object (no create from here: the FREE estimate cap
  lives on the object screen).
- **Which position** — always HIS catalog (his price): the one he chose for this kind last time on this
  phone (localStorage `majstr.markupToEstimate.v1`, a convenience — lost = he picks again), else the ONE
  best match by name stems + unit (pieces for a point, м/м.п. for a route; WORK over MATERIAL; a tie or
  nothing → no suggestion, «Обрати позицію з каталогу»). A by-name match says «Підібрано за назвою —
  перевірте». Quantity is an editable field.
- **Adding:** `useAddItemsFromCatalogBatch` — the same batch as the catalog picker, so it works offline
  and lands like any line (no room). No backend change.
- Not done: materials (the calculator answers «скільки купити»), штроба metres (offer from electric routes
  later). (Room measurements came as step 3; creating an estimate from the sheet came with the phone UX pass
  below.)
- Tests: `toEstimate.test.ts`, `PhotoToEstimateSheet.test.tsx`.

### «В обміри» — step 3 (2026-12-07, PWA only)

«⋯» → «📐 В обміри» (and «Що далі?», below) → `PhotoToMeasurementsSheet`, logic in `toMeasurements.ts`. The
typed sizes become ONE `SURFACE` element of the object's measurements — the tile layout's exact shape
(`unit: 'MM'`, `rect`/`d` `{a, b}`, openings `{w, h, n}`), through `useMeasurementActions` (offline-safe).
- He says what the photo is: **Стіна** (width = horizontal dimensions SUMMED — a wall measured piece by
  piece; height = the longest vertical; openings with both sides, each untickable) or **Підлога / план**
  (longest horizontal × longest vertical, no openings). `guessKind` only pre-selects (an opening or a
  single height → wall; ≥ 2 lengths each way → plan). Only typed / tape figures, never a route's «≈».
- Both figures editable (in the layer's unit); a missing direction says «впишіть його тут».
- Room: an existing one (the last by default) or «＋ Нове приміщення» (unnamed = «Приміщення»).
- Area preview = the app's `computeMeasurementResult` (tested equal). Gated like the tile layout:
  `TEMP_FREE_GETS_MEASUREMENTS_AND_ECONOMY || plan !== FREE`.
- Tests: `toMeasurements.test.ts`, `PhotoToMeasurementsSheet.test.tsx`.

### Phone UX pass (owner: «по максимуму просто і зручно», 2026-12-07)

Walked end to end at 390 px (and 1536) on a local test master — draw → «Готово» → estimate → measurements
→ the estimate and «Заміри» tab. What changed from it:
- **«Що далі?» after «Готово»** (`MarkupNextSheet`): the two steps with WHAT each takes («Розеток: 2 ·
  Кабель розеток ≈ 4,2 м», «Стіна 2,45 × 2,7 м»), ticked when done, «Повернутись до фото». Shown only
  when the photo has something countable / a typed dimension. Before it the steps sat only in «⋯».
- **No open estimate is no dead end:** «Створити кошторис і додати N рядків» (same caps as the object
  screen: view-only object / FREE estimate cap say so instead). Toasts carry «Відкрити кошторис» /
  «Відкрити обміри».
- **Position matching on the real library:** a drawn mark is a BUILD — names with демонтаж / пошук /
  вимірювання / ремонт never match, nor an «автоматичний» switch nor a weak-current cable (ТВ, вита пара,
  відеонагляд) for a power route. No ONE winner → «Можливо, одна з цих» — the closest three, one tap
  (`candidates`, plainest name first), then «Інша позиція з каталогу». Never pre-ticked.
- **«Траса» starts on his kind** (`routePrefs`): the last one drawn on this phone, else PLUMBING-only →
  «Холодна», otherwise «Розетки».
- **Readability:** «Середні» marks were ~8 px on a full-width phone photo — scale now s 0,45 / m 0,8 /
  l 1. A route's plate is level (a turned one on a riser was unreadable). Lighting routes are dashed so
  they read apart from socket routes on the photo itself.
- Inputs 16 px (no iOS zoom), select-on-focus; a new room needs no name before «Зберегти».
- Seen, not changed: the «Заміри» tab labels its total «площа підлог» even for walls (pre-existing; the
  tile layout's walls do the same).

## Not done (on purpose)

Bluetooth meters; sizes computed from the photo (calibration / perspective — a route's «≈» is only the
typed dimensions' scale); fittings on a «Траса» and materials from it; plan limits; a free-hand pen; crop/rotate; blur. Offline for the OTHER
photo paths (an estimate's receipt import, «Чеки обʼєкта») — the blob outbox exists now, they are not on it.
Choosing act photos offline.

## Risks

- A 2560 px canvas redrawn on every move: fine on the test machine; on a weak Android the first thing to
  cut is the device pixel ratio (capped at 2.5 now).
- ~~The client's browser may keep the OLD composite up to 10 minutes~~ — fixed by the follow-ups (`?v=`).
- A queued photo lives in IndexedDB until it lands (a few hundred KB each after downscaling); a master who
  takes dozens offline holds them on the phone until the next signal.
- iOS Safari: `createImageBitmap(…, {imageOrientation})` and the Cache API are supported in current
  versions; the beta testers are Android first.
- The loupe is drawn by the same scene code; a very large layer makes it the costliest frame.

## Owner's prod round (2026-12-08, PWA `d41f3b3`)

- **«Готово» asked «Що далі?» every time, even after both steps were done** — the done ticks lived only in
  the open editor. Now `markupTaken.ts` remembers on the phone, per photo, a signature of what was TAKEN
  (`photoQuantities` for the estimate; the surface read both ways for measurements). The same counts /
  sizes ask nothing — «Готово» goes back to the photos; a photo changed since asks only the changed step and
  says «З цього фото вже додавали — додасться все ще раз» (a second take adds everything, not the delta).
  Lost storage just asks once more. Marked from both doors («Що далі?» and «⋯»).
- **A done step is green** (`success` tokens), «Вже додано ✓ Тапніть, щоб додати ще раз».
- **The proposals vanished once he tried his own position** — the candidate list rendered only while the
  row had no position. It now stays («Запропоновані:»), the picked one marked ✓ / `aria-pressed`; his own
  pick from the catalog sits above it.
- Not done: a badge on the photo tile in «Фото» saying what was taken; a «Надіслано» estimate takes lines
  (the client sees them); with every estimate signed the sheet creates a plain DRAFT, not an ADDENDUM.

### Same day, second batch (PWA `d8a5684`)

- **A wrong line could not be fixed** — a line was picked only by its number plate; a tap on the line
  itself drew a new one. Now a tap anywhere ALONG a dimension / opening / route picks it
  (`onSegmentInterior`, ends excluded so a chained size still starts at an end). The element's panel
  carries «🗑 Видалити» (before: only «Ще → Видалити позначене»); a picked point gets a «Видалити / Готово»
  row; «↶ Скасувати» is labelled on every width (title and «Бета» hide under 400 px instead).
- **Which estimate:** drafts first, each option «Назва · статус»; a SENT one says the client sees new lines;
  with every estimate signed the sheet says a new one is made for the extra works (a plain DRAFT the client
  signs on its own — no ADDENDUM).
- **The photo tile** shows «✅ У кошторисі» / «✅ В обмірах» from `markupTaken` (this phone only).

## One-finger gestures (2026-12-09, PWA 1.102.1)

Owner: «не можна на екрані затиснути точку чи лінію і перенести її, воно просто нову точку ставить, так само
не дає протягнути фото — якщо його збільшити і хочеш просвайпати в сторони, то… ставить точку або лінію».
Before: a drag worked only on the SELECTED item's handle; every other one-finger press ended as a tap (or,
moved, as a placement at the release point); only two fingers moved the photo.

- `PhotoMarkupEditor` decides a one-finger press by what happens next (`press` gesture): it stayed within
  `SLOP_PX` (8) → a tap, as before (place / select / open the number); it moved and started on a handle →
  drag it (`grabTest`: a point, a label, a dimension/opening end, a route corner — selected or not; a tool
  halfway grabs nothing); it moved off any handle quickly → **pan** the photo (never draws); it was held
  `HOLD_MS` (300) still first → the old precise placement under the loupe.
- `dragStart` with an `id` selects the grabbed item and puts a panel away; still ONE undo step per drag.
- Tests: `markupScene.test.ts` (`grabTest`), `editorState.test.ts` (grab-select-undo). Looked at with real
  touch events (CDP) at 375 px: an unselected end and point dragged, a pinch zoomed, a swipe on the zoomed
  photo moved it and placed nothing, a tap still starts a dimension.
- Seen, not changed: selecting an item shows the «Позначено…» bar, which shortens the canvas, and an
  un-zoomed photo re-fits (moves ~30 px).

## No jump on select, a compact keypad, the nearest item (2026-12-09, PWA 1.102.1)

Owner: «оцей зсув певно не ок… коли треба ввести розмір, то вискакує панель знизу практично на весь екран,
перекриваючи фото» — and to look at ImageMeter. Its manual (imagemeter.com/manual, dirk-farin.net manual)
says the value is typed on a numeric keypad opened from the «?» on the line, and that snapping is the
precision aid; it does not describe the keypad's size, so the layout below is ours.

- **Overlay, not a shorter canvas:** the selected-item bar, the point / route chip rows and every panel lie
  OVER the bottom of the photo (`overlayRef`, absolute) — the canvas never changes size, so nothing re-fits.
- **keepVisible:** when a panel opens for an item that would sit under it, the view moves up just enough to
  show it above the panel; when the panel closes it moves back, unless the master moved the photo meanwhile.
- **Compact keypad:** `MarkupKeypad` is 3 rows of 4 (1 2 3 ⌫ / 4 5 6 , / 7 8 9 0), 48 px keys, with an
  `aside` fifth column for the panel's actions («Наступний →» / «Готово», a route's «З фото» / «Готово»);
  the opening's unit switch moved into the field row. The dimension panel went from ~420 to ~280 css px.
- **Nearest wins:** `hitTest` now picks the NEAREST body under the finger (distance over its own reach),
  not the topmost — at full view a tap on a socket picked the dimension drawn later below it.
- Looked at at 375 px with touch events: a picked point leaves the photo where it was; the bottom
  dimension's keypad opens and the line sits above it; `markupScene.test.ts` +1 (nearest wins).

## Redesign: armed-for-one tools, a drawn stroke, a crosshair (2026-12-09, PWA 1.104.0)

Owner: «я прям капець не можу нічого розмітити, щось тикаю пальцями, воно мені ставить якісь точки
незрозумілі, я їх потім не можу потягнути» — then «досліди, як це робиться в різних застосунках… робимо
зразу всі 5 пунктів». Research (ImageMeter, Photo Measures, magicplan, Leica DISTO Plan, Procore, Autodesk,
iOS Markup, Google/Apple measure, the Shift loupe study): `C:\Work\MajstrDocs\Розмітка — дослідження UX
інших застосунків.md`. How-to video recorded from the app: `C:\Work\MajstrDocs\Розмітка на фото — як працює.mp4`.

1. **A tool is armed for ONE element** (`EditorState.armed`). The editor opens in VIEW: a tap picks an element
   (its number opens its panel) or lets it go — it never places. A dimension / opening disarms after it is
   drawn (its keypad open); «Наступний» re-arms. A big «＋ <last tool>» re-arms in VIEW (ImageMeter's «Add»).
   Tapping the armed tool's button puts it down (`disarm`).
2. **A size is ONE stroke**: press = first end, drag = dashed line, release = second end → keypad. A tap
   without moving still works as tap → tap. One finger on the photo otherwise pans; the 300 ms hold mode is gone.
3. **The loupe sits ABOVE the finger** (~64 px over it; near the top edge, to the side away from the finger),
   shown while drawing, while dragging an end and while moving a pending start — never while panning.
4. **Only the SELECTED element's ends move**, with screen-size rings (`HANDLE_PX` 22, grab radius +8 px),
   whatever the zoom. A moved end **snaps** to the nearest end / corner / point of another element within a
   finger (`nearestEnd`) with a 12 ms vibration when it catches; a dimension still snaps level/plumb.
5. **Points, route corners and labels go at a CROSSHAIR** in the middle of the visible photo, by a button
   («＋ Поставити: Розетка», «＋ Початок траси / Поворот», «＋ Підпис тут»); the finger moves the photo under
   it. These tools stay armed (no tap can place) until «Готово»; a route ends with «✓ Завершити».
- Reducer: `placeAt`, `routeAdd`, `disarm`; `tap` places only with a size/opening armed. Tests rewritten for
  the new model (`editorState.test.ts`, `markupRoute.test.ts`). Looked at at 375 px with touch events.
- Also fixed: 1.103.0 shipped two `economy.overpaid` keys — the economy showed «Переплата: {{amount}}» as
  the overpayment label. The new one is `economy.overpaidLine`; `src/locales/duplicateKeys.test.ts` fails on
  any key written twice in one object (proved against the 1.103.0 file).

## The crosshair is dragged, «Рівно», guides (PWA 1.106.0, 2026-12-12)

The owner tried it on a phone and wanted to move the crosshair, not the photo. What was built (PWA only,
no backend):

1. **A press on the crosshair drags it.** The grab radius is 30 css px, and a faint ring marks the spot.
   A press anywhere else still moves the photo. «＋» places as before. The crosshair stays where it was
   let go, kept inside the visible photo. While it is dragged, the loupe shows what is under it, above
   the finger.
2. **Edge scroll.** If the crosshair is dragged to within 44 px of an edge, the photo scrolls under it,
   up to 14 px a frame. It stops where the photo ends, so a long route never needs a let-go.
3. **The leg in metres, live.** The dashed leg from the last corner carries «≈ N м» when the photo has
   a scale (a typed size). An orange dot marks where «＋» will actually land, which is not always under
   the crosshair (see 4 and 5).
4. **«Рівно»** (a chip beside the route types) makes every leg strictly horizontal or vertical, along its
   longer side, as AutoCAD's ortho does. It is off until the master turns it on, and is kept on the phone
   (`routePrefs`). Without it, the old 6° soft levelling stays.
5. **Guides.** The spot lines up with any element already placed (points, route corners, the ends of
   sizes and openings, labels) within a third of a finger, per axis, with a dashed guide drawn from that
   element. So two sockets end at one height even on a slightly crooked photo. Guides apply to points,
   labels and route corners.
6. **Mouse.** The crosshair follows the pointer and a click places.

`markupAim.ts` (`aim`) is ONE function for both the preview and the reducer (`placeAt`, `routeAdd`), so
what the screen shows is where the element lands. Tests: `markupAim.test.ts`. Looked at in Chromium on a
throwaway page: 375 px with touch events (crosshair drag, loupe, leg length, «Рівно», a point's guide,
the photo pans with the crosshair kept, no horizontal scroll), and 1536 px with a mouse. It has not been
tried on a real phone. The ⊾ glyph first put on the chip rendered as «ь» and was dropped.

Left out: a grid over the photo. It is in open-questions («Photo markup: a grid over the photo»): a screen
grid is only true on a photo taken square to the wall.

## «Еталон стіни»: a photo taken at an angle (PWA 1.107.0, 2026-12-12)

The owner asked for it after the grid discussion. It is ImageMeter's Perspective Reference
(imagemeter.com/manual/measuring/perspective-reference), and is PWA-only, because the server checks only
the layer's outer shape.

- **The element** `plane` (`PlaneItem`) holds four corners and a real width × height. It is reached
  from «Ще» → «Еталон стіни». Corners go at the crosshair («＋ Кут N з 4»), in any order: `orderCorners`
  puts them round from the top-left, so the width is the top side. The fourth corner places it and opens
  «Розмір еталона» (width / height, the opening's keypad). «↶», «Скасувати початок» and «Готово» work as
  they do for a route, because the corners under way live in the same `route` field.
- **Measuring.** `planeFrame` is a homography of the unit square onto the corners (Heckbert's
  closed form), inverted to read photo → millimetres on the wall. A route whose every corner lies on a
  reference (within 10 % of its size past an edge) is measured on it, `≈` as before. Otherwise the
  photo's scale applies, as it always did. `routeLength(it, scale, planes = [])`: a layer with no
  reference is measured exactly as before.
- **«Рівно» on a wall** keeps the leg level or plumb ON THE WALL, which slants on the photo. It
  follows the wall the leg starts on, so an end overshooting the edge by a finger still runs level.
- **Grid.** It is drawn on the reference while the reference is picked, or while «Рівно» lays a route
  on it, at a round-centimetre step with about ten lines across. It appears in the editor only, never
  in the client's picture. This is the perspective-correct grid from the open question.
- **On the client's picture** the reference shows as a thin dashed outline with «400 × 250» on its top
  side: «?» until typed, «⚠» when the corners cannot be a rectangle (nothing is measured on it then).
  It is picked by its side or its plate, never by its inside, so routes and points on the wall stay
  pickable.
- **Compatibility.** `MARKUP_VERSION` = 3, but a layer is STORED as 3 only when it holds a reference
  (`storedVersion`, applied at save). A phone still on 1.106 keeps editing every other photo, and opens
  a photo with a reference read-only (`isNewer`), so it never drops the reference on save.

Tests: `markupPlane.test.ts`, which covers the corners mapping both ways, a far side as long as a near
one, any tap order, a route on and off the wall, the legend, «Рівно» on the wall incl. an overshoot,
placing, undo, dragging, picking, the plate texts, and the stored version and round trip. It was checked
in Chromium on a throwaway page: at 375 px with touch (corners through the crosshair, keypad, «Рівно»
level on a slanting wall with its grid, «≈ 4,3 м» on a 4 m wall with no typed size, the legend) and at
1536 px with a mouse. The browser check found two things, both fixed: the in-progress outline drew as a
cross for corners tapped across, and a leg overshooting the edge lost «Рівно» (the margin went from 4 %
to 10 %, and the wall is now the one the leg starts on). Not tried on a real phone.

Openings and «В обміри» from the reference: see the next section.

## Openings and «В обміри» from the reference (PWA 1.107.1, 2026-12-12)

- **An opening drawn on a reference** gets a button in its keypad: «З фото (еталон): ≈ 54 × 218 см —
  взяти». It is measured on the wall by `openingOnPlane`: the mean of the top and bottom edges × the mean
  of the sides, to 10 mm, with all four corners on one reference. The button FILLS width and height and
  moves on to the count. Nothing is put in silently, so the rule that a figure read off the photo never
  becomes a measurement unless he takes it holds. On a slanted wall the screen rectangle round a door is
  a little larger than the door, which is why it says «≈» and stays editable.
- **«В обміри»**: a wall with no typed size in a direction takes the BIGGEST reference's width / height
  (`biggestPlane`). It is shown in the sheet and stays his to change. A typed size still wins, and a
  photo with no reference reads exactly as before. A reference says «стіна» in `guessKind`.
- Tests in `markupPlane.test.ts`: the square-on and angled door, nothing offered off a reference or on
  one with no size, and «В обміри» with and without a typed width. Looked at in Chromium at 375 px: the
  button, filled fields, no horizontal scroll.


## The «＋» button after a reference read «markup.toolNames.plane» (PWA 1.108.2, 2026-12-13)

- After a reference is placed, VIEW's repeat button («＋ Розмір», ImageMeter's «Add») names the last tool
  through `markup.toolNames.<tool>`. 1.107.0 added the tool and never added its name, so the master saw
  the raw key (owner's screenshot). Both bundles now say «Еталон стіни» / «Wall reference», the same as «Ще».
- The static key scan in `i18nKeys.test.ts` cannot see a key built at runtime, so `editorState.test.ts`
  now holds a `Record<Tool, true>`. Adding a tool without its line fails `typecheck:tests`, and a tool
  with no name in either bundle fails the test. Checked red without the fix.
