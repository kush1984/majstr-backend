# Open questions & deferred decisions

A living log of things we **noticed** but **chose not to do yet**. The
goal is that nothing important quietly disappears between iterations:
before each new step we skim this file and ask whether any item is in
scope for the work about to start.

Per-item shape:

```
### Short title
- **Status:** OPEN | IN_PROGRESS | DEFERRED | RESOLVED
- **Since:** step N (or date)
- **Context:** why this is a question
- **Notes / options:** thinking, links, paths considered
- **Resolution:** filled when closed
```

When you take an item, change its status to `IN_PROGRESS` and link the
commit / PR that resolves it. When you close it, set `RESOLVED` with a
one-line summary — keep the item in the file as a record.

---

## Топ-10 зараз (2026-12-25)

What matters most now, in order — a pointer list; each line names its item below (search the title). Re-ranked
by the owner at each step; everything not here stays where it is.

1. ~~**The client portal's table is too narrow on a phone**~~ — RESOLVED 2026-12-25 (two-storey lines).
2. **«Увійти через Telegram» — real phones before switching it on** — live since 22.12 and working again after the
   gzip fix (24.12); the phone table (in-app browsers, installed PWA) is still empty.
3. **The FREE cap counts every object ever made — після мітапу** — a newcomer's test object costs one of two free
   objects for good.
4. **Exact FREE limit numbers + monetization model** — the numbers PRO+ and the landing lean on.
5. **Privacy policy: lawyer review + law №8153 readiness** — «Помічник», Telegram and Meta are in the policy now.
6. **PDF on a real iPhone, and the P2 list — після мітапу** — the PDF is what a master sends most.
7. **«Майстер уже отримав сповіщення» is a promise push may not keep** — the client is told something we cannot
   guarantee.
8. **An act still turns SENT when its share sheet opens — після мітапу** — a status the master did not cause.
9. **Auto-renewals reach Google Ads as no conversion** — paid traffic is judged without them.
10. **Does `ClientIp` see the real client address on Railway?** — every per-IP limit (login, portal) rests on it.

---

## Architecture & operations

### PDF bombs the import doors still do not measure (signed-in masters only)
- **Status:** OPEN — known remainder of deep review B7 (2026-12-23)
- **Since:** 2026-12-23
- **Context:** `SafePdf` counts what a page draws (content, Form XObjects, annotation appearances) before the master's
  imports parse it. At `-Xmx768m` a ~1 MB PDF still kills the heap when its 1.1 GB sits in a font program
  (`FontFile2`), a `ToUnicode` map, or an object stream (`ObjStm` — inflated inside `Loader.loadPDF`, before any
  measuring); a huge image inside a page may too. Client receipts are not affected: they are never opened by us.
- **Notes / options:** load with a bounded stream cache (`MemoryUsageSetting` main-memory-only with a ceiling) so any
  inflation past it fails as an IOException; or parse imports in a separate process with its own small heap.

### CSP is still report-only: the Google tags are refused, not only Cloudflare
- **Status:** RESOLVED — enforced 2026-12-23 (PWA 1.116.7; the Meta Pixel 1.116.8, WebAssembly 1.116.10)
- **Resolution:** `public/_headers` sends `Content-Security-Policy` (not `-Report-Only`) since 1.116.7; violations
  still reach Sentry. What it still blocks on purpose (per-country www.google.<cc> images, cdn.jsdelivr.net /
  unpkg.com / connect.facebook.net from injected scripts) shows up there as «Blocked …», not as a fault.
- **Since:** 2026-12-23 (deep review B6)
- **Context:** `cspHeaders.test.ts` wants the policy enforced from 2026-12-31. Sentry's reports (30 days): the
  Cloudflare beacon (300) AND the Google tags GTM loads on majstr.pro — connect www.google.com /
  analytics.google.com / ad.doubleclick.net / stats.g.doubleclick.net, script googleads.g.doubleclick.net, img
  www.google.com and per-country Google domains. Enforcing now cuts Google Ads conversions.
- **Notes / options:** decided (owner): enforce; the Cloudflare beacon stays and is allowed (script-src
  https://static.cloudflareinsights.com, connect-src https://cloudflareinsights.com); the Google origins are in
  the policy since 12.12, plus img-src https://stats.g.doubleclick.net; www.google.<country> images stay blocked
  on purpose. Before the release: `e2e-offline/csp.spec.ts` and by hand — Google sign-in, Telegram sign-in, a
  payment, GTM. The date is not moved.

### The object card's progress reads the works axis one object at a time
- **Status:** DEFERRED
- **Since:** 2026-12-14 ([iteration-object-card-progress.md](iteration-object-card-progress.md))
- **Context:** `ProjectService.listForOwner` calls `WorksAxis.of` for every object «В роботі» — about ten
  small queries each. Fine while the DB answers in milliseconds (readiness ≈ liveness, measured 2026-12-14)
  and a master has a handful of active objects.
- **Notes / options:** if the list slows for a master with dozens of active objects, batch the axis
  (`… WHERE project_id IN (:ids) GROUP BY project_id`) — but as ONE implementation the economy also reads,
  never a second copy of the sums beside the per-object ones.

### Paid in full, positions still open — the object stays «В роботі»
- **Status:** RESOLVED
- **Since:** 2026-12-14 (owner's question)
- **Context:** should a fully paid object with open positions close by itself?
- **Resolution:** no — payment is not work (advances, material money). Only the master closes an object: a
  SIGNED FINAL act, «Закрити позиції» closing the last line (the app asks «Завершити?»), or «Завершити».
  The card's «Роботи 60 % · Оплата 100 %» is the hint.

### Auto-renewals reach Google Ads as no conversion
- **Status:** OPEN
- **Since:** 2026-12-13 ([iteration-gtm-events.md](iteration-gtm-events.md))
- **Context:** `purchase` is pushed by the billing return page, read off `GET /api/billing/payments/{id}`.
  An auto-renewal charges the saved card with no return page, so it pushes nothing — intended: a renewal
  is not an ad conversion.
- **Notes / options:** if renewals (or a payment whose return page never ran) should reach Google Ads, a
  server-side offline conversion import (Google Ads API, by payment id) — not the dataLayer.

### Drop the unused `template_trade_override` table
- **Status:** OPEN
- **Since:** 2026-11-08 (V194)
- **Context:** V194 retired the per-master filing of a ready-made template and emptied the table, but
  left it in place: the instance still serving during the deploy reads it on every template list.
- **Notes / options:** a later migration (`DROP TABLE template_trade_override;`) once V194 is live —
  no code reads or writes it any more.

### Re-engagement emails to masters stuck in the funnel
- **Status:** RESOLVED — shipped 2026-10-30 (V180, admin «✉️ Розсилки»), see
  [iteration-broadcasts.md](iteration-broadcasts.md). The privacy-policy line about these letters moved to
  «Privacy policy: lawyer review + law №8153 readiness».
- **Since:** 2026-10-30 (owner's idea; ~155 registered, few active, 2-3 paying)
- **Context:** nothing nudges a master who stalls. Five segments, each master gets the letter for the
  EARLIEST step he is stuck on (one letter, not five): (1) email not verified; (2) verified, no object;
  (3) object, no estimate; (4) estimate exists but is near-empty; (5) got past that but
  `last_active_at` older than 30 days.
- **Notes / options:** building blocks exist — `ResendEmailService`, `users.last_active_at`
  (`LastActiveTracker`), the admin activation funnel's step queries, the `TrialReminderService` shape
  (own `@Scheduled` bean + a dedup stamp). Missing: a product-email opt-out on `users` + a tokenized
  one-click unsubscribe link in every letter, and a send log (user, kind, sent_at) so a segment is
  sent once. Undecided: one-off campaign from the admin (dry-run preview of who gets what, then send)
  vs an automatic drip for new registrations; «near-empty» threshold; Reply-To the owner; exclude
  ADMIN and paying masters from (5); whether the privacy policy covers such service letters.

### The FREE cap counts every object ever made — після мітапу
- **Status:** IN_PROGRESS (2026-11-09: the training sample «Приклад: …» outside the cap,
  [iteration-sample-object.md](iteration-sample-object.md))
- **Since:** 2026-10-19, objects-list (PWA)
- **Context:** `users.lifetime_project_count` (V107) never decrements. A newcomer who «tries it out»
  after the meetup on a test object and signs it himself loses one of his two free objects for good,
  and B-70 will not let him delete it.
- **Notes / options:** don't count objects deleted without a signature or money; a trial object
  outside the cap; or lean on the PRO trial. The owner's decision.

### Address, company name and phone optional — після мітапу
- **Status:** RESOLVED 2026-11-07 — V190 (the master's name, phone, company optional; `ContractorName`
  is the one fallback rule; the name is asked before the first send, `SendReadiness`) and V192 (an
  object's address optional, editable in its header). See iteration-registration-friction.md.
- **Since:** 2026-10-18, P1 before the meetup (review-golden-path P1-3, P1-6)
- **Context:** the owner kept them REQUIRED for the meetup and took the front-only half (object
  first, client folded; company copies the full name until edited). Making them optional means NULL in
  the DB and a fallback everywhere they are printed or read.
- **Notes / options:** the places found: `EstimatePdfService`, `WorkActPdfService`,
  `PublicEstimateService`, `PublicActPortalService`, `ProjectPortalService`, `ShareLinkService`,
  `MessageLinkService`, `ActSignedCopyService`, `SignedDocumentService` (the snapshot),
  `ShoppingListPdfService`, `AdminUserService` + `UserResponse` + `AdminUserSummary`. Empty address →
  print nothing invented; empty company → the full name.

### «Закрити позиції» never closes a «%» line — «Виконано» stops short of 100 %
- **Status:** OPEN
- **Since:** 2026-12-09 ([iteration-final-act.md](iteration-final-act.md), V236)
- **Context:** a manual mark, like an act line, closes a QUANTITY, and a «%» line (знижка, транспортні)
  has none. Acts carry the estimate's percentages as prorated ADJUSTMENT lines (B-55); manual marks carry
  nothing, so an estimate with a «%» line closed entirely by hand shows «Виконано» below «За договором»
  by exactly that percentage, and the balance line keeps a small «невідпрацьований аванс». The FINAL rule
  and «Усе закрито» skip «%» lines, so neither blocks.
- **Notes / options:** prorate each estimate's «%» lines over its closed share in `sumClosedValue`
  (the same cumulative arithmetic as `ActAdjustmentCalculator`), or leave it and say so on the page. Wait
  for a master to hit it.

### An act still turns SENT when its share sheet opens — після мітапу
- **Status:** OPEN
- **Since:** 2026-10-18, P1 before the meetup (review-golden-path P1-9)
- **Context:** estimates and the object portal now turn SENT only when the link leaves the app
  (`…/mark-sent`). `PUT /api/acts/{id}/share` still publishes AND flips DRAFT→SENT on open — the
  owner scoped item 9 to estimates and the object portal.
- **Notes / options:** same shape as the estimate: publish without a status change + an idempotent
  `POST /api/acts/{id}/share/mark-sent`, queued offline. The act's DRAFT→SENT also gates what the
  portal serves (a DRAFT is 404), so the mark must come BEFORE the client can open the link — i.e.
  publishing would have to make the act servable without calling it SENT.

### The admin funnel's «shared» step still counts minted links — після мітапу
- **Status:** RESOLVED 2026-11-09 — `shared` = owners with a SENT or SIGNED estimate, one set for the
  aggregate, the by-source row and `sharedUnverified`; the admin card follows it. See
  [iteration-share-without-verification.md](iteration-share-without-verification.md).
- **Since:** 2026-10-18, P1 before the meetup
- **Context:** PostHog's `estimate_shared` now fires only when a link left the app, but the backend
  funnel's `shared` (`findSharedOwnerIds`) still counts the existence of a link row, minted when the
  sheet opens. The two figures will drift apart from 2026-10-18.
- **Notes / options:** count owners with an estimate that reached SENT/SIGNED instead, or keep the
  link-row definition and say so on the admin screen.

### A sheet that navigates as it saves leaves one dead «Назад» — після мітапу
- **Status:** RESOLVED 2026-12-12 (PWA 1.107.1). `modalHistory` intercepts the router's push. A push to
  ANOTHER path made while the browser stands on a sheet's own top entry replaces that entry, so the sheet
  leaves with its screen and one «Назад» is one screen back. A push that keeps the path (`?tab=`) is left
  as it was. The test `src/lib/modalHistory.navigate.test.tsx` failed before the fix. Checked in Chromium,
  and «Скасувати» on the leave guard is unaffected. Not covered: two sheets open one over the other where
  the inner one navigates, which leaves the outer sheet's entry (rare).
- **Since:** 2026-10-18, P1 before the meetup (review-golden-path P1-1)
- **Context:** an open `Modal` owns one history entry. When its own button navigates (save → the new
  screen), the navigation is pushed above that entry and taking it out would undo the navigation, so it
  stays: one Back later lands on the same screen again.
- **Notes / options:** `navigate(..., { replace: true })` from inside a sheet replaces the entry and
  avoids it; or let `modalHistory` remember stale entries and skip them on the next popstate.

### PDF on a real iPhone, and the P2 list — після мітапу
- **Status:** OPEN
- **Since:** 2026-10-18, P1 before the meetup (review-golden-path P1-12, P2)
- **Context:** the iOS PDF path (a tab reserved before any await; `<a download>` in the installed app)
  is covered by unit tests with a stubbed user agent only — no device run. The P2 list was not started:
  FREE-limit «(ви створили N)», portal `og:*` tags and the act page's own title, 44 px tap targets on
  the path, `.trim()`/`maxLength` in the zod schemas.
- **Notes / options:** the golden-path checklist, steps 3–10 and 13, on Android and an iPhone from the
  home-screen icon.

### Profile packaging: metres on the list, bars in the shop
- **Status:** OPEN
- **Since:** 2026-10-14, the SEO calculators (owner's ruling while scoping them)
- **Context:** `PROFILE_CD/UD/CW/UW` carry no `package_size`, so the calculator — in the app and on
  the public page — answers in м.п. Profile is sold in 3 m and 4 m bars, and how many bars a job
  needs depends on the ceiling height and the room (offcuts under the height, joins), not on
  metres ÷ 3. The page says so in one line and points at the shopping list.
- **Notes / options:** a `package_size` of 3 would round to bars but buy the wrong count for a
  2,7 m wall (one 3 m bar per stud, 0,3 m wasted each). Needs its own decision for the app; no
  migration in the SEO iteration.

### Does `ClientIp` see the real client address on Railway?
- **Status:** OPEN
- **Since:** 2026-10-17, P0 before the meetup (review-golden-path P0-1)
- **Context:** `ClientIp` takes the FIRST `X-Forwarded-For` value (prod runs
  `forward-headers-strategy: framework`). If Railway's edge hands every request the same address,
  every portal visitor shares one per-IP ceiling; and the first value is whatever the client sent, so
  a caller can also pick his own bucket. Not verifiable without the prod DB.
- **Notes / options:** Half of this is answered (2026-11-01, round 5 P0): on prod a rotating client-sent
  `X-Forwarded-For` does not move the key, so a caller cannot pick his bucket with that header, and
  `Forwarded`, which could, is now hidden (`TrustedForwardedHeaderFilter`). What is left is whether two real
  visitors get different addresses. Run `SELECT signer_ip, count(*) FROM estimates WHERE signer_ip IS NOT NULL
  GROUP BY 1 ORDER BY 2 DESC LIMIT 10;` on prod. One or two addresses for everyone → read the
  address Railway itself appends (the LAST hop it adds) instead of the first.
- **2026-11-05 (V187):** the visit statistics now depend on it too: `visitor` hashes the address with the
  browser string, so one shared address would merge every visitor with the same browser. A day whose
  «Відвідувачі» stay near 1 while page views grow is the sign. See [iteration-visit-stats.md](iteration-visit-stats.md).

### «Майстер уже отримав сповіщення» is a promise push may not keep
- **Status:** OPEN
- **Since:** 2026-10-17, P0 before the meetup (wording from the prompt)
- **Context:** the portal says it right after a signature, but the push is fail-soft and needs the
  master's permission; email is the other channel and is not always on either.
- **Notes / options:** «Майстер отримає сповіщення», or say it only when the sign response reports a
  push was sent.
- **Update (2026-11-26, V226 — status unchanged):** a master with the Telegram bot now also gets the
  signature in his chat (`MasterNotifier`), which makes the promise truer for him — not for one with
  neither push nor the bot.

### Tile in the app: boxes and the other layouts
- **Status:** OPEN
- **Since:** 2026-10-15, the tile addendum to the SEO calculators (V171)
- **Context:** the app's «Матеріали» now lists the tile per format (м², pieces), and the diagonal
  surcharge line adds `DIAGONAL_LAYOUT` (1,05). Two things the public page has and the app does
  not: the master is never asked the **m² per box**, so the app shows no box count (the engine
  takes `tileBoxArea`, only the public door passes it); and **«ялинкою»** and the other layout
  «%» lines add nothing, because no figure was decided for them.
- **Notes / options:** a box size is a property of the PRODUCT on one position, so it is a
  per-position answer (V142's `estimate_material_param`), not a habit. Herringbone needs its own
  checked figure before it gets one; do not reuse 1,05.
- **2026-11-12:** herringbone half DONE — «ялинкою» scales the tile by `HERRINGBONE_LAYOUT` 1,09
  (sources 15–20 % vs ~10 % straight), [iteration-tile-layout](iteration-tile-layout.md) stage 0. The box
  count and the other layouts stay open; the tile layout (stages 2–4) answers boxes for a laid-out position.
- **2026-11-12:** the tile layout shipped in code (stages 0–4, [iteration-tile-layout](iteration-tile-layout.md)):
  a laid-out line is bought in whole tiles. Still open: a BOX count (m² per box is still never asked in the
  app), diagonal / herringbone inside the layout, non-rectangular surfaces. ~~The layout on the public
  /kalkulyator-plytky page~~ — done 2026-11-12.
- **2026-11-13:** a line in the master's own words is no longer silent (V204 «рахувати як», the tile
  format rule, spelling): see [iteration-tile-layout](iteration-tile-layout.md). Still open: masters'
  answers stay private — nobody reads which wordings are common enough to become a library position; and
  **«мої матеріали для моєї позиції»** — his own work («на 1 м² — фарба 0,25 л») has no norm of his own
  (a master can only correct a shipped norm today), so its materials are added by hand. Build only if
  masters ask (owner, 2026-11-13).

### Album takeoff has no entry point and no job runner to host it
- **Status:** OPEN
- **Since:** Catch-up review (2026-07-27)
- **Context:** `service/album/` is complete and tested — extractor, both calculators, both product
  flows (`SurfaceTakeoffService` / `ElectroTakeoffService`), a fixture harness over three real
  albums. **But no controller references either service, so the feature is unreachable from the
  product**, and `@Async` exists only for email/push. The services' own docs say a run is
  *minutes* of wall clock (several Opus passes) and must never sit on a request thread — which is
  true, and there is currently nowhere else to put it.
- **Notes / options:** Two things are needed, and the second is the real decision:
  1. An endpoint per flow (surfaces / electrical) on a project, plan-gated like the other
     recognition features.
  2. **Somewhere to run a minutes-long job**, with the master able to leave the screen and come
     back. Options: a DB-backed job row + `@Scheduled` poller (fits the current single-node,
     no-new-infra shape, and the cleanup/expiry services already establish the pattern); a
     `@Async` fire-and-forget with the result written to a table (simplest, but a restart loses
     the run with no trace); or a real queue (correct, new infrastructure, and multi-instance is
     already an open question below). Whichever wins, the run must be **resumable or at least
     visibly failed** — silently losing a paid multi-pass Opus run is the failure mode to avoid.
- **Related:** the electrical measurements UI is separately parked behind
  `ELECTRICAL_MEASUREMENTS_ENABLED=false`, so exposing the electrical flow is also a product
  decision, not only a plumbing one.
- **Update (2026-08-03):** the unreachable surface **grew**. `CableJournalBuilder` (a КАБЕЛЬНИЙ
  ЖУРНАЛ per ДСТУ Б А.2.4-24 Форма 6, built from the device list the electrical takeoff already
  counts) is complete and tested against a real reconciled project, and nothing calls it either. It
  needs no job runner of its own — it is pure Java over an existing `AlbumExtraction`, so it comes
  free with whatever endpoint the electrical flow eventually gets — but it does mean this item now
  covers three deliverables rather than two, and that a second thing has been written that no master
  can reach.

### Offline-first follow-ups (Phase 1 shipped; these are the deferred pieces)
- **Status:** IN_PROGRESS — **status rewritten 2026-09-24, because the list below it had gone
  stale: every "next, in order" item named in July has since shipped.** Verified in the code, not
  in the docs: the outbox is owner-stamped and survives a logout (`db.ts` v2 `ownerId`, O2/O3);
  estimate create/update/delete, object status, catalog positions into an estimate (the batch is
  ONE op with per-line ids), notes and economy expenses (O4), shopping-list writes, act receipts
  and cash entries all ride `offlineMutate`. **What actually remains is two things**: the general
  **blob outbox (O6)** — a progress photo and the estimate-side receipt import are still
  online-only, act receipts being the one exception already built (2026-12-04: an OBJECT photo taken on the
  Фото tab now queues too — `projectPhoto`, iteration-photo-markup follow-ups; the estimate-side receipt import
  and «Чеки обʼєкта» are still online-only) — and a **conflict UI** for the
  case where a replayed op meets a server state that moved. Anything else in the notes below that
  reads as pending should be checked against the code before it is believed.
- **Since:** Offline-first iteration (2026-07-22)
- **Context:** Offline authoring shipped for **clients / objects / estimates / line items /
  measurements / catalog / own templates** (outbox + client-UUID idempotent replay), plus
  read-offline (persisted query cache),
  a **prefetch** that downloads everything ahead ("Підготувати офлайн" + automatic background warming),
  Slice 3 sync UX (status indicator, over-limit **"PRO or delete"** gate, warn-before-logout), and the
  2026-07-22 prod fixes (no query/mutation may pause offline; cached data beats an error screen;
  online-only actions say «потрібен інтернет»). See
  [iteration-offline-first.md](iteration-offline-first.md). The following are still deferred:
- **Notes / options (each its own future chunk):**
  1. **Measurements offline.** ✅ **RESOLVED (2026-07-22).** `src/lib/measurementCalc.ts` mirrors the
     backend `MeasurementCalc` (all six types + `unitForType` + `recomputeTree` bucketed by unit);
     all six measurement mutations are offline-first via `offlineMutate` with optimistic tree edits;
     backend `addRoom`/`addItem` take `X-Entity-Uuid` (idempotent) and both deletes are idempotent
     no-ops. Tests pin the mirror against the backend's own cases. The remaining nuance: the two
     implementations must be changed together — a formula edit in Java has to be mirrored in TS.
  2. **Owner-tagged re-sync on re-login** — *now the highest-value remaining offline item: it is the
     only path left where a master's unsynced work is destroyed.* Today the outbox is wiped on **every** auth transition
     (logout / dead-session / login) — SAFE (no cross-account leak) but a master who logs out with
     unsynced work, or whose session dies, loses the queue. The agreed design was to **retain** the
     outbox tagged by owner and offer re-sync on the next login as the same user (feeding the same
     over-limit gate). Needs an ownerId stamp on ops + a login-time "you have N unsynced changes — sync?"
     prompt, and NOT wiping on dead-session.
  3. **LWW conflict UI ("моє / серверне").** Decision #1 was LWW + conflict surfacing. The current
     replay is plain LWW (last write wins) with no diff shown. Needs `updated_at`/version on **clients &
     objects** (estimate already has `@Version`) and a small chooser when the server changed under an
     offline edit. Rare for a solo master; low priority.
  4. **Catalog-add / batch item adds offline.** `addItemFromCatalog` / `addItemsFromCatalogBatch` stay
     online-only (they reference catalog items + run a server transaction). Manual add/update/remove IS
     offline. Wire these through the outbox if masters build estimates from the catalog offline.
  5. **Per-item blocked-op resolution.** `SyncReviewSheet` resolves blocked ops in bulk (retry all /
     delete all). Per-item keep/delete would be nicer if a mix of over-limit + other rejections occurs.
  6. **Photos offline** (progress + receipt photos) — a **blob outbox** + deferred multipart upload;
     the heaviest piece (binary storage in IndexedDB, dedup, upload-on-reconnect). Explicitly last.
     **A narrow first slice is carved out as its own item** (Features pipeline → *Offline act
     receipts*): act receipts only, photo + amount + date typed by hand, no recognition offline and
     none deferred. Decided by the master 2026-08-23.
  7. **Catalog + own templates offline.** ✅ **RESOLVED (2026-07-25, "O5").** Catalog create/update/
     delete and template rename / re-file / delete / add-position / remove-position all author offline
     through `offlineMutate` + `X-Entity-Uuid`; `CatalogService.create` checks the client id before its
     `(name,type,unit)` dedupe, `EstimateTemplateService.addItem` rejects an id from another template,
     and all deletes are idempotent no-ops. The genuinely server-side flows (starter set,
     add-new-from-library, save-as-template, apply-a-template, import-from-file) are disabled offline
     with a «потрібен інтернет» message rather than failing.
  8. **Offline e2e coverage.** ✅ **RESOLVED (2026-07-25, "O1").** `npm run test:e2e:offline` runs
     Playwright against a **production build** (the dev SW is disabled): a cold offline load renders
     the login page, a deep route renders the shell (verified to fail without the SW navigation
     fallback), and an offline authoring journey drains through the outbox on reconnect.
  9. **REMAINING WORK — the offline programme, in the order agreed with the user (2026-07-25).**
     Shipped so far: **O1** (offline e2e) and **O5** (catalog + templates). Left, each its own chunk:
     - **O2 — statuses & estimate fields offline (frontend-only, smallest).** Estimate `status` /
       `depositAmount` / `name` (`useUpdateEstimate`) and object `status` (`useUpdateProject` already
       partly wired — verify) still go straight to the network. All are plain field writes: route them
       through `offlineMutate` with an optimistic patch of the cached estimate/project, `deps` on the
       parent entity, `networkMode: 'always'`. **No backend change** — the endpoints are already
       idempotent updates. Watch out: `SIGNED` must stay unreachable from the client (the server
       rejects it), and the FREE/PRO gates are already client-side off the cached plan.
     - **O3 — SHIPPED 2026-07-26.** Owner-stamped ops; the outbox survives logout AND a dead
       session; `discardForeignOps` runs at login so another account can never replay it. Paired
       with the server-side rotation grace window that was causing the logouts in the first place.
       **One deviation from the design above:** the agreed «у вас N незбережених змін —
       синхронізувати?» modal was built as a non-blocking TOAST instead. Re-syncing a master's
       OWN work is what they already expect, so a modal asks a question with one sensible answer
       and adds friction at login; the toast still makes it visible, and anything the server
       refuses lands in the existing `SyncReviewSheet`. Say the word and it becomes a modal.
     - ~~**O3 (original note)**~~  See item 2
       above for the full design. Today `forceLogin` → `clearOutbox` destroys unsynced work when a
       session dies. Needs: an `ownerId` stamp on every op at enqueue time, NOT wiping on
       dead-session/logout, a login-time prompt («у вас N незбережених змін — синхронізувати?») that
       only offers ops whose `ownerId` matches the user who just logged in, and dropping ops belonging
       to a *different* owner at that moment (no cross-account leak). Feeds the existing over-limit gate.
     - **O4 — SHIPPED 2026-07-26.** Notes and economy expenses author offline (all six
       mutations), with `X-Entity-Uuid` idempotency and idempotent deletes on the backend. The
       expense LIST is patched optimistically but the **profit summary deliberately is not** —
       it mixes estimate income, deposits and a completed-object settlement rule owned by the
       server, and a locally re-derived figure could disagree with the real one; a wrong number
       about the master's own money is worse than a stale one. A test pins that.
       See [iteration-offline-step4-notes-expenses.md](iteration-offline-step4-notes-expenses.md).
     - **O6 — photos offline. BACKLOG** (user's call, 2026-07-26; previously "explicitly last").
       A **blob outbox** (binary in IndexedDB), deferred multipart upload on reconnect, dedup
       and a storage-quota story — by far the heaviest piece, and the only part of the daily
       loop still online-only. `PhotosSection` stays `useOnlineGuard`-disabled offline, which is
       honest rather than broken. Pick this up when photos become a real complaint.
     - **#4 — SHIPPED 2026-07-26** (offline step 3). Catalog single + batch adds now author
       offline, replaying through the FROM-CATALOG endpoint with client ids (the plain item add
       could not be reused: it validates `unitPrice >= 0.01`, while a catalog position may
       legally cost 0, so those lines would have queued and then been rejected on replay).
       Reclassified from "not scheduled" to core along the way — it is how estimates are
       actually built. See [iteration-offline-step3-catalog.md](iteration-offline-step3-catalog.md).
     Also still open from the list above and NOT scheduled: **#3** (LWW conflict UI),
     **#5** (per-item blocked-op resolution).

### Multi-instance support for in-memory state
- **Status:** OPEN
- **Since:** step 1 (login limiter), tightened in step 3 (portal limiter, lastActiveAt tracker)
- **Context:** Nine components keep state in process-local `ConcurrentHashMap`s — `LastActiveTracker`
  plus eight rate limiters (`LoginRateLimiter`, `RegisterRateLimiter`, `PortalRateLimiter`,
  `QuestionRateLimiter`, `EstimateEmailRateLimiter`, `ForgotPasswordRateLimiter`,
  `MessageLinkRateLimiter`, `VerificationEmailRateLimiter`) — up from the three this item was
  written about (re-checked 2026-08-20). Single-node is fine. On a second pod, users could double their rate-limit budget by being load-balanced across nodes, and `lastActiveAt` would underreport.
- **Notes / options:** Backed by Redis (Bucket4j has a Redis backend, would also serve `lastActiveAt` as a TTL key).

### Background cleanup of expired refresh tokens
- **Status:** RESOLVED
- **Since:** step 1
- **Context:** `RefreshTokenRepository.deleteExpired` exists but nothing calls it. Table grows monotonically with revoked + expired rows.
- **Notes / options:** `@Scheduled` job, daily at quiet hour. Or piggy-back on user login. (Fix D added `email_verification_tokens`, which accumulates the same way — sweep both in one job.)
- **Resolution:** Fix G (refresh-token audit) — `TokenCleanupService.purgeDeadTokens` runs daily (`@Scheduled`, cron `${app.cleanup.tokens-cron:0 0 3 * * *}`, `@EnableScheduling` on the app). It sweeps refresh tokens that are expired **or** revoked (`deleteExpiredOrRevoked` — rotation leaves a revoked row per use) and expired `email_verification_tokens` in the same pass. Single-node; would need ShedLock on multiple instances (noted in code + the multi-instance open question).

### File storage migration to S3/R2
- **Status:** RESOLVED
- **Since:** step 3
- **Context:** `LocalStorageService` is the only `StorageService` impl. Production cloud deploys want object storage.
- **Notes / options:** Add `S3StorageService` behind `app.storage.kind` property. The interface should not change; if it does, refactor before adding the second impl.
- **Resolution:** S3/R2 iteration (docs/iteration-storage-r2.md) — `S3StorageService` (AWS SDK v2, sync client over `UrlConnectionHttpClient`) added alongside local. `StorageConfig` builds exactly one bean from `app.storage.kind` (`local`|`s3`, default local); neither impl is `@Service`-scanned. **`StorageService` interface unchanged** — no refactor needed. Keys are identical across backends (`logos/uuid.ext`), reads still stream through `FileController` so R2 needs no public-read. Creds via env (`R2_ENDPOINT`/`R2_ACCESS_KEY_ID`/`R2_SECRET_ACCESS_KEY`/`R2_BUCKET`). Tests: `S3StorageServiceTest` (mock client: store/open/contentType/delete), `StorageConfigTest` (switch picks the right impl).

### X-Forwarded-For trusted without proxy validation
- **Status:** RESOLVED
- **Since:** Fix I code review (2026-06-09)
- **Context:** The rate-limit filters key off the first `X-Forwarded-For` entry. With no trusted reverse proxy in front, a client can spoof that header and evade the per-IP limits.
- **Notes / options:** Deploy behind a trusted proxy and set `server.forward-headers-strategy` so the framework derives the client IP from the forwarded chain rather than a raw header. **Correction, 2026-11-01:** the resolution below covered only `X-Forwarded-*`. The same filter also honours `Forwarded`, and being behind the proxy did not make that safe; see docs/iteration-review-round-5-p0.md.
- **Resolution:** Prod-profile iteration (docs/iteration-prod-profile.md) — `application-prod.yml` sets `server.forward-headers-strategy=framework`. Spring's `ForwardedHeaderFilter` applies the forwarded client IP to `getRemoteAddr()` and **strips** the `X-Forwarded-*` headers, so the filters' manual header read returns null and they fall back to the corrected `getRemoteAddr()` — the genuine client IP. Safe because prod is reachable only through Railway's proxy; dev stays on the default (`NONE`), so its direct `X-Forwarded-For` parsing is unchanged. Still per-pod (see multi-instance item).

### DB backup restore drill not yet performed
- **Status:** RESOLVED (2026-06-12) — first real backup
  (`majstr-db-2026-06-12-193550.sql.gz`) restored cleanly into a disposable
  `postgres:18` container: gzip intact, dump made by `pg_dump 18.4` against
  server 18.4, `psql -v ON_ERROR_STOP=1` exited 0, all 14 tables present, **all
  24 Flyway migrations `success` (0 failed)**, and data restored (2 users, 36
  catalog_items, 74 catalog_templates, projects/clients/estimates, 30
  refresh_tokens). The `docs/db-restore.md` procedure works as written. Repeat
  the drill periodically (especially after schema changes). Railway Pro + PITR
  remains a recommended complementary tier (SPEC §H).
- **Since:** DB-backup iteration (2026-06-12)
- **Context:** Daily backups run (`.github/workflows/db-backup.yml` →
  Cloudflare R2, 30-day rotation) with a restore procedure (`docs/db-restore.md`).
  A backup whose restore is untested can silently be unusable (wrong client
  version, truncated dump, role/ownership snags, missing extension) — so the
  procedure had to be proven once against a real artifact.
- **Note:** the PG 18 dump contains a `\restrict` directive, so restore needs a
  **psql client ≥ 18** — an older psql chokes on it. Captured in `docs/db-restore.md`.

### Landing prerender / SSR for full SEO indexation
- **Status:** RESOLVED (lightweight) — full SSG still optional
- **Since:** SEO iteration (2026-06-13)
- **Context:** The landing's `<head>` meta were already static; the **body text** was
  client-rendered (less reliable to index).
- **Resolution:** Instead of an SSG/prerender pipeline (risky in Vite + `vite-plugin-pwa`
  + React-Router), a **static first-paint shell** was placed inside `#root` in
  `index.html` (semantic `<h1>` + hero + feature list + trade keywords + CTA), which
  `createRoot` replaces on mount — crawlers/no-JS clients get real body copy, the same
  HTML is served to everyone (no cloaking). Added an `Organization` JSON-LD too.
  Verified: `dist/index.html` ships the `<h1>`/features; dev server renders the full
  React landing over it with no console errors. A true SSG remains possible later but
  is unnecessary for this weak channel.

### Audit log for sensitive actions
- **Status:** OPEN
- **Since:** step 4
- **Context:** Admin can change a user's plan via `/api/admin/users/{id}/plan` — nothing records who did it. Same for hypothetical future "suspend user", "delete user".
- **Notes / options:** Separate `audit_events` table with `actor_id`, `action`, `target_id`, `payload`, `created_at`. Write via interceptor or explicit service calls.
- **Update (admin catalog editor, 2026-07-01):** the new admin default-catalog /
  default-estimate-template CRUD (`AdminCatalogTemplateService` /
  `AdminEstimateTemplateService`) `log.info`s every mutation with the actor's email —
  a lightweight paper trail, but still logs, not a queryable `audit_events` table.
  The structured-audit want is unchanged; if it lands, fold these admin mutations
  (and the plan change) into it.
- **Update (admin sessions, 2026-11-11, V199):** the PLAN change is now recorded in `admin_plan_grant` (actor email, plan, months, expiry) and shown on the user card. Delete-user and the catalog editors still only log; the general `audit_events` table is still open.

### Device / OS a master logs in from (admin)
- **Status:** RESOLVED
- **Since:** 2026-07-10
- **Context:** We never captured which device masters use. The only device signal today
  is `push_subscriptions.user_agent` (push opt-ins only — biased). Product wants to know
  phone vs desktop + OS to steer mobile-first decisions.
- **Notes / options:** Parse the `User-Agent` at token-issue time (login/register/refresh)
  into `deviceType` (MOBILE/TABLET/DESKTOP/UNKNOWN) + `os`; store the LAST one on `users`
  (refresh keeps it current for active masters). Browser deliberately NOT tracked (not
  useful). Surface in `AdminUserSummary`/`AdminUserDetail`. Adjacent: the "Audit log for
  sensitive actions" item (a fuller `login_events` history would subsume this) and the
  privacy policy "technical data" line (mention device type at the next policy review).
- **Resolution:** Login-device iteration ([iteration-login-device.md](iteration-login-device.md)) —
  `DeviceInfo.parse` + `LastActiveTracker` store `users.last_device_type` / `last_os` (V44), surfaced on
  `AdminUserSummary` / `AdminUserDetail`. The backend admin page now **renders** it: the user-detail modal
  shows a "Пристрій" line (📱 Телефон / Планшет / 💻 Комп'ютер + OS) next to last activity
  (`static/admin/index.html`). The PWA has no admin UI by design; the fields ride on the admin JSON.

### Admin metrics by trade after the multi-trade move
- **Status:** OPEN
- **Since:** Fix A (2026-05-30)
- **Context:** `User.trade` (single) became `User.trades` (a value set in `user_trades`). Any future admin metric that buckets users by trade now double-counts — a GENERAL+ELECTRICAL contractor lands in two buckets, so a "distribution by trade" would sum to more than 100% of users. Nothing is broken today: `MetricsService` has no per-trade breakdown, and `AdminUserSummary` just lists each user's trades.
- **Notes / options:** When a per-trade chart is added, decide the semantics up front — count distinct users (a user with N trades adds 1 to each bucket; bucket sum exceeds the user count by design) vs. report "trade mentions" explicitly. Document the choice on the endpoint. Since V190 a master may also have NO trade (he skipped «Чим займаєтесь?») — such a chart needs a «без напряму» bucket.

### Custom trades: emoji picker instead of one fixed icon
- **Status:** OPEN
- **Since:** Custom-trades iteration (2026-08-07)
- **Context:** Every master-invented trade renders with the same fixed 🏷️ placeholder (v1
  decision — deliberately not 🔧, which already reads as PLUMBING). Two masters both adding
  "Натяжні стелі" and "Кондиціонери" see identical icons everywhere (profile list, catalog
  filter chips, trade pickers).
- **Notes / options:** A small curated emoji set the master picks from at creation (stored on
  `user_trade`), falling back to the fixed placeholder for anyone who doesn't bother. Low
  priority — the icon is a nicety, the label text already disambiguates.

### Custom trades: promote a popular one to a real system trade
- **Status:** OPEN
- **Since:** Custom-trades iteration (2026-08-07)
- **Context:** A custom trade has no reference catalog by design — if many masters
  independently type the same custom trade name (e.g. "Натяжні стелі"), that is itself a signal
  the catalog is missing a real system trade for it, the way TILING/METAL/etc. were added.
- **Notes / options:** An admin report grouping `user_trade.name` (normalized) across accounts
  by frequency, mirroring the existing catalog-insight screens' "what are masters typing that we
  don't seed" pattern. If a name clears some threshold, the existing "rebuild a trade's catalog"
  playbook (docs/iteration-metal-trade.md and friends) applies — add the enum value + CHECK
  migrations + a real starter catalog. No automatic migration off custom trades on promotion
  (masters keep their own positions either way).
- **Related (2026-08-07):** the community-prices iteration's aggregate reads WORK lines
  regardless of trade, so it can surface a custom-trade position as a NEW_POSITION candidate —
  see "Community prices: custom (master-invented) trades' positions" below, which flags that a
  cluster like this is exactly the promote-a-system-trade signal this item describes, not a
  shortcut around it.

### Custom trades: moving positions between trades in bulk
- **Status:** OPEN
- **Since:** Custom-trades iteration (2026-08-07)
- **Context:** Re-filing a single catalog position or template to a different trade (system or
  custom) already works one at a time via the edit form / trade picker. There's no bulk "move
  all positions from trade A to trade B" action — relevant if a master merges two custom trades,
  renames by re-creating instead of editing, or wants to move a batch of OTHER-bucket positions
  into a newly-created custom trade.
- **Notes / options:** Ties into the existing "Bulk-assign trade to the Інше (OTHER) catalog
  pile" item above — the same bulk-reassign UI would naturally extend to custom trades as
  targets. Defer until a master actually asks; renaming a custom trade in place already covers
  the "I typed it wrong" case for free (live FK, no bulk op needed).

### Metric month boundary is UTC, not the contractor's local month
- **Status:** OPEN — **narrowed again 2026-10-01 to the ADMIN `MetricsService` alone.** The
  cash-flow half shipped 2026-09-17; `DashboardService` moved to `LocalizationConfig.ZONE` with
  review B-67. What is left is admin-facing, where a couple of hours at a month boundary costs
  nobody money. Promoted 2026-09-17 (personal-cashflow iteration). Period filters
  (тиждень / місяць / рік) are the whole point of «Мої гроші», so a UTC boundary is no longer a
  couple-of-hours curiosity: on the 1st at 01:00 Kyiv «цей місяць» would open on the previous one.
  `LocalizationConfig.ZONE` (`Europe/Kyiv`) already exists and is what the new default ranges use.
  **Scope of this promotion is the cash-flow screen only** — `DashboardService` and the admin
  `MetricsService` still compute their boundaries in UTC and are deliberately left alone, so this
  item stays open for them.
- **Since:** Fix B (2026-05-31)
- **Context:** `DashboardService` (and the admin `MetricsService`) compute "this month"/"today" as a calendar boundary in UTC. For a Kyiv-based contractor (UTC+2/+3) the dashboard's "completed this month" can differ from their local month for the first/last couple of hours of a month.
- **Notes / options:** Pick a single app timezone (e.g. `Europe/Kyiv`) for all reporting boundaries, or make it per-user once users span timezones. Low impact while single-region; revisit before launch.

### Production email delivery (Resend key + verified domain)
- **Status:** RESOLVED (2026-09-02) — mail to third-party addresses arrives in production, so `EMAIL_FROM` is a verified domain and not the Resend sandbox. Confirmed by the master on live traffic; the transport has been live since 2026-08-20.
- **Since:** Fix D (2026-06-02)
- **Context:** Email verification ships, but real sending needs `RESEND_API_KEY` (env) and — to email anyone other than the Resend account owner — a Resend-verified sending domain in `EMAIL_FROM`. In dev the key is blank, so emails are logged & skipped: the feature works end-to-end but no mail actually goes out.
- **Notes / options:** Sign up at Resend, add `RESEND_API_KEY`; for arbitrary recipients verify a domain (DNS records) and set `EMAIL_FROM=Majstr <noreply@domain>`. Until then only the account owner's own address receives mail (Resend sandbox via `onboarding@resend.dev`). Revisit before public launch and when wiring password reset + portal notifications (same transport). **Fix E sends estimate links to client emails (arbitrary third parties) — so a verified domain is a hard requirement for that feature to work at all in production.**
- **Update (2026-08-20):** `RESEND_API_KEY` and `EMAIL_FROM` are both set on the production Railway
  service, so the transport is live. Still unverified is the `EMAIL_FROM` *value*: if it is the
  sandbox `onboarding@resend.dev`, mail to anyone but the Resend account owner is accepted and
  silently dropped. One send to a third-party address settles it, and this item closes.

### PDF-download counter for the bypass metric
- **Status:** RESOLVED 2026-11-09 — V196 `pdf_render` (one row per PDF handed out, MASTER or CLIENT, no
  IP/UA), funnel «Сформували PDF» + «Віддали клієнту» = shared ∪ made a PDF (`ClientHandoffs`), the ⚠️ is
  now `pdfWithoutShare`. See [iteration-first-experience.md](iteration-first-experience.md).
- **Since:** Admin-activity iteration (2026-06-13)
- **Context:** The admin used to flag a possible «PDF bypass» as **active + email-unverified** — exact
  only while an unverified master could not share. Since 2026-11-09 he can share and print without
  verifying, so that proxy means nothing any more (the ⚠️ on the user list now just marks «active,
  unverified — a candidate for a call»). There is no direct count of PDFs made.
- **Notes / options:** a direct counter of estimate PDFs formed (`GET /api/estimates/{id}/pdf` — a
  column or an events row), and a funnel step «віддали клієнту» = shared ∪ made a PDF.

### I/O inside @Transactional
- **Status:** OPEN
- **Since:** Fix I code review (2026-06-10)
- **Context:** Logo upload (storage write) and PDF generation run inside
  `@Transactional` methods, holding a DB connection from the Hikari pool (max 10)
  for the duration of the I/O. Fine at current traffic; a slow disk or big PDF
  under load could starve the pool.
- **Notes / options:** Move file I/O outside the transaction boundary (do the DB
  work first, then write the file), or make PDF rendering non-transactional —
  it only reads already-loaded data. **More pressing after the R2 work:** with
  `STORAGE_KIND=s3` the logo upload's `storage.store()` is a *network* round-trip
  to R2 held inside `ProfileService`'s `@Transactional`, tying up a Hikari
  connection for the upload's duration.
  **Mostly done 2026-11-01 (round 5 P1, B-121):** logo, photos, message attachments, every PDF and file read,
  login and registration no longer wait on anything with a connection held, and
  `StorageOutsideTransactionIntegrationTest` pins it. Left: a signature's own storage work, by decision
  (`docs/iteration-review-round-5-p1.md`), and `MessageFileService.open`.

### Correlate limit-hit → upgrade click (funnel tie-in)
- **Status:** OPEN
- **Since:** Upgrade-intent iteration (2026-06-30)
- **Context:** The "Інтерес до PRO" block counts upgrade clicks by trigger, and the
  activation funnel counts masters, but the two aren't joined into a single
  "% of limit-hitters who then clicked upgrade" number. Deferred as ambiguous (which
  limit, over what window). The privacy policy now names anonymized usage analytics
  (the "technical data" section), keeping it consistent with this tracking.
- **Notes / options:** If wanted, join `upgrade_event` (type=CLICK, trigger=
  OBJECT_LIMIT/ESTIMATE_LIMIT, distinct user) against the over-limit cohort. Low
  priority — the raw by-trigger breakdown already answers "which ceiling drives it".
- **2026-12-21 (iteration-warm-masters):** the admin now joins clicks to money per trigger (click → monobank
  invoice within 2 h → paid) and lists the masters who tapped at a limit («Впирались у ліміт — напиши їм»).
  The «% of limit-hitters who clicked» number itself is still not computed — owner's call whether it is needed.

### SEO package — what is left after part 1 (articles, comparison, GTM checks)
- **Status:** IN_PROGRESS
- **Since:** 2026-12-22 ([iteration-seo-pages.md](iteration-seo-pages.md))
- **Context:** part 1 shipped: analytics (sign_up audit, internal-traffic flag), /privacy + /oferta noindex, the
  home title/description/H1, /programa-dlya-koshtorysu and eleven /koshtorys/<trade> pages.
- **Notes / options:**
  - **sign_up 24 (GA4, 28 d) vs 17 (admin, 30 d):** the app pushes it only from the server's «new account» answer,
    once per account per device (tests). Next: read the GTM container for a second tag/trigger that fires a GA4
    `sign_up`; compare with ADMIN registrations (the admin counts `role = USER`) and deleted accounts.
  - **Internal traffic:** after the deploy — GTM Data Layer Variable `traffic_type` → parameter on the Google tag →
    GA4 Data filter «Internal traffic» Test → Active (steps in the iteration doc). The owner opens
    `majstr.pro/?internal=1` on each of his browsers.
  - **After the deploy:** `SEO_API_BASE=<prod api> npm run seo:check` (the trade snapshot vs prod's library);
    submit the sitemap in Search Console.
  - **5. /statti** — three articles (bathroom estimate with an example; the price to a client in Viber in 5 minutes;
    the act of completed works for a ФОП), each a static page with Article JSON-LD, date, author. Drafts go to the
    owner first.
  - **6. Comparison page** «Програми для кошторису ремонту: порівняння Majstr, Ліхтар, MasterSmeta, Кошторо, Майстер
    Облік» — facts only from the competitors' public pages, each row with a source link and «станом на <дата>»,
    re-verified before publishing (unconfirmed → removed); ✓ / ✗ / «не вказано» (≠ «нема»); no judgements; Majstr
    shows only what the app has today and says where it is weaker (work schedule, chat with the client). Text to the
    owner first; after publishing, re-check monthly — the date moves only after a check.

### Regional price pages for search (plan only, 7б — not built)
- **Status:** OPEN
- **Since:** 2026-12-22 (SEO package; [plan-regional-prices.md](plan-regional-prices.md))
- **Context:** the owner wants «ціни на роботи в <області>» pages one day. The figures exist: `regional_price`
  (position × oblast, median of 3+ masters, weekly), `regional_baseline`, `regional_index`.
- **Notes / options:**
  - **What is ready to show** — run on prod before deciding which pages to make:
    `SELECT name_key, min(sample_name), item_type, unit, count(DISTINCT region) AS oblasts, sum(masters_count)
    FROM regional_price GROUP BY name_key, item_type, unit HAVING count(DISTINCT region) >= 3 ORDER BY oblasts DESC;`
    and per trade by joining `catalog_templates` on the name key. A page only for an oblast with enough such
    positions (a threshold to pick from that answer, e.g. ≥ 15 works).
  - **Rule:** min 3 masters per figure (the table's own CHECK), the MEDIAN only — never min/max (two of the three
    columns would be one master's price), never one master's price, never a crew price (markup/discount copies are
    already excluded from the medians), never a figure from a library price.
  - **Wording:** «≈ 450 ₴/м² — медіана за даними N майстрів, <місяць рік>», N = `masters_count`, the month of
    `computed_at`; «орієнтовно», rounded to 10 ₴ like the price hint.
  - **Frequency:** the medians are weekly; the pages are a static snapshot rebuilt monthly (same snapshot + drift
    check pattern as the trade pages), so a page never shows a figure the next week contradicts mid-month.
  - **Privacy:** an oblast with exactly 3 masters on a position still reveals a narrow band — consider ≥ 5 for the
    public pages while the admin view keeps 3.

### Google Play through a TWA (plan only, 9 — local build, not published)
- **Status:** OPEN
- **Since:** 2026-12-22 (SEO package)
- **Context:** masters search the Play store too. A Trusted Web Activity wraps majstr.pro in Chrome — the same PWA,
  no second codebase. Nothing is published until the owner decides.
- **Notes / options:**
  - **Tool:** Bubblewrap CLI (`npx @bubblewrap/cli init --manifest https://majstr.pro/manifest.webmanifest`, then
    `build`); it fetches its own JDK + Android SDK. Package id e.g. `pro.majstr.app`; store name «Majstr — кошторис
    ремонту»; icons from `public/icons` (512 + maskable), screenshots from `public/landing/how-*` / `shot-*`
    (phone size already).
  - **Digital Asset Links:** `public/.well-known/assetlinks.json` with the package id and the SHA-256 of the signing
    key — with Play App Signing it is PLAY's key fingerprint (from the console), plus the upload key for a local test.
    Cloudflare must serve it as `application/json` (a `_headers` line) and nothing may redirect it; without it the app
    shows Chrome's URL bar.
  - **Signing key:** a keystore made by Bubblewrap, kept OUT of both public repos (owner's safe place + password
    manager); losing the upload key is recoverable with Play App Signing, losing an unenrolled key is not.
  - **What may break, to test on a phone:** web push (TWA delegates notifications to the app; Android 13+ asks the
    POST_NOTIFICATIONS permission — check our subscription flow); Google sign-in (a TWA is Chrome, not a WebView, so
    GIS should work — verify, it is the one Google blocks in WebViews); Telegram sign-in's return to the starting tab;
    the install banner (hide inside the TWA); payment return URLs from monobank; file pickers / camera for photos.
  - **Store rules:** a privacy policy URL (have), data-safety form, a content rating; a TWA must offer more than a
    website — the offline app qualifies.
  - **Estimate:** a local build + phone check ≈ 1 day; the store listing + review is the owner's.

### «Помічник» — later stages and decisions waiting for the owner
- **Status:** RESOLVED
- **Resolution:** 2026-12-24 — stages 2–6 accepted by the owner (three review rounds + a live run), V247–V253 and PWA
  1.117.0 in master; release on 28.12. The «left for later» notes below stay as the backlog after the release
  ([iteration-assistant-6.md](iteration-assistant-6.md)).
- **Since:** 2026-12-22 ([iteration-assistant-1-ai-calls.md](iteration-assistant-1-ai-calls.md))
- **Context:** stage 1 (AI call accounting) shipped; stages 2–5 (assistant, sketch → estimates, nudges, PRO+ stub)
  follow, each stopped for the owner's OK.
- **Notes / options:**
  - **Decided 2026-12-22:** «Друге око» in full = a NEW `Feature.SECOND_EYE` (PRO + TEAM), `AI_ASSISTANT` untouched
    (2b); sent as text/PDF without a link = DRAFT + `estimates.text_sent_at` (2a, V247). Still open: «Він погодився»
    vs EstimateStatus / economy (Σ SIGNED ∧ counted) / ReopenGuard (stage 4) — decided 2026-12-23: SIGNED with
    `agreed_offline` (stage 4).
  - **2a shipped in code (V247):** «Розкажи → Ціна → Клієнту». Left for later: the «Картинка» format; saving the heard
    client name as a client; pre-filling a «typical» quantity for a position whose quantity was not said (asked now);
    the assistant's run cost ≈ $0.024 with the catalog (Sonnet) — revisit with a month of `ai_call`.
  - **2b shipped in code (V248):** «Перевірка» / «Друге око» (FORGOT, CHEAP, MISMATCH), FREE teaser, admin funnel;
    areas computed by code from the room's sizes; no size said → his most-used size, else the cheapest, shown on «Ціна».
    Left for later: «Скільки лишиться тобі» (needs a tax setting); openings not subtracted from wall areas (shown,
    editable); waterproofing = the floor only (the 20 cm wall upturn not added); rules only by a release.
  - **After the owner's test (2026-12-23)** — open for the owner: an assistant entry on the home screen itself; showing
    his kept words on the e-mail wait screen; one row «скільки і по чому» for a position his catalog lacks (two
    questions now); a market price for such a position from the library of OTHER trades (he priced painting by hand
    because his catalog is tiling + plumbing); kopecks in the client's message; «Ціну надіслано!» after a copy.
  - **Deep review, block A (2026-12-23):** A1–A5 fixed, not committed (4 / 3 / 2b «Deep review, block A»); the
    owner's final review before the «Помічник» commit.
  - **Owner's bug list (2026-12-23):** items 1–4 fixed (V251 `claimed_until`; see 2a / 2b «Owner's fixes, part 1»);
    item 0 («кладк» inside «укладка») and items 5–10 fixed (2b «Owner's fixes, part 2») — no schema needed, V252 unused.
    FREE «Друге око» decided: 2 of FORGOT + CHEAP, every MISMATCH. Still the owner's: the TileWork boundaries raised
    in part 1 (pools, clinker «під цеглу», gypsum tile, «Заміна затірки швів»).
  - **Stage 5 in code ([iteration-assistant-5.md](iteration-assistant-5.md)):** PRO+ «Готуємо» — a door, no plan / price;
    clicks + wishes in the admin. Still later: what PRO+ holds and its price (below).
  - **Stage 4 in code (V250, [iteration-assistant-4.md](iteration-assistant-4.md)):** nudges + «Погоджено усно»
    (decided 2026-12-23 → SIGNED, offline). Left for later: «Що нового» 1.117.0 already has 3 points (rule ≤ 3), the
    nudges are not one of them — the owner to choose; CLIENT_OWES texts once a master switches it on; a nudge for a
    REJECTED estimate («клієнт відмовив — запитай чому») — not asked for.
  - **Stage 3 in code (V249, [iteration-assistant-3.md](iteration-assistant-3.md)):** «Скласти кошторис» from the
    measurements — one estimate by rooms. Left for later: **split the estimate by kind of work** (for a master who
    needs electrical separately for another crew — owner, 2026-12-23, only if masters ask); «Познач точки на фото»
    as the source of the electrical counts (markup points are per photo, not per room — the counts are «−/+» now,
    the markup gives only the chase / cable metres); a kitchen apron's size (asked on «Ціна»); a designer's plan
    (PRINTED_PLAN) still feeds nothing.
  - **Verified email:** 3 of 17 new masters (30 days) unconfirmed → rule kept; the assistant shows «Підтверди пошту
    — лист уже надіслано» + «Надіслати ще раз» and runs the kept text after confirmation.
  - **«Схоже, забув» from acts:** 12 ADDITIONAL act lines, 5 masters, 9 names (prod, 2026-12-22) — too few; v1 =
    our bundles and rules; revisit when there is data.
  - **Prices for `ai_model_price`:** V246 seeds the official list prices (2026-12-22); `gpt-5.6` has no row (not on
    OpenAI's page — only -sol / -terra / -luna); if a flow is ever switched to openai, pick the exact model id first.
  - **Model choice (owner's ask, 2026-12-22):** no change before a month of `ai_call`; then try INBOX on Haiku and
    compare DICTATION Sonnet vs Haiku on real phrases; check the prompt cache actually hits (`cached_tokens`).
  - **Later (not now):** fair-use ~150 assistant runs / month on PRO and monthly AI limits per master — from
    `ai_call` data; PRO+ price — after a month of data; design-project reading (PROJECT_DOCS + V232), a work plan and
    an after-object review — under PRO+; the landing / FAQ about the assistant only once it is on prod (FAQ = JSON-LD).

### Rebar by geometry on the concrete calculator
- **Status:** OPEN
- **Since:** 2026-12-21 ([iteration-concrete-block-calculators.md](iteration-concrete-block-calculators.md))
- **Context:** the page counts no rebar and asks no «kg per m³» (owner: the average would only pretend to be
  precise); under the result: «Арматура — за проєктом фундаменту, цей калькулятор її не рахує».
- **Notes / options:** count it from geometry — a strip: longitudinal bars × length + stirrups at a step; a slab:
  a mesh at a step; mass from length by the ДСТУ weight of 1 m per diameter. When there is a source and demand.

### Masonry reinforcement from the master's own figures (block calculator)
- **Status:** OPEN
- **Since:** 2026-12-21 ([iteration-concrete-block-calculators.md](iteration-concrete-block-calculators.md))
- **Context:** not counted; «Армування кладки — за проєктом або інструкцією виробника блоків; тут не рахується».
  No new norm without a checked source (owner).
- **Notes / options:** the master types «армую кожен N-й ряд, M стрижнів» and we count metres — arithmetic from
  his data, not our norm.

### Block wall positions at 250 / 375 / 400 mm, and the partition's 0,0010
- **Status:** OPEN
- **Since:** 2026-12-21 ([iteration-concrete-block-calculators.md](iteration-concrete-block-calculators.md))
- **Context:** the library sells a block wall at 200 and 300 mm only; another thickness is counted by the same
  per-m³ norm but lands in the object's description, not in the estimate and its shopping list. Separately,
  V151's partition coefficient 0,00099 per mm was stored as 0,0010 (`numeric(15,4)`): a partition buys 1,00 m³
  of blocks per m³, a wall 0,99. Ready-mix and blocks are bought in whole m³ (no package).
- **Notes / options:** a migration adding the three wall positions with the 300 mm norms (price — owner);
  `qty_per_unit` precision or a per-m³ partition norm. Data rewrite → preview before→after first.

### «Бланк акта» on /zrazok-akta
- **Status:** RESOLVED 2026-12-21 — the owner chose a real blank: `blank-akta.pdf`, drawn in the act's fonts and
  columns, every field empty ([iteration-seo-gsc-2026-12.md](iteration-seo-gsc-2026-12.md)).
- **Since:** 2026-12-21 ([iteration-seo-gsc-2026-12.md](iteration-seo-gsc-2026-12.md))
- **Context:** the SEO prompt asks to call the PDF «Бланк акта (PDF)» and the title «…зразок і бланк»; the PDF is a
  filled sample with made-up names and sums, not a blank form.
- **Notes / options:** keep «зразок», or generate a real blank from the same act generator. Owner's call.

### From a PRO button to a payment — the leaks found 2026-12-21, waiting for the owner
- **Status:** RESOLVED 2026-12-21 — A–D built (PWA 1.115.0, [iteration-warm-masters.md](iteration-warm-masters.md)
  round 2): the email first and back to the sheet, the line of the tapped button + the sum, 149 ₴ at the estimate
  cap, «Подали заявку» gone. Watch the «Відкрили оплату» column in «PRO і оплати».
- **Since:** 2026-12-21 ([iteration-warm-masters.md](iteration-warm-masters.md), part 1 — diagnosis only)
- **Context:** every PRO button opens the one purchase sheet and reaches monobank in 2 taps (PRO from the
  object cap: 3), but (1) an unverified email is refused only AFTER «Оплатити» (except from the profile) and
  nothing brings him back after verifying; (2) the PRO sheet's one line never names what he tapped for
  (sketch, receipts, profit, import); (3) the estimate cap offers PRO only, though a paid object has
  unlimited estimates (`unlock` refuses a writable object); (4) «Подали заявку» counts a form gone since
  2026-07-02.
- **Notes / options:** A — ask for the email at the tap in every trigger; B — a per-trigger first line + the
  sum on the PRO button; C — «Тільки цей обʼєкт — 149 ₴» at the estimate cap (backend: unlock a writable FREE
  object); D — drop «Подали заявку» and the dead `upgradeApi.interest`. Read prod's funnel in the admin first.

### MetricsService full table scans
- **Status:** OPEN
- **Since:** Fix I code review (2026-06-10)
- **Context:** Admin metrics call `userRepository.findAll()` — one call today
  (`MetricsService.java:274`), not the two this item was written about (re-checked 2026-08-20).
  Fine for hundreds of users, not thousands.
- **Notes / options:** Replace with aggregate queries (`COUNT ... GROUP BY`)
  when the user table grows; admin-only endpoint so urgency is low.

### Catalog autocomplete ranking by usage frequency/recency
- **Status:** OPEN
- **Since:** Catalog-autocomplete iteration (2026-06-13)
- **Context:** `GET /api/catalog/search` ranks suggestions exact-prefix-first,
  then alphabetical. The prompt's ideal is "most-used / most-recent first", but
  `CatalogItem` tracks no usage stats, so frequency/recency ordering isn't
  possible yet.
- **Notes / options:** Add `use_count` / `last_used_at` to `CatalogItem`, bumped
  when an item is copied into an estimate (`addItemFromCatalog`); order search by
  those before the alphabetical fallback. Cheap, but a schema change + write on
  the hot add-item path — defer until the alphabetical/prefix ordering is shown
  to be insufficient in real use.

### Unread-question count performance on the project list
- **Status:** RESOLVED
- **Since:** Fix F (2026-06-04)
- **Context:** `GET /api/projects` returns an unread-question count per project (the card's 💬 indicator). A naive per-project count would be an N+1 over the project list.
- **Resolution:** Fix F — one grouped query `EstimateQuestionRepository.countUnreadByProjectIds` (a row per project that has unread, absent when zero) folded into the list, mirroring the latest-estimate-summary pattern; single-project views use the derived `countByEstimateProjectIdAndReadFalse`. Backed by a partial index `idx_estimate_questions_unread ON estimate_questions(estimate_id) WHERE is_read = FALSE` (V22). Revisit only at very large per-contractor question volumes.

### A photo's blob outlives the row when the upload transaction rolls back (B-111)
- **Status:** RESOLVED (2026-10-09) — `StorageCleanup.onRollback` deletes a just-stored photo when the
  transaction rolls back, at the save or at commit. See [iteration-money-audit-4.md](iteration-money-audit-4.md) Part 2.
- **Since:** review round 4 §4 (2026-10-06), untouched by the trade-review batch 1
- **Context:** `StorageCleanup.afterCommit` is the rule for DELETES — the blob goes after the row,
  never before (B-25). The UPLOAD side has no mirror of it: `ProjectPhotoService` writes the blob to
  storage inside the transaction and then inserts the row, so a rollback after the write (a limit
  check, a constraint, a `@Version` clash) leaves an orphan object in R2 that nothing references and
  nothing will ever collect.
- **Notes / options:** the symmetric fix is a `StorageCleanup.afterRollback` that deletes the keys
  this transaction wrote, which is the same registration point the delete path already uses. Low
  user impact (nobody sees it), unbounded storage impact over years. Not in batch 1 because it is
  not a norm or a quantity, and batch 1 was scoped to what buys the wrong material.

### A first material parameter saved twice at once answers 500 (B-112)
- **Status:** RESOLVED (2026-10-09) — a params save takes the estimate's row lock first, so concurrent
  first saves serialise; values carry `@Digits(4, 3)`. See [iteration-money-audit-4.md](iteration-money-audit-4.md) Part 2.
- **Since:** review round 4 §4 (2026-10-06)
- **Context:** `estimate_material_param` is keyed by (position, basis) under two PARTIAL unique
  indexes (V142). `MaterialParamService` reads «is there a row» and then inserts, with no recovery
  on the unique violation — so two devices answering the same card at the same moment (or one
  offline replay racing the live screen) collide and the loser gets a 500 instead of the winner's
  value. The receipt tables solved the same shape with a nullable `@Version` and a duplicate-key
  recovery (B-43/B-80, V144).
- **Notes / options:** the cheap version is an upsert; the consistent-with-the-codebase version is
  the insert-then-recover pattern V144 established. Needs no migration either way.

### The economy portal's «За договором»: shared sections only, or the whole deal? (B-103)
- **Status:** RESOLVED (2026-10-09) — owner chose a fourth option: no picker at all. The ECONOMY
  portal shows every SIGNED ∧ counted estimate (+ the ADDENDUM), so its «За договором» is the
  master's own; `economy_visible` dropped in V149; the sheet can close the link instead. A signed
  estimate is one the client already read — often on paper the master signed himself — so the pick
  protected nothing. See [iteration-money-audit-4.md](iteration-money-audit-4.md).
- **Since:** review round 4 §3, B-103 (2026-10-09)
- **Context:** the payments card sums only the estimates the master SHARED — an isolation rule from
  the payments-economy-portal iteration, pinned by `PublicEstimateIsolationTest` and
  `cardSumsOnlySharedActs_neverAllOfTheMasters`. The review's case: two counted estimates 30 000 +
  20 000, one shared, 40 000 received → the client reads «Залишок 0» while 10 000 is still owed.
- **Notes / options:** (a) keep the rule — the master shares every estimate whose money he wants
  measured; (b) the review's fix — «За договором» = every SIGNED ∧ counted estimate (which this client
  signed himself), the sections are a breakdown, and the unshared remainder is ONE line «інші
  підписані кошториси» with no lines behind it. (b) was built and reverted pending this answer; the
  other half of B-103 (uncounted estimates leave the portal, the picker hides them) shipped.

### «Це той самий чек?» for a paper with no QR (B-85 photo half)
- **Status:** RESOLVED (2026-12-04, V235, shipped 2026-12-08 `8862385`) — «Взяти з чеків обʼєкта» links the two rows
  by id, and a paper photographed twice anyway is ASKED about (same sum, ±3 days), never linked by itself.
  See [iteration-receipt-link.md](iteration-receipt-link.md). Left open below: offline take, the reverse
  direction, old doubles.
- **Since:** review round 4 §2, B-97 (2026-10-08)
- **Context:** the duplicate warning between an object receipt and an act receipt rests on the printed
  fiscal identity (V134, `ReceiptIdentityIndex`). A till slip with no readable QR — a handwritten
  invoice, a faded slip — has no identity, so the same paper filed on both sides is billed in «За
  договором» and still sits in «клієнт відшкодовує», with nothing on either screen saying so.
- **Notes / options:** a photo-only match (perceptual hash, or the same amount + date + shop) can only
  ever be a WARNING the master answers, never an automatic settlement — the identity rule exists
  precisely because guessing from an amount cost money (B-21).

### `GKL_SHEET` is the one habit with no bounds
- **Status:** RESOLVED (2026-10-08) — `MaterialPrefs` refuses a sheet side outside 500-4000 mm on
  WRITE (review round 4, B-113); a value already stored is still read as it is, so no answer the
  master has seen changes. See [iteration-money-audit-4.md](iteration-money-audit-4.md).
- **Since:** review round 4 §4 (2026-10-06)
- **Context:** `MaterialPrefs` is the single definition of what a stored habit may say, and it
  canonicalises and bounds every key — coverage 3-20 m²/l, joint width, coats, waste. `GKL_SHEET` is
  a sheet AREA in m² and goes through unbounded, so a typo («25» for a 2,5 m² sheet) silently divides
  the sheet count by ten on every drywall estimate the master ever calculates.
- **Notes / options:** a 1,5-7,5 m² bound covers every sheet on the market (1200×2000 through
  1200×3000, plus the 600-wide boards). One line in `MaterialPrefs` plus its test; the awkward part
  is what to do with a value already stored out of range — the read is comma-tolerant and lenient by
  design, so clamping on READ changes an answer the master already saw.

---

### «Перенести в Majstr» skips the FREE object cap — bounded, not closed
- **Status:** OPEN — narrowed 2026-11-28/30 ([iteration-read-only-objects.md](iteration-read-only-objects.md)):
  a transferred object takes a FREE slot while one is free (V230) and the rest are view-only on FREE, so
  the door gives history to look at and share, not extra objects to work in. Still bounded by
  `MAX_TRANSFERRED_OBJECTS` (50), not refused at the cap.
- **Since:** Transfer iteration (2026-11-12, V201)
- **Context:** The owner chose that objects created by moving existing estimates in do not count
  toward the FREE lifetime cap (`projects.transferred_at`). That is a door around the cap: any
  PDF that reads as an estimate makes an object. Bounded by `TransferService.MAX_TRANSFERRED_OBJECTS`
  (50 per account) and the AI budget per read.
- **Notes / options:** Watch admin numbers for FREE accounts with many transferred objects; if it is
  abused, count transferred objects above a small allowance, or require a verified email per batch.

## Security

### Automated security scanning (IDOR matrix + secrets done; deps and DAST open)
- **Status:** IN_PROGRESS (2026-10-06) — first two rungs shipped, two left.
- **Since:** the «чи можемо ми прогнати якісь пентести» round (2026-10-06)
- **Context:** the product had no automated security verification beyond the
  functional tests. Four rungs were identified; two now stand in CI.
  **Done:** (1) `IdorMatrixIntegrationTest` — two seeded masters, B's token against
  A's ids across three classes (foreign parent, foreign child under B's own parent,
  foreign id in the body), with a **bidirectional coverage guard** over all 151
  id-bearing owner-scoped routes, so a new endpoint without a case reddens the
  build. It found one real defect (`WorkActService.loadOwned` crashed outside a
  session — fixed) and no IDOR. (2) `.github/workflows/secrets.yml` in **both**
  repos — gitleaks 8.30.1 pinned, `fetch-depth: 0`, `--redact`, no baseline;
  both histories scanned clean.
- **Notes / options:** the two open rungs.
  **Dependency scanning:** neither repo has a `dependabot.yml`, and the PWA's CI
  runs no `npm audit`. Cheapest honest version is Dependabot on both plus
  `npm audit --audit-level=high` in the PWA's `verify` job; the backend side wants
  the OWASP dependency-check Gradle plugin or Dependabot's Gradle ecosystem. The
  question to settle first is what a finding DOES — a red build on a transitive
  CVE with no fix available is noise, so this needs a severity floor and an
  ignore file with expiry dates, not just the tool.
  **DAST (ZAP baseline):** a crawl of the deployed PWA + a ZAP API scan against
  the OpenAPI document would cover the headers/TLS/cookie layer the ITs cannot
  see. Needs a throwaway account on a non-prod deploy first — pointing a scanner
  at prod would file real objects and send real push/email. Related: «Swagger /
  API docs exposed in all profiles» is one of the things such a scan would flag.
  Not on the ladder on purpose: a paid pentest, which is a thing to buy after the
  first paying user, not before.
- **Resolution:** partial — see `docs/iteration-idor-matrix.md`.

### PWA query cache not partitioned by user (cross-account data bleed)
- **Status:** RESOLVED (2026-06-12) — `useLogin.onSuccess` now `qc.clear()`s the
  React Query cache before priming the new user (mirrors `useLogout`), so a login
  starts empty and no prior account's data can bleed across an account switch.
  Test `useLogin.test.tsx`; full PWA suite green. Per-user-scoped query keys
  remain optional future hardening, not required.
- **Since:** Fix J isolation audit (2026-06-12)
- **Context:** Reported as "master B sees master A's catalog." **The backend is
  correctly tenant-isolated** — `CatalogItem.owner` is a non-null FK, every read
  is owner-scoped (`findByOwnerId*`, `loadOwned` → `AccessDenied`), reset stamps
  the current owner, `CatalogTemplate` (shared) is separate from `CatalogItem`
  (per-user), and the JWT principal is always the authenticated user. A request
  with B's token returns B's data. The leak is the PWA's React Query cache:
  query keys (`['catalog','list',type]`, and likewise dashboard/projects/
  clients) are **not scoped to the user**, and `useLogin` does not `qc.clear()`
  (only `useLogout` does). Switching accounts without an explicit logout shows
  the previous user's warm cache (staleTime 30s) until a refetch.
- **Notes / options:** PWA fix — `useLogin.onSuccess` should `qc.clear()` before
  priming `ME_QUERY_KEY` (mirror `useLogout`), and/or include the authenticated
  user id in per-user query keys. Backend side: regression tests now lock the
  ownership guarantee (`CatalogServiceTest`, `CatalogTemplateServiceTest`).
  A future cookie/httpOnly auth migration wouldn't change this — it's a
  client-cache-partitioning concern.

### Localization scope: messages done, content documents still uk-only
- **Status:** OPEN
- **Since:** Localization iteration (2026-06-10)
- **Context:** All end-user *messages* (ErrorResponse bodies, filter 429s, push
  titles) now resolve through `MessageSource` (uk base + en bundle, served by
  `Accept-Language`). Three things stay hard-coded Ukrainian by design, as
  product-language *content* rather than messages: the generated estimate
  **PDF** (`EstimatePdfService` labels + "грн"), the **email HTML**
  (`ResendEmailService` templates), and the **vanilla portal page chrome**
  (`static/portal/index.html` button/section labels — only its error states
  were localized). Also: **jakarta-validation field errors** ("must be a
  well-formed email address") are still English — the PWA validates
  client-side with its own uk texts, so they rarely surface, but a direct API
  caller or the portal would see English.
- **Notes / options:** Revisit only if a second client-facing language is
  actually needed (e.g. EU market). Then: thread a locale through
  `EstimatePdfService`/`ResendEmailService`, externalize the portal strings,
  and add `{jakarta.validation.constraints.*.message}` keys to the bundle.
  Until there's a non-Ukrainian client, this is intentional, not a gap.

### Swagger / API docs exposed in all profiles
- **Status:** RESOLVED
- **Since:** Fix I code review (2026-06-09)
- **Context:** `springdoc` Swagger UI (`/swagger-ui.html`) and the OpenAPI doc (`/v3/api-docs`) are public in every profile — in production that hands anonymous users a full map of the API surface.
- **Notes / options:** Disable both in the prod profile (keep them in dev for convenience).
- **Resolution:** Prod-profile iteration (docs/iteration-prod-profile.md) — `application-prod.yml` sets `springdoc.api-docs.enabled=false` and `springdoc.swagger-ui.enabled=false`, so both return 404 under `SPRING_PROFILES_ACTIVE=prod`. The whitelist entries in `SecurityConfig` are harmless (they just permit a 404). Dev/base are untouched, so Swagger stays available locally.

### JWT secret rotation strategy
- **Status:** OPEN
- **Since:** step 1
- **Context:** Today secret comes from env, no kid header, no key rollover. Rotating the secret invalidates every live access token at once. Acceptable for low traffic, painful at scale.
- **Notes / options:** Add `kid` claim, keep two keys in rotation, deprecate old after access TTL passes.

### Share-link tokens stored raw vs hashed
- **Status:** OPEN
- **Since:** step 3
- **Context:** `EstimateShareLink.token` stores the raw token so the contractor can re-copy the URL later. DB compromise reveals all live share URLs. Since the portal-multi-estimate iteration (2026-07-22) the same trade-off applies to `project_share_links.token`.
- **Notes / options:** Hash like refresh tokens; lose the "show URL again" feature, gain breach safety. Decide once we have real users.
- **Update (portal-two-contexts iteration, 2026-08-11):** a third link kind, ECONOMY, was added
  alongside PORTAL/MESSAGE. Decided to keep it raw too — consistent with the other two, and this
  item already covers all of `project_share_links.token` regardless of kind. If hashing ever
  happens, it's one change across all three kinds, not a per-kind decision.

### Refresh-token reuse detection (session-family revocation)
- **Status:** OPEN — but see the note below; the *first* half shipped 2026-07-26
- **2026-11-02 — the second half shipped too (round 5 P1, B-126, V181):** families, and a replay past the grace window ends
  one. See [iteration-review-round-5-p1.md](iteration-review-round-5-p1.md). Close this when the owner agrees.
- **Since:** Fix I code review (2026-06-10)
- **2026-07-26 — the other half of this item shipped first, deliberately.** This item's own
  note warned "needs care not to punish the PWA's legitimate single-flight races". That risk
  turned out to be a live production bug already: strict single-use rotation logged masters
  out whenever a rotation's RESPONSE was lost (bad signal) or two contexts raced — and the PWA
  then wiped their unsynced outbox. A **rotation grace window** (V69 `rotated_at`,
  `app.jwt.refresh-rotation-grace-seconds`, default 60s) now accepts a token replayed shortly
  after it was rotated. Logout is excluded from the grace. See
  [iteration-offline-step1-nothing-is-lost.md](iteration-offline-step1-nothing-is-lost.md).
  **What remains OPEN is the theft response:** presenting a token revoked *outside* the grace
  still just 401s instead of calling `revokeAllForUser`. Add that only on top of the grace —
  doing it without would have turned every lost packet into a full account logout.
- **Context:** Rotation revokes the old token on use, but presenting an
  *already-revoked* token (the classic stolen-token signal) just returns 401 —
  it doesn't revoke the user's other sessions. `revokeAllForUser` exists and is
  unused.
- **Notes / options:** On a revoked-token presentation, call `revokeAllForUser`
  (treat it as theft evidence). Cheap to add; needs care not to punish the
  PWA's legitimate single-flight races. Revisit before public launch.

### Multiple active share links per estimate
- **Status:** RESOLVED (portal-single-estimate-link iteration, 2026-08-21) — `ShareLinkService.create`
  is idempotent: it reuses the estimate's current link (`usableLink`) and only mints when there is
  none or the existing one is **expired** (the repository query filters only `revoked`, so an
  expired link would otherwise be handed out as a fresh share and 404 on open). `sendByEmail` uses
  the same helper. This mattered again because the per-estimate link stopped being legacy — it is
  now the single-estimate share path, minted on every share-sheet open. Old tokens minted before
  this still stay valid until expiry; revoking-on-reshare was NOT added (see the raw-vs-hashed item
  above — the trade-off there is unchanged).
- **Since:** Fix I code review (2026-06-10)
- **Context:** Every `POST /api/estimates/{id}/share` mints a new token; old
  ones stay valid until expiry. More live URLs than the contractor likely
  realizes.
- **Notes / options:** Either reuse the existing usable link (idempotent
  share), or revoke older links on re-share. Decide together with the
  raw-vs-hashed share-token question above.
- **Update (portal-multi-estimate iteration, 2026-07-22):** the PWA no longer mints
  per-estimate links at all — sharing goes through the **project portal link**, which IS
  idempotent (one live URL per object, reused on every publish). Legacy estimate links
  stay valid for already-sent URLs but stop multiplying. Candidate for RESOLVED once the
  iteration ships; the raw-vs-hashed question now covers `project_share_links` too.

### Public file serving needs auth once non-public assets exist
- **Status:** RESOLVED (audit batch B, 2026-07-26) — `FileController` is now locked to the
  `logos/` prefix, the only class of object that is public by design. Until then it resolved
  ANY key, so a private receipt photo was world-readable to anyone who learned it (the audit's
  M3); UUID unguessability was the only protection. The 404 is decided from the key alone, so
  timing can't reveal that a private object exists. Private assets keep their own authenticated
  / portal-token-gated endpoints. Signed URLs remain an option if a future asset class needs
  public-but-temporary access. See [iteration-audit-batch-b.md](iteration-audit-batch-b.md).
- **Since:** Fix I code review (2026-06-10)
- **Context:** `/api/files/**` is fully public. Today it only serves contractor
  logos, which are public by design (anonymous portal + PDF). The moment
  photo reports or other private uploads land, public serving becomes a leak.
- **Notes / options:** Signed URLs (time-limited) or authenticated streaming
  for non-logo assets; ties into the S3/R2 migration item.
- **In progress (consolidated/receipts/photos iteration, 2026-07-12):** the first private
  uploads (object photos, esp. receipt photos) land now. They deliberately do **not** go
  through `/api/files/**` — served via an **authenticated owner-only** endpoint
  (`GET /api/projects/{id}/photos/{photoId}/file`, `loadOwned`) and a **portal-token-gated**
  endpoint that only serves `SHARED` photos of the token's object. The storage key is never
  exposed to the client. `/api/files/**` stays public and logo-only. The broader "signed URLs
  for all private assets" idea remains open for future asset types.

### Email enumeration on register
- **Status:** OPEN
- **Since:** Fix I code review (2026-06-10)
- **Context:** Register returns 409 "email already registered" — confirms an
  account exists. Login is enumeration-safe; register inherently isn't unless
  the flow goes async ("check your inbox" for both outcomes).
- **Notes / options:** Async-confirmation register is a UX cost; the register
  rate limit (Fix I) already curbs bulk probing. Likely accept as-is for v1.

### Password reset flow
- **Status:** RESOLVED
- **Since:** step 1
- **Context:** No reset endpoint — lock yourself out, lose the account.
- **Notes / options:** Needs an email service first (see below). Email transport now exists (`EmailService` / Resend, Fix D) — unblocked; just add the reset endpoint + token + email template.
- **Resolution:** Password-reset iteration ([iteration-password-reset-plus.md](iteration-password-reset-plus.md)) — mirrors
  email verification. `PasswordResetToken` (V59, crypto-random, 45-min TTL, single-use `usedAt`). `POST /api/auth/forgot`
  is anti-enumeration (always neutral 200, IP+email rate-limited); `POST /api/auth/reset` validates the token
  (bad/expired/used → 400 `INVALID_OR_EXPIRED_TOKEN`), sets the BCrypt hash, consumes the token, and **revokes every
  refresh token** (`revokeAllForUser` — a reset logs out all sessions). Resend `sendPasswordResetEmail`; both routes
  public; PWA `/forgot-password` + `/reset-password?token=`. `PasswordResetServiceTest` covers it.

### Email verification on register
- **Status:** RESOLVED
- **Since:** step 1
- **Context:** Anyone can register with any email; no proof of ownership. Fine for closed beta, blocks real billing later (people use throwaway emails).
- **Notes / options:** Soft model (register works immediately; banner + only share-link creation gated behind a verified email) via Resend.
- **Resolution:** Fix D — `User.emailVerified` + `EmailVerificationToken`, Resend `EmailService`, verify/resend endpoints, soft 403 `EMAIL_NOT_VERIFIED` gate on share; existing users migrated verified (V19). Verified live end-to-end (12 checks). PWA banner/page is a separate frontend task.

### Privacy policy: lawyer review + law №8153 readiness
- **Status:** OPEN
- **Since:** Privacy-policy iteration (2026-06-30)
- **Context:** The published `/privacy` policy + consent texts (ЗГОДА A registration,
  ЗГОДА B client-data, portal note C) were written in-house, not vetted by a lawyer.
  Ukraine's draft data-protection law №8153 will tighten consent requirements (explicit
  checkbox — which we now have).
- **Update (2026-12-18):** the public offer (`/oferta`, iteration-public-offer) joins it — same in-house draft,
  same review; check above all §7 refunds and §10 the liability cap against the consumer-protection law.
- **Notes / options:** Have a lawyer review the policy and consent wording before it
  carries real legal weight / before public launch. When №8153 takes effect, re-check
  the consent mechanics against it. The structure (explicit checkbox + stamps
  `consentedToPrivacyAt` / `acknowledgedClientDataAt`, controller/operator split) is
  already aligned; this is wording/coverage validation.
- **Update (2026-10-30):** admin broadcasts (V180) now send re-engagement letters to FREE masters, with an
  unsubscribe link in each. The policy does not mention them yet — add a line (what, how often, how to opt out).
- **Update (2026-10-31):** the Telegram bot (majster-bot, V211) — messages to it are stored by Telegram on its
  servers and by us as `inbox_entry.raw_text`; the policy needs a line on both, and on deleting them.
- **Update (2026-12-24):** Telegram gzips its key set unasked; `TelegramOidc.textOf` unpacks both answers (every
  sign-in was 401 until then). 2026-12-25: a break on OUR side of Telegram / Google sign-in (keys unread, an answer not parsed, no key
  fits, the endpoint down, our secret refused) now reaches Sentry via `SignInFailures` — once an hour per cause, no
  token or personal data; his own refusal (invalid_grant, a stale or forged token) does not.
- **Update (2026-12-22):** «Увійти через Telegram» (V244) — the policy now names the Telegram id, name and username
  we keep (no photo) and the bot's chat when he allowed it to write.

### English translation of the privacy policy texts
- **Status:** OPEN
- **Since:** Privacy-policy iteration (2026-06-30)
- **Context:** The `/privacy` page body is inline Ukrainian (product-language content,
  same pattern as the PDF/email/portal — see "Localization scope" above). The short
  consent UI strings are localized (uk+en), but the **policy document itself** has no
  English version.
- **Notes / options:** Translate the policy body when a non-Ukrainian audience is real
  (EU market). Ties into the broader "content documents still uk-only" item. Low
  priority until there's a non-uk user.

### PostHog: verify masking on a real recording
- **Status:** OPEN
- **Since:** PostHog iteration (2026-08-30); narrowed 2026-08-31 once the key went live
- **2026-11-02 (P-77):** replay now masks ALL text and opts out through `.ph-unmask`, so a new screen is safe by default.
  What this item asks is unchanged and more pressing: watch one real recording, and confirm the words are gone.
- **Context:** The deployment half is DONE — an EU (Frankfurt) project exists and
  `VITE_POSTHOG_KEY` is set on the **Cloudflare Pages** build of the PWA (not on the Railway
  backend, which was the first attempt and reads no `VITE_*` at all). Confirmed the only way
  that can be confirmed: the live bundle at `https://majstr.pro/assets/index-*.js` carries
  `posthogKey:"phc_…"` and the lazy chunk holding `rrweb` is served. What is NOT yet confirmed
  is the part no test can reach — that **masking actually applies in a real recording**.
- **Notes / options:** Open one own recording and check the `.ph-mask` containers (client card,
  profile requisites, the economy tab, payment rows, PDF previews) and every input. The options
  are nested inside `session_recording`; moved to the top level they are silently ignored, and
  nothing but a watched recording catches that — our test asserts the structure, not the effect.
  Sample rate is 1 (record everything) and only worth lowering near the 5k/month free tier.
  Two traps already paid for, both in `docs/iteration-posthog.md` §7: `VITE_*` is baked at BUILD
  time (setting the variable changes nothing without a redeploy), and a set-but-EMPTY
  `VITE_POSTHOG_REPLAY_SAMPLE_RATE` used to parse as `0` — replay silently off while events kept
  flowing. Fixed in `config.ts` + `src/lib/config.test.ts` (PWA 1.29.2); do not re-create that
  variable empty on any host.

### Referral source in the privacy policy
- **Status:** RESOLVED
- **Since:** Referral-attribution iteration (2026-07-02)
- **Context:** `users.referral_source` now stores an anonymized first-touch attribution
  (DIRECT / a partner code). When the privacy policy is next revised/published, it should
  mention that a registration source is recorded (anonymized, for partner accounting) —
  same spirit as the existing "technical data / anonymized usage analytics" line added for
  the upgrade tracking.
- **Notes / options:** One sentence in the `/privacy` page (data collected → "джерело
  реєстрації, знеособлено, для партнерського обліку"). Fold into the lawyer-review pass
  (see "Privacy policy: lawyer review").
- **Resolution:** PostHog iteration (2026-08-30) — the "Технічні дані" list on `/privacy` now
  names the registration source explicitly (partner link or ad channel, anonymized, for partner
  accounting). It stopped being optional in that iteration: `referral_source`/`utm_source` are
  now person properties on a third-party analytics service, so the same edit corrected the
  neighbouring line that used to promise usage statistics were "не передається стороннім".
  The lawyer-review pass is still its own OPEN item.

### Existing-user privacy consent (login modal)
- **Status:** RESOLVED
- **Since:** Privacy-policy iteration (2026-06-30)
- **Context:** Users who registered before the consent checkbox have
  `consented_to_privacy_at = NULL` (V32 is additive). Decided NOT to treat continued
  use as consent.
- **Resolution:** Privacy-policy iteration — `AppLayout` shows a one-time
  non-dismissable `PrivacyConsentModal` when `me.consentedToPrivacyAt == null`; agreeing
  calls `POST /api/profile/consent` and stamps it. New users are stamped at register.

### «Увійти через Telegram» — real phones before switching it on
- **Status:** OPEN
- **Since:** 2026-12-22 ([iteration-telegram-login.md](iteration-telegram-login.md))
- **Context:** shipped and switched on 2026-12-22 (PWA 1.116.0) — the phones are checked on the live site.
  Telegram's docs say nothing about in-app browsers or an installed PWA; the sign-in needs the starting tab's
  sessionStorage when Telegram sends it back.
- **Notes / options:** fill the iteration doc's phone table (Android Chrome, iPhone Safari, installed PWA on both,
  Facebook / Instagram / TikTok / Telegram in-app); hide the button where it fails, as Google's. Confirm whether
  the ID token carries `nonce` (checked only when present). Then switch on and add the «Що нового» point.

### Multi-factor auth / OAuth providers
- **Status:** DEFERRED
- **Since:** step 1
- **Context:** Not needed for v1; B2C contractor audience won't expect it. Revisit if first paying customer asks.

---

## Business logic

### Photos link — what it does not do yet
- **Status:** OPEN
- **Since:** 2026-12-01 (V231, iteration-photos-link)
- **Context:** the photos link shows what is marked «Показати клієнту» — project photos, «Чеки» photos and
  «Чеки обʼєкта». Kept to the one switch on purpose (no second selection to keep in step).
- **Notes / options:** (1) an act's own receipts appear only through their copy in «Фото → Чеки» (made when
  the master ticks «зберегти також у Фото»); the act's portal shows them anyway. (2) No «клієнт відкрив»
  signal and no DRAFT→SENT effect — the link changes no status. (3) Order is newest first; no manual
  order, no per-link selection (one link per object shows the same set). (4) The portal still shows only
  project photos, not «Чеки обʼєкта» — `project_receipt.visibility` is read by the photos link alone.
  (5) The estimate's share sheet still offers only «Копіювати» on a desktop; the photos sheet has
  Telegram · Viber · WhatsApp buttons — the owner may want the same there.
  Revisit any of these only on a master's ask.

### Voice notes in the Telegram bot (server speech-to-text)
- **Status:** RESOLVED — shipped 2026-11-16 (V213, backend `cb54357`): PRO + a 10-note FREE trial, OpenAI
  `gpt-4o-mini-transcribe`, audio never kept. Still the owner's: a valid `OPENAI_API_KEY` on Railway and the
  20–30 real voice-note quality check (`VOICE_MODEL=gpt-4o-transcribe` if it mishears).
- **Since:** 2026-10-31, majster-bot
- **Context:** the bot reads TEXT; a voice note gets a hint to use the keyboard microphone. Anthropic has no
  speech-to-text, so voice needs a second provider.
- **Notes / options:** OpenAI `gpt-4o-transcribe`/`-mini` is the shortest path (key + client exist; takes
  Telegram's ogg as is; a `prompt` with object names helps). Max 60 s, a per-day minutes budget, audio discarded
  after transcription, a privacy line, and a 20–30 real voice-note quality check first. Full analysis:
  docs/iteration-majster-bot.md «Voice later».

### «Виправ…» — correcting the last bot entry by text or voice
- **Status:** OPEN
- **Since:** 2026-11-16, majster-bot voice (owner's local test)
- **Context:** a master said «виправ клей Резіт на Церезіт CM 11» after a misheard voice note. Every message is a
  NEW entry, so the bot found nothing to file and the misheard row stayed. Today the fix is «↩️ Скасувати» and
  saying it again, or renaming the row in the app (a MANUAL shopping row is renamable since 1.83.1).
- **Notes / options:** the parse could return a CORRECT kind («replace X with Y» on the latest entry), applied
  through the record's own service like undo/move. About half a day with tests. Wait to see whether masters
  actually talk to it this way before building.

### Admin broadcasts through Telegram
- **Status:** DEFERRED (2026-11-26, iteration-master-contact)
- **Since:** 2026-11-26
- **Context:** V226 made the bot an OUTWARD channel (`MasterNotifier` → `TelegramNotifier`), but only for
  events about the master's own objects and plan. Admin broadcasts (V180, six segments) still go by email
  only.
- **Notes / options:** a broadcast through the bot would reach masters who never read email — but a bot
  that advertises gets blocked, and a block unlinks the chat (403 → `unlinkChat`), which also kills the
  signature notifications. If ever: opt-in per master, separate from «Сповіщення в Telegram», rare, and
  never on the same day as a reminder.

### Inbox parse budget and the bot's evening reminder
- **Status:** OPEN
- **Since:** 2026-10-31, majster-bot
- **Context:** `INBOX_PARSES_PER_DAY` = 60 per master is a guess, same for every plan. Nothing reminds a master
  of what waits in «Вхідні» except the home strip.
- **Notes / options:** retune from real use; an evening Telegram nudge («3 записи чекають») is ROADMAP-IDEAS §2.

### Version 1.0.0 — ships with the first paying user
- **Status:** RESOLVED (2026-07-31) — the first subscription was bought (299 ₴, monobank, CHECKOUT),
  so the milestone the version was waiting on has happened and the PWA went `0.47.0 → 1.0.0`.
  From here: minor = feature iteration, patch = fixes, same rhythm as before.
- **Since:** 2026-07-23 (user decision)
- **Context:** The product is functionally 1.0-ready (real masters on prod, self-serve PRO
  checkout, portal signing, offline, imports), but the user chose a business milestone over a
  technical one for the symbolic bump.
- **Notes / options:** Stay on `0.x` until the FIRST real payment lands; the next release after
  that becomes `1.0.0` (then minor = feature iteration, patch = fixes — same rhythm as now).
  The open-questions skill carries the same rule so it isn't forgotten at bump time.
- **Postscript worth keeping:** the payment landed and **the admin dashboard did not change**,
  because «Конверсія в платні» was `(PRO + TEAM) / total` — a plan-column metric that counts
  trials and admin grants as revenue. Fixed in the same iteration (see
  [iteration-first-subscription.md](iteration-first-subscription.md)). The general lesson: a
  business metric derived from a state that several non-business paths can set is not measuring
  the business.

### Exact FREE limit numbers + monetization model
- **Status:** OPEN
- **Since:** FREE-limits iteration (2026-06-13)
- **Context:** FREE is now capped at 2 projects + 3 estimates per project
  (`PlanConfig`); PRO/TEAM unlimited. The numbers are a first guess to close the
  unlimited-drafts abuse hole, not validated demand-side. Too tight frustrates
  trial users; too loose leaks the paid value.
- **Notes / options:** Validate with real contractors during the closed test;
  the numbers live in one place (`PlanConfig`) so they're cheap to retune.
  Revisit alongside billing/trial (a trial could lift the caps for N days
  instead of a hard FREE wall). Tie-in: plan-downgrade-with-over-limit-data.

### FREE estimate cap: delete→create loophole (concurrent vs lifetime)
- **Status:** RESOLVED 2026-11-28 (backend `a6f2340`) — shipped with the read-only objects: the cap counts
  `projects.estimates_created` (never decremented), still 3 (owner). See
  [iteration-read-only-objects.md](iteration-read-only-objects.md).
- **Since:** 2026-07-03
- **Context:** `LimitService.requireCanAddEstimate` counts **concurrent** estimates
  (`countByProjectId`), so a FREE user can delete an estimate to free a slot and
  create another — unbounded *throughput* per object (though they can never *hold*
  >3, and the 2-object cap — the real monetization gate — is untouched). By design
  today; flagged as a possible bypass.
- **Notes / options:** Severity is low (churn is mostly self-harm — you lose the old
  estimate to make a new one; the object cap still gates paid value). Options if we
  close it: a **lifetime** `estimates_created` counter per object (never decremented)
  with a slightly higher cap (~5) so honest deletes don't hurt but infinite churn is
  blocked; or a total per-account estimate cap; or accept the concurrent semantics.
  **Decided for now:** don't block — instead **monitor** it (admin shows per-object
  estimates created/deleted, so we can see if anyone actually churns) and revisit
  with the FREE-limit-numbers tuning above.
- **Update (2026-08-20):** the two caps are now asymmetric. The OBJECT cap moved to LIFETIME
  counting (V107 `users.lifetime_project_count`), so deleting an object no longer frees a slot,
  while the estimate cap still counts concurrently (`LimitService.java:78`, `countByProjectId`).
  Whatever gets decided here is now a decision about one remaining loophole, not two.

### Billing integration
- **Status:** RESOLVED — self-serve one-time PRO checkout (phase 1) + tokenized
  auto-renew (phase 2, V40) both shipped via monobank Acquiring. Real recurring charge
  works; grace + soft-downgrade job in place. Remaining follow-ups split into their own
  items below (card-update flow, T-3 push, offer wording) and the `subscription_status`
  machine stays deferred (the `plan` + `plan_expires_at` + `auto_renew` fields cover
  current needs).
- **Since:** step 4
- **Context:** Plan change today is admin-only manual via `PATCH /api/admin/users/{id}/plan`. Real customers need self-serve checkout + recurring billing.
- **Notes / options:** WayForPay or Fondy for UA market; Stripe if going international. Webhook-driven plan changes flowing through the same admin endpoint internally.
- **In progress (billing iteration, 2026-07-02):** Provider chosen **monobank Acquiring**
  after a fee/recurring comparison (1.3% vs WayForPay 2% vs LiqPay 2.75%; audience all
  bank with mono; monobank has a full recurring API for phase 2). **Phase 1 shipped
  (backend):** self-serve PRO checkout → monobank hosted page → signature-verified webhook
  grants **PRO for 30 days** (`plan_expires_at`), renew by a fresh checkout; a daily job
  soft-downgrades to FREE after a grace window. Admin-manual plan change still works and
  sets no expiry. Stripe ruled out (no UA-merchant payouts). See
  [iteration-billing-monobank.md](iteration-billing-monobank.md). **Still open:** tokenized
  **auto-renew** (phase 2), the PWA wiring (checkout button + return page), and an explicit
  `subscription_status` machine (ACTIVE/GRACE/EXPIRED, SPEC G1) — deferred with auto-renew.

### Auto-renew: change the saved card without a fresh checkout
- **Status:** OPEN
- **Since:** Auto-renew iteration (2026-07-05)
- **Context:** V40 stores one `card_token` per user, captured on the opt-in checkout. To
  swap a card today the master would disable auto-renew and go through checkout again with
  the box ticked (the success webhook then captures the new token). There's no in-app
  "update card" that keeps the subscription running.
- **Notes / options:** If monobank exposes a token-replace / re-verify flow (a zero/low
  amount verification invoice that only refreshes the wallet token), wire an "update card"
  button in the profile that reuses the existing `walletId` + success-webhook capture path
  without a real charge. The failed-payment email already links to `/profile`; that link
  would point here. Confirm the monobank capability before building; otherwise the
  checkout-again path is an acceptable fallback.
- **Update (2026-07-06):** the sibling case — a PRO master who upgraded **without** opting
  into auto-renew and later wants to enable it — now routes through checkout (auto-renew
  pre-checked; pays the next period, saves the card) in the profile "Підписка" section
  (`enableAutoRenewNoCardHint`). The **zero-charge verification invoice** is the shared
  future improvement for both this and the card-swap case — same monobank-capability
  question.
- **Update (2026-12-15, iteration-auto-renew-2 — status unchanged):** the capability exists — `invoice/create`
  with `paymentType: "verification"`, `amount: 0` and `saveCardData.saveCard: true` checks a card without
  charging it. Waits for tokenization to be switched on for the merchant (see «monobank card tokenization —
  switched on» below); the card then arrives through the same `walletData` path (`card_save`).
- **Decided for later (owner, 2026-12-15):** «давай поки без кнопки — але запиши на майбутнє». The shape agreed:
  ONLY for a master who already pays (PRO active, no card saved), quietly in Профіль → «Підписка», no pop-ups or
  banners; wording «Щоб не згадувати про оплату щомісяця. Збережемо картку — нічого не списуємо зараз. Перше
  списання 299 ₴ — <кінець оплаченого періоду>. Вимкнути — одним тапом тут же.»; a confirmation with that date
  after; the same flow as «Змінити картку» and as the target of «Не вдалося списати… оновіть картку». Needs a
  payment kind that never extends PRO (migration + CHECK), the endpoint, the profile button, tests. Concern the
  owner raised: a 0 ₴ card form may look like a trick to a new user — hence paying masters only. Unknown until
  tried: whether verification works via the monobank app / Apple Pay / Google Pay, and whether a bank shows
  «0 ₴ Majstr» on the statement. Revisit after a month of the box at checkout (admin: «З автопродовженням»).

### Auto-renew: push notification on T-3 in addition to email
- **Status:** RESOLVED 2026-12-15 ([iteration-auto-renew-2.md](iteration-auto-renew-2.md)) — `AutoRenewNotices`
  sends the T-3 reminder, «PRO продовжено», and the first/last failed charge through `MasterNotifier`
  (push + Telegram) beside the letter.
- **Since:** Auto-renew iteration (2026-07-05)
- **Context:** The T-3 renewal reminder is email-only (`sendRenewReminderEmail`). We
  already have a working Web Push channel (`PushService`, VAPID) used for sign/question
  events. Some masters may not watch email closely.
- **Notes / options:** Add a fail-soft `pushService.sendToUser` alongside the reminder
  email (same `renewReminderSentAt` dedup so it fires once per cycle), click-through to
  `/profile`. Cheap to add, reuses the existing push plumbing; deferred to keep the V40
  surface small. Consider only after we see whether email alone is enough.
- **Update (2026-08-03, trial iteration):** the pattern now exists next door and can be copied
  verbatim. `TrialReminderService` sends push **and** email daily over the last three days of a
  trial, stamped with `users.trial_reminder_sent_at`. It is deliberately a **separate `@Scheduled`
  bean** rather than a branch inside `AutoRenewService`: a bug in a reminder must not be able to
  reach a path that charges cards. Doing the same here means a third bean or a shared helper — not
  folding this into the charge job. Still OPEN because the auto-renew half was not touched.
- **Update (2026-11-26, V226 — status unchanged):** trial-ending and PRO-ending reminders now go through
  `MasterNotifier` (push + Telegram). The T-3 auto-renew reminder is still email-only; adding it is one
  `masterNotifier.notify(...)` beside the email.
- **Resolution (2026-12-15):** done in V243's iteration; the reminder stays inside `AutoRenewService` (the charge
  job now re-checks everything under a row lock, so a reminder bug cannot reach a charge).

### monobank card tokenization — switched on, live 48 h after 2026-12-15
- **Status:** RESOLVED 2026-12-17 — `BILLING_TOKENIZATION_ENABLED=true` on Railway; the owner's card payment
  (22:38) came back `card_save = PENDING`, the reconcile at 23:20 made it `SAVED` and turned auto-renew on.
- **Since:** 2026-12-15 ([iteration-auto-renew-2.md](iteration-auto-renew-2.md))
- **Context:** 4 of 7 payers ticked «Продовжувати автоматично», 0 cards saved: a prod invoice came back with
  no `walletData` at all — tokenization is off for a merchant by default. monobank's answer: it is on now;
  **paying in the monobank app never saves a card**, a card or Apple Pay / Google Pay does. The PWA says so
  under the box (`billing.autoRenewPayHow`), and a payment made in the app (`paymentInfo.paymentMethod =
  monobank`, no walletData) is closed FAILED at once with «оплатіть карткою, Apple Pay чи Google Pay» — no
  Sentry alarm, it is expected.
- **Notes / options:** after 2026-12-17 ~18:30 — monobank's own check: create an invoice with `saveCardData`
  and expect `invoiceId` + `pageUrl` with no error; then set `BILLING_TOKENIZATION_ENABLED=true` on Railway (no
  deploy) and make one real 299 ₴ payment BY CARD with the box; check `payments.card_save = 'SAVED'`, refund it
  in the monobank cabinet if wanted. The API has no field to hide the app button on the payment page.

### Auto-renew: recurring-charge clause in the public offer
- **Status:** RESOLVED 2026-12-18 — `majstr.pro/oferta` ([iteration-public-offer.md](iteration-public-offer.md)):
  §6 the recurring charge (sum, cadence, a day ahead, retries, T-3 notice, one-tap off), §7 refunds; linked under
  the pay button, at registration and in the footer. A draft — the lawyer review is the privacy-policy item.
- **Since:** Auto-renew iteration (2026-07-05)
- **Context:** There is no public offer / terms document yet (privacy policy exists). Once
  real recurring charges run against saved cards, the offer must state the recurring nature
  (amount, cadence, that the card is charged automatically, how to cancel) — a legal and
  card-scheme requirement for merchant-initiated payments.
- **Update (2026-12-15):** more pressing now — auto-renew is default-ON once tokenization is enabled
  (iteration-auto-renew-2). The owner deferred the wording; the pay button already says the cadence, the sum
  and where to switch it off.
- **Notes / options:** When the offer is drafted, add an auto-renewal clause: 299 ₴/month,
  charged automatically until cancelled, one-tap cancel in the profile, T-3 reminder. Link
  it from the checkout modal near the auto-renew checkbox. Tied to the broader
  "public launch legal docs" work, not standalone.

### Partner rev-share money math
- **Status:** OPEN
- **Since:** Referral-attribution iteration (2026-07-02)
- **Context:** `referral_source` attribution ships (first-touch DIRECT/LIGA/…), and the
  admin by-source report shows **counts** (registered / activated / PRO interest). The
  **money** layer is deliberately out of code until billing rev-share is decided.
- **Notes / options:** Once paid subscriptions are tracked (billing phase 1 shipped —
  `payments` + `plan_expires_at`), add a report joining paid LIGA users → revenue → the
  partner's share. **Format is a business decision, kept out of code:** recurring % per
  month of paying referred users vs a one-off bounty per first payment; and time-bounded
  (e.g. 12 months per user) vs lifetime. Write "приведений" (first-touch via link OR code)
  into the partner agreement. Decide the % *after* the survey + PRO tracking show
  conversion, not blind.

### Promo-code bonus (trial / discount)
- **Status:** OPEN
- **Since:** Referral-attribution iteration (2026-07-02)
- **Context:** A community promo code (e.g. LIGA) currently only **sets the referral
  source** — it grants no benefit to the master. There's deliberately no bonus yet
  because there are no tariffs/trial to discount.
- **Notes / options:** When billing has tariffs/trial, a valid code could grant a longer
  trial or a discount (place is already carved out — `partners` is data). That also makes
  masters actually type the code, sharpening LIGA attribution. Revisit with the trial-period
  item.

### Consolidated estimate rendered in SECTIONS, not a flat list
- **Status:** RESOLVED (2026-12-07, [iteration-consolidated-rooms.md](iteration-consolidated-rooms.md), V232)
  for the rendering half — a master asked for it: each source estimate is a ROOM of the rollup
  (`estimate_items.room`), and the editor, the PDF and the portal show room → works/materials → categories
  with «Разом по приміщенню» and the grand total. **Still open:** «%» lines are still FROZEN at
  consolidation; a live percent inside its own room (the sectioned math below) was not built.
- **Since:** Percent-provenance iteration (2026-08-07)
- **Context:** Consolidating estimates flattens every source's lines into one list, which is why a
  PERCENT line has to be FROZEN at copy time (V88/V92) — its base (a position, or the works/
  materials subtotal) no longer exists as a coherent thing once everything is merged, so
  re-measuring it live would silently give the client a discount he never signed. The freeze +
  provenance snapshot (`base_origin_label`) makes that honest, but the percent is still dead —
  it can never again respond to the estimate actually changing.
- **Notes / options:** The real fix is structural: render (and possibly store) the consolidated
  estimate as **sections, one per source estimate**, each with its own subtotal — a source's
  PERCENT line stays LIVE within its own section (POSITION/TOTAL bases are all still intact
  there), and the overall total sums the sections. This is the same shape masters already want in
  the object economy and portal (a panel per estimate + a grand total), so it likely isn't
  throwaway work. A real feature — sectioned estimates + sectioned math — not a tweak; deferred
  rather than folded into the provenance fix.

### Object economy: PLAN-margin (my price vs client price) on estimate positions
- **Status:** RESOLVED (2026-09-24, crew-margin iteration) — answered, but NOT by the second price
  column this note proposed. The duplicate-with-markup already records a cost price per line
  (`source_unit_price`, V85), so the margin is derived from data that exists instead of from a new
  nullable column every estimate would carry. The «critical isolation» demanded below is in place and
  is now enforced rather than assumed: no public DTO shares a line record with the owner's, and
  `PublicEstimateIsolationTest` walks all three public trees PLUS the estimate PDF model, with
  `crew` and `sourceunitprice` added to its forbidden list — neither name contained any of the five
  substrings it already looked for. What stays unbuilt is a cost price on an estimate that is NOT a
  duplicate; nobody has asked for it.
- **Since:** Object-economy iteration (2026-07-06)
- **Context:** v1 object economy is **fact** — real spend logged after the fact. The natural
  next step is **plan-margin**: a second (cost/my) price per estimate position alongside the
  client price, so the master sees the built-in margin *before* work starts.
- **Notes / options:** Add a cost price to `EstimateItem` (nullable). **Critical isolation:**
  the cost/second price must NEVER leak to the portal/PDF/share — same rule as economy (guard
  it in `PublicEstimateView`, extend `PublicEstimateIsolationTest`). Plan-margin vs the
  fact-based economy are two lenses on the same object; decide how they combine in the UI.
  Build after the fact-based economy proves used.

### Superseded (auto-reopened) estimate's history — no UI beyond "it's a draft now"
- **Status:** RESOLVED (2026-08-20) — the premise is gone twice over. The acts iteration stopped
  auto-reopening a superseded parent: it stays SIGNED with `count_in_economy = false`, so it is no
  longer "an ordinary DRAFT" whose past disappears. And UI does exist —
  `EstimateSummary.supersededByEstimateId` drives a named banner via `ProjectDetailPage` /
  `economyNote.ts` (with tests), and the panel itself lives on in Економіка. A full timeline view
  is still unbuilt and unrequested; raise it fresh if a master ever asks.
- **Since:** Economy-rework iteration (2026-08-09)
- **Context:** When a discount-duplicate supersedes its parent (V95 `superseded_by_estimate_id`),
  the parent just becomes an ordinary DRAFT with a one-time banner (Кошторис tab) that clears on
  edit/re-sign/dismiss. Once dismissed (or edited), there is no record anywhere that this DRAFT was
  once a signed deal that got replaced — no "history" view, no audit trail beyond
  `reopened_at`/`reopened_by` (which doesn't distinguish an owner-clicked reopen from a
  system-triggered supersede — both go through the same `applyReopen`, the latter with
  `reopenedBy = null`).
- **Notes / options:** Low priority — `reopened_by IS NULL` already lets an admin/DB query
  distinguish a system supersede from an owner reopen if ever needed. A dedicated "this estimate's
  history" UI (a timeline: created → signed → superseded by B → edited) would be a real feature,
  not a tweak; build if a master actually asks where their old signed price went.

### Object economy: "actually received from client" (payments/prepayments) line
- **Status:** RESOLVED (2026-08-07)
- **Since:** Object-economy iteration (2026-07-06)
- **Context:** Economy today is income (estimates) − expenses. A third line — **what the
  client actually paid** (prepayments / staged payments) — would show real cash flow, not
  just the contracted total.
- **Notes / options:** A `client_payments` journal per object (amount, date, note), mirroring
  `object_expenses`; economy then shows contracted vs received vs spent. Owner-only, same
  isolation. Defer until masters ask for cash-flow tracking.
- **Update (economy-rework, 2026-07-13):** cash-flow now IS shown — `received` = Σ deposits of
  the counted estimates, and the economy reports **cashBalance = received − spent** (NOT clamped;
  negative = master out of pocket) + **dueFromClient = contracted − received**. The remaining
  open part is a **multi-payment journal** (staged payments beyond the single `deposit_amount`):
  today the master edits the estimate's `depositAmount` to reflect total received so far. Build a
  `client_payments` ledger when masters need more than one payment line.
- **Resolution:** Payments-economy-portal iteration (V93,
  [iteration-payments-economy-portal.md](iteration-payments-economy-portal.md)) — `project_payment`
  is exactly that ledger: object-level, `amount`/`paidAmount`/`paidAt` kept separate (planned vs
  actual), derived status (PLANNED/PARTIAL/RECEIVED/OVERDUE). Economy's summary panel shows
  contracted/received/remaining + the full payment schedule, FREE-visible. Superseded the single
  `deposit_amount` entirely — see the next item.

### Object economy: income double-counted across estimates
- **Status:** RESOLVED
- **Since:** Object-economy iteration (2026-07-06)
- **Context:** Income summed ALL of an object's estimates (minus REJECTED), so variants
  (econom/premium), a consolidated estimate + its sources, and working drafts were all
  counted — 2–3× the real deal.
- **Resolution:** Economy-rework (2026-07-13) — `estimates.count_in_economy` flag (V51). Income =
  Σ flagged estimates only. Auto: sign → on; consolidate → consolidated on + sources off; drafts
  off; owner toggle `PATCH …/count-in-economy`. See [iteration-object-economy-rework.md](iteration-object-economy-rework.md).

### Estimate: deposit → balance (завдаток / залишок)
- **Status:** RESOLVED (2026-08-07)
- **Since:** Excel-example review (2026-07-10)
- **Context:** A real stretch-ceiling master's Excel estimate ends with Загальна вартість /
  Завдаток / Залишок. Majstr estimates show only the total — no prepayment or balance-due,
  which is how most trade deals actually run (deposit up front, balance on completion).
- **Notes / options:** v1 = a single nullable `deposit_amount` on `Estimate`; balance =
  `max(0, total − deposit)`, computed server-side. Shown on the estimate, the client
  **portal**, and the PDF (client-facing — deliberately NOT isolated). Editable while the
  estimate is editable (locked once SIGNED, like other fields). Distinct from the owner-side
  "actually received from client (prepayments)" journal above — that's a cash-flow ledger;
  this is one client-facing figure on the estimate. Open: whether the deposit later becomes
  the first entry of that payments journal.
- **Resolution:** Payments-economy-portal iteration (V93,
  [iteration-payments-economy-portal.md](iteration-payments-economy-portal.md)) — the deposit
  answer to "whether it becomes the first payments-journal entry" is yes: every
  `deposit_amount > 0` was data-migrated into a `project_payment` row, and the estimate no longer
  carries its own deposit/balance figure at all — money moved fully to the object level (client
  portal and PDF now read `project_payment`, not the estimate). `Estimate.depositAmount` stays in
  the schema unread, pending a column drop — see the next item.

### Object economy: profit rollup across all objects (dashboard)
- **Status:** RESOLVED (2026-09-17, «Мої гроші» V135; label corrected 2026-09-24). This item IS the
  object half of «Мої гроші»: the master asked for his own cash flow, not per object, and the answer
  unions what the app already records across all his objects (`payment_receipt` + `object_expenses`)
  with new off-object rows. Two departures from the note below: it is **not** PRO-gated (it ships
  FREE alongside the temp-free object economy), and the headline figure is **cash movement**, not
  profit — a master wanted «рух своїх коштів», with profit («Заробив») as one of three numbers.
  See [iteration-personal-cashflow.md](iteration-personal-cashflow.md).
- **Since:** Object-economy iteration (2026-07-06)
- **Context:** Per-object profit ships; a master will want a **total** — earnings across all
  objects for a month/year on the dashboard.
- **Notes / options:** Aggregate income−expenses over the owner's objects by period (watch the
  UTC month-boundary item). PRO-gated like the per-object view. Build once per-object economy
  is validated.

### Object economy: import expenses from Excel
- **Status:** OPEN
- **Since:** Object-economy iteration (2026-07-06)
- **Context:** Symmetry with the catalog price-list import — bulk-import an object's expenses
  from a spreadsheet, for a master who tracked them in Excel.
- **Notes / options:** Reuse the import parser (POI is already on the classpath), targeting
  `object_expenses` (amount/category/date columns) with the same review screen. Build on request.

### Object economy: photo of a receipt attached to an expense
- **Status:** OPEN — label corrected 2026-09-24: what was promoted here SHIPPED as V129 object
  receipts (photo mandatory, reimbursable by default), and what is left is a different question —
  an expense typed straight into the journal still has nowhere to attach a photo, and the money
  model around it is the parked «Прибуток/Витрати» item. Nobody is working on it. The master's ruling
  reframes it: a receipt from the shopping list is by DEFAULT money the client reimburses, not the
  master's cost, so the primary landing place is a **receivable in the visible half of the economy**,
  and an `ObjectExpense` is what the minority «це моя витрата» case produces. See
  [iteration-object-receipts.md](iteration-object-receipts.md).
- **Since:** Object-economy iteration (2026-07-06)
- **Context:** Attaching a receipt photo to an expense is a common bookkeeping want.
- **Notes / options:** Reuse `StorageService` (a `receipt_url` on `object_expense`), owner-only
  read like logos-but-private (ties into the "public file serving needs auth" open question).
  Build on request; not needed for the core profit view.
- **Update (2026-07-12):** the consolidated/receipts/photos iteration adds `project_photo`
  (owner-only private storage with an authenticated stream) and a **receipt** photo source
  linked to an estimate. That's a different flow (photo of a receipt whose LINES were parsed
  into an estimate, not an attachment on an `object_expense` row) — but if this want is built,
  it can reuse `project_photo`'s private-storage + auth-stream pattern (a `MANUAL`/expense
  variant or a `receipt_url` on `object_expense`).
- **Update (2026-08-21, act-receipts iteration — status unchanged, still OPEN):** act receipts
  (`work_act_receipts`, V110) now carry a photo AND post a MATERIALS/RECEIPT `ObjectExpense` on
  sign, so for materials billed through an act the photo-plus-expense pair exists in practice. The
  link is one-way, though: the expense row has no pointer back to the receipt's photo, and an
  expense logged directly in the journal still has nowhere to attach one. If this is picked up, the
  cheapest honest shape is now a nullable `object_expense.receipt_photo_key` plus a back-reference
  from the act-created rows, reusing the same private-storage + auth-stream path.
- **Update (2026-09-17, review item B-04 / V134 — status unchanged, still IN_PROGRESS):** one gap
  named in [iteration-object-receipts.md](iteration-object-receipts.md) §10 is CLOSED — «the
  receivable never closes» is no longer true *for the act route*. A paper billed on a signed act is
  stamped `project_receipt.billed_on_act_id` and leaves «клієнт відшкодовує», because the ADDENDUM
  moved that money into «За договором»; and it can no longer post a second MATERIALS expense beside
  the act's own. **What stays open is the rest of the money model**, and it is untouched: a
  receivable settled by a plain payment (not through an act) still has no «settled» state — the
  master's own constraint is that many do not route through acts at all («не все переводиться через
  акти, багато хто так не працює») — and `payment_receipt` still records no PURPOSE, so a material
  reimbursement lands on the works axis. The recommended direction is unchanged: give
  `payment_receipt` a purpose («за роботу» / «за матеріал»). **Nothing there is approved**, and the
  stated constraint that existing clients' figures must not change still holds — which is why V134
  backfills nothing and asserts that it moved no row.
- **Update (2026-09-17, personal-cashflow iteration — status unchanged, still IN_PROGRESS):** the
  purpose question got its FIRST HALF, deliberately small. V135 adds
  `payment_receipt.material_refund` and a matching flag on the new `cash_entry`: money the master
  marks as «повернення за матеріал» stays in the cash movement but leaves «Заробив», so a month is
  not inflated by material the client merely paid back. **It moves no object figure** — no economy
  query reads it, only the cash-flow screen does; that is the constraint above, honoured. What is
  still missing is the same thing: a payment entered from the OBJECT screen carries no purpose, so
  only what the master tags himself is distinguishable. A real `purpose` on `payment_receipt`
  (read by the object economy too) remains unapproved.
- **Update (2026-09-18, review item B-21 / V136 — status unchanged, still IN_PROGRESS):** the V134
  machinery above was silently reconciling the WRONG papers. A blank `fiscal_fn`/`fiscal_id` (`""`,
  not `NULL`) passed the `IS NOT NULL` lookups and keyed as the single string `"|"`, so two unrelated
  receipts with no code became twins: one was stamped `billed_on_act_id` and left «клієнт
  відшкодовує», and with `receipts_to_expenses` on its own-cost `object_expenses` row was deleted.
  Fixed at every layer (one `FiscalIdentity` helper, both request DTOs, both services, both
  `findIdentifiedByProjectId` queries) and V136 nulls the blanks already stored. **V136 reports
  rather than reverts** a row already settled against a SIGNED act, for the same reason V134 refuses
  to rescan signed acts — the `doc_hash` must keep verifying. The money model itself is still
  untouched. See [iteration-fix-m.md](iteration-fix-m.md).

### Master referral reward when the referrer is on admin-granted (dateless) PRO
- **Status:** OPEN
- **Since:** Master-referral iteration (2026-07-05)
- **Context:** The master→master reward grants the referrer 30 days PRO on the referred
  user's first payment. Three referrer states are handled: FREE → PRO+30d, PRO-with-date
  → +30d. But an **admin-granted PRO has no `plan_expires_at`** (never auto-downgraded) —
  stacking 30 days would *set* an expiry on an unlimited plan, which is wrong.
- **Notes / options:** For now the reward is **recorded in `referral_rewards`** (audit +
  "months earned" stat still count) but the **plan is not touched** — the referrer already
  has unlimited PRO, so there's nothing to extend. Open: what to actually give a dateless-PRO
  referrer instead — a credit ledger (banked days applied when/if they drop to a dated plan),
  a payout, or nothing. Decide when admin-PRO referrers actually occur (rare — mostly staff).
- **Update (2026-11-11, V199):** admins can now grant PRO for 1-3 months; such a grant HAS a date, so the reward stacks onto it. Only a grant made «без терміну» still hits this question.

### Two-sided referral bonus (perk for the referred master too)
- **Status:** OPEN
- **Since:** Master-referral iteration (2026-07-05)
- **Context:** v1 rewards only the **referrer** (30 days PRO for the invitee's first payment).
  A two-sided incentive — the **referred** master also gets something (e.g. −50 ₴ on the
  first month, or a few bonus days) — typically converts better (the invitee has a reason to
  act, not just the inviter).
- **Notes / options:** Adds pricing complexity (a per-user first-purchase discount → the
  server-side amount is no longer a flat constant; needs a discount/coupon concept). Deferred
  to keep v1's "amounts are a server constant" invariant. Revisit with the promo-code-bonus
  and trial items — they'd share a discount mechanism. Decide by conversion data.

### Recurring monobank charges vs the half-year tariff
- **Status:** OPEN
- **Since:** Master-referral + half-year iteration (2026-07-05)
- **Context:** The half-year tariff (1494 ₴ / 6 mo) was framed as the anti-churn weapon
  *while* there's no true recurring billing. Tokenized auto-renew (V40) already recharges the
  saved card, and this iteration makes it **period-matched** (a 6-month subscription
  auto-renews for 6 months), so the recurring gap is largely covered for opted-in users.
- **Notes / options:** Still open for masters who buy without auto-renew: the half-year
  invoice buys 6 months of "forget to renew" safety but eventually lapses. A monobank
  subscription/recurring product (vs our merchant-initiated token charge) could remove the
  scheduled-job machinery entirely; low urgency now that period-matched auto-renew + half-year
  both exist. Ties into the auto-renew "card-update flow" and "offer clause" items.
- **Update (annual tariff, 2026-07-26):** a **YEAR** tariff (2748 ₴ = 229 ₴/mo, V65) now sits
  above the half-year one and is period-matched by the same `AutoRenewService` path — so a
  no-auto-renew master can buy a full year of "forget to renew" safety. Urgency drops further;
  the open part is unchanged (a real monobank subscription product vs our token charge). See
  [iteration-annual-tariff.md](iteration-annual-tariff.md). **Note for the offer-clause item:**
  the public offer must now state THREE recurring cadences (monthly / 6-month / annual), not two.

### Plan downgrade with over-limit data
- **Status:** RESOLVED 2026-11-28 (backend `a6f2340`, PWA `b034a06`): on FREE only the first 2 objects ever made
  (plus the sample and a one-off paid object) change; the rest are view-only — open, share, PDF and money
  stay. Owner's decision, blocked at once on release. See
  [iteration-read-only-objects.md](iteration-read-only-objects.md).
- **Since:** step 4
- **Context:** PRO user with 7 active projects downgrades to FREE (limit 2). What happens? Today: nothing — limit only enforced on CREATE. They can edit / view existing 7 projects but can't make new ones until they delete down to 2.
- **Notes / options:** Either current "soft enforcement" is fine (UX-friendly), or block writes to over-limit resources too. Pick before billing lands.

### Trial period for PRO/TEAM
- **Status:** RESOLVED — a one-time self-serve PRO trial shipped. `User.trialStartedAt` records it
  (null = never taken), `BillingService` refuses a second claim with 409 `TRIAL_UNAVAILABLE`, and
  the daily `BillingExpiryService` downgrades the account when it ends while `trialStartedAt`
  stays set so it can't be claimed twice. The **grace period was later removed deliberately**
  (2026-07-26) — see the iteration doc; a trial that quietly kept working past its end was
  teaching the wrong thing about the paywall.
- **Since:** step 4
- **Context:** No trial concept. New user is FREE forever until manual upgrade.
- **Notes / options:** Add `trial_ends_at` to user; `FeatureGuard` / `LimitService` reads it before checking plan.

### One-off paid object (no subscription) — 149 ₴
- **Status:** RESOLVED — shipped 2026-11-17 in the agreed shape (V214–V215, backend `a3d2e5d`, PWA
  1.84.0 `82d9091`); see [iteration-one-off-object.md](iteration-one-off-object.md). The owner chose to
  build it straight away instead of first offering it to the closed group. Still open: no public offer
  (оферта) page states the one-off purchase and its refund rule.
- **Since:** 2026-11-17 (asked at the 2026-11-11 webinar: «Є можливість користуватися разово, без підписки?»)
- **Context:** FREE hits its paywall at the THIRD object (`MAX_PROJECTS` 2, lifetime, `PlanConfig`); almost
  every other feature is already FREE. A master who needs one estimate for one client has no way to pay
  except a monthly subscription.
- **Agreed shape (owner):**
  - At the object cap the PWA offers two doors: «Оформити PRO — 299 ₴/міс» and «Тільки цей обʼєкт — 149 ₴».
  - A paid object is permanent and gets PRO limits EXCEPT AI: estimates per object unlimited, 50 photos +
    50 receipt photos, logo on this object's PDFs (`BRANDED_PDF` scoped to the object). No sketch
    recognition, no bot voice (project import is hidden in the PWA anyway, `PROJECT_IMPORT_ENABLED=false`).
    Everything FREE has stays as on FREE.
  - After a second one-off payment in a month, suggest PRO (2 × 149 ≈ one month of PRO).
- **Notes / build sketch (~1–2 days + tests):** V214 — a paid flag on `projects` + a purpose on `payment`
  (`PRO` / `OBJECT_PASS`); reuse the monobank checkout and webhook checks (signature, exact kopiyka amount),
  only the grant differs; `LimitService.reserveProjectSlot` counts bought slots; estimate/photo limits read
  the object, `BRANDED_PDF` checks object or plan; PWA second button + billing return into the new object;
  offer wording (one-off purchase, refunds), FAQ, llms.txt, landing prices. Offline object create stays
  behind the over-limit gate (paying is online).
- **Next:** offer it to 2–3 masters of the closed PRO group before building.


### A designer's printed plan is still refused by «Розпізнати ескіз»
- **Status:** OPEN
- **Since:** 2026-12-01 (step 5 of iteration-sketch-walls-and-contour: a БТІ passport is now read)
- **Context:** `sheetKind` PRINTED_PLAN (a дизайн-проєкт sheet, millimetre chains, many sheets) is named and
  refused; the project-import conveyor it was meant for is switched off. A passport is read because each
  room carries its own sizes and printed area, which the system checks the floor against.
- **Notes / options:** read a designer's plan the same way — per room its two sizes + the underlined area,
  held by `areaCheck` — once a master brings real sheets to test on. Also: rooms interleaved by two
  imports before 2026-12-01 keep their order (drag to fix); no data migration planned.

### Estimate lines taken from measurements do not follow a later measurement change
- **Status:** OPEN — to ask the masters at lesson 2 (2026-12-01), the question is in its scenario.
- **Since:** 2026-11-30 (owner, preparing lesson 2: «чому ми отак зробили — виправили заміри — рядок
  кошторису сам не зміниться»)
- **Context:** «Взяти із замірів» stores the sum as a snapshot (`EstimateService.resolveQuantity`, at the
  line's save); the line keeps its refs, but editing a measurement later recalculates nothing. Deliberate:
  a SENT estimate is what the client saw, a SIGNED one is immutable, and the master may have rounded or
  added a margin by hand (the «Кількість змінена вручну» warning). Same rule as catalog prices.
- **Notes / options:** DRAFT — lines taken from measurements and not changed by hand recompute on a
  measurement change; SENT — a banner «заміри змінились — оновити кількості?» with one button; SIGNED —
  never. Decide after the masters' answer.

### Pay 149 ₴ to unlock ONE existing view-only object
- **Status:** RESOLVED 2026-11-28 (backend `a6f2340`, PWA `b034a06`) — owner: «таке робимо»: «Розблокувати →»
  on the banner, `checkout-object?unlock=`, `POST /api/projects/{id}/unlock`.
- **Since:** 2026-11-28, iteration-read-only-objects
- **Context:** past the first 2 FREE objects an object is view-only, and only PRO brings it back. The
  one-off purchase (V214) is spent by a CREATE only, so a lapsed master with one live job among his old
  objects has no small way to keep working on it.
- **Notes / options:** offer «Тільки цей обʼєкт — 149 ₴» on the view-only banner; the webhook (or the
  credit spend) stamps `paid_at` on THAT object, which `ObjectWriteGuard` already treats as writable. The
  owner's call.
### Team plan: actual multi-user workspaces
- **Status:** OPEN
- **Since:** step 4
- **Context:** `Plan.TEAM` exists in the enum but unlocks the same per-user features as PRO plus `AI_ASSISTANT`. No notion of a workspace shared between several users.
- **Notes / options:** Workspaces would need new entities (`Workspace`, `WorkspaceMember`) and ownership semantics on existing tables would shift from `owner_id (User)` to `workspace_id`. Big change; do not start until customers ask.
- **Demand so far (2026-11-12):** asked at the 2026-11-11 webinar (several masters on one object), by Ілля
  Гончар, and by a webinar attendee who wanted the CLIENT to edit the estimate. Nobody has been
  interviewed yet.
- **The owner's vision — HIS OWN JUDGEMENT, NOT VALIDATED WITH ANY USER (2026-11-12).** Recorded as a
  starting point for those conversations, not as a decision:
  - A **contractor** owns the object (a flat, a house) and keeps everything client-facing: the
    client, share links / portal, signatures, acts, the object's money.
  - Several **crews** work on it (painters, plasterers, electricians …). The contractor gives each
    crew ITS OWN estimate(s) as an entry point; a crew sees **only its own** and nothing else.
  - Either the contractor hands a ready estimate and the crew works to it, or the crew builds its
    own estimate(s) there.
  - All communication with the client goes through the contractor. A crew has **restricted
    rights** — e.g. cannot copy a share link or make acts; exactly what a crew sees is still open.
- **What already fits it:** crew vs client prices on the line (`source_unit_price`, V85, «Твоя
  націнка»; crew prices never reach the client) and positions filed by trade — so «the painters'
  estimate» cuts along a seam that exists. This is narrower than generic shared workspaces:
  per-estimate access for an invited crew account inside the contractor's object.
- **Questions to ask users before any design:** (1) who pays for a crew's account — free on the
  contractor's invite, or its own plan (sets TEAM's price); (2) does a crew need its OWN act toward
  the contractor («I did this much, pay me»), a different document from the contractor's act to the
  client; (3) what a crew records — done work only, or also materials, receipts, photos; (4) a crew
  edits after the client signed the contractor's version — who approves; (5) does one crew work for
  several contractors (one crew account seeing objects of different owners — shapes the whole
  access model). (1), (2) and (5) decide how big the step is.

### Material metrics per object (concrete / brick / rebar totals)
- **Status:** OPEN
- **Since:** Builder-trade iteration (2026-06-13)
- **Context:** A builder wants to see "how much concrete / brick / rebar went into
  an object". Idea only — needs the master to clarify the exact want before building.
- **Notes / options:** Open questions to resolve with the master: per-**estimate**
  or per-**object** (all its estimates)? **plan** (what's in the estimate) or
  **actual** (what was really used)? does the system compute the need (tech cards)
  or does the master enter it? Likely simplest first cut: sum MATERIAL items across
  an object's estimates, grouped by name+unit (e.g. "Бетон — 14 м³") — the data
  already exists, no new entry. But confirm the concrete want first.

### Market-price updates for existing catalog items
- **Status:** RESOLVED (status corrected 2026-09-24) — shipped exactly in the shape described
  below: `catalog_update_notices` is a QUEUE (V94) whose `PRICE_DRIFT` kind carries old→new, and
  **`acceptUpdateNotice` is the only door that ever writes a master's `default_price`** — per item,
  opt-in, and only while his price still equals the notice's `old_price`, so nothing is silently
  overwritten. A price migration (V120) queues notices and writes nothing. The live supplier-price
  feed is a different, unbuilt idea and lives in SPEC G.
- **Since:** Default-catalog iteration (2026-06-22)
- **Context:** The default-catalog versioning ("Add new from library") only ever
  **adds new** items — it deliberately never touches the price or name of an item
  the master already owns (their data is sacred). But the default catalog also
  carries orientative market `suggested_price` hints, and Ukrainian prices drift
  fast. A master might want to know "the reference price for X moved 1200→1500 —
  update mine?" without us silently overwriting what they set.
- **Notes / options:** This is **opt-in, per-item, with a clear diff** — never a
  bulk overwrite. Possible shape: a future catalog version bumps a template's
  `suggested_price`; the master sees a "prices changed for N of your items" review
  list (old→new) and ticks which to accept. Needs a way to tell "master set this
  price deliberately" from "still on the default" (e.g. a `priceFromTemplate` flag
  or compare-to-template-at-sync). Ties into the bigger **material-price feed**
  idea in SPEC G (pulling live prices from the master's supplier). Confirm the
  want before building — many masters price by gut and won't want nagging.
- **Update (V31, 2026-06-28):** The *empty*-price gap in the **default** catalog
  is now closed — V31 filled all 355 previously-zero `suggested_price` hints
  (rabotniki.ua market rates, fuzzy-matched within trade, estimated by unit where
  no direct match), so a fresh master now sees a real hint on every default
  position. This is **only the default catalog**; the open part here is unchanged:
  syncing a *moved* price into a master's **already-owned** `catalog_items`
  (still never touched — their edits are sacred). See
  [iteration-catalog-enrichment.md](iteration-catalog-enrichment.md).
- **Update (admin catalog editor, 2026-07-01):** an admin can now *edit* a default
  catalog position's price/name from the panel (`AdminCatalogTemplateService.update`).
- **In progress (community-prices iteration, 2026-08-07):** this is being answered now, but by
  crowd-median rather than a single template-version bump — see
  [iteration-community-prices.md](iteration-community-prices.md). A weekly job aggregates a
  two-level median (per-master, then across masters, min 3 masters) off masters' actual
  ESTIMATE lines (not their catalog, which drifts less), producing PRICE_DRIFT admin candidates.
  Admin applies by hand (never auto); the master gets a notice naming old→new price, and only if
  their own LIBRARY-sourced item still equals the OLD price (self-edited prices stay untouched —
  same golden rule as everywhere else). Their own catalog price only actually changes when THEY
  click «Прийняти» on the notice — apply-time only updates the shared template + queues notices.
  Confirmed with the user: this deliberately keeps the sacred-data model — an edit
  reaches only NEW registrations; masters who already copied the item keep their
  copy. A newly *created* default does reach everyone (stamped at the next version →
  "Add new from library"). So the open part is now precisely: pushing an *edited*
  price into masters who **already own** the item — still the opt-in "prices changed,
  accept?" review, unbuilt. See [iteration-admin-catalog-editor.md](iteration-admin-catalog-editor.md).

### Community prices: auto-applying high-confidence drifts
- **Status:** OPEN
- **Since:** Community-prices iteration (2026-08-07)
- **Context:** Every PRICE_DRIFT candidate today requires an admin's manual "Застосувати" click,
  regardless of how strong the signal is. A position with 40 masters agreeing within a tight
  spread is a very different confidence level from one that just clears the N≥3 floor.
- **Notes / options:** Phase 2 idea: auto-apply candidates above a confidence threshold (large N,
  small IQR-relative spread) without a human step, reserving manual review for the ambiguous
  middle. Needs the threshold tuned against real weekly runs first — don't guess it from theory.
  Ties into the notice flow being solid before trusting it to fire unsupervised weekly.

### Community prices: one national median ignores regional cost differences
- **Status:** OPEN
- **Since:** Community-prices iteration (2026-08-07)
- **Context:** The aggregate is one median across every master in the country. A Kyiv price and a
  price in a small town are not the same market, and the median (softer than a mean, but still
  one number) can't represent both.
- **Notes / options:** No location signal exists on `estimate_items`/`User` to segment by today.
  If this becomes a real complaint, the natural axis is the master's own city/region (already
  captured nowhere — would need its own decision on where that data comes from). Low priority
  until masters actually push back on a proposed price as "wrong for my area."
- **Update (2026-11-23, V219 — status unchanged):** the master's oblast is now collected
  (`users.region`, [iteration-regions.md](iteration-regions.md)); nothing reads it yet. Next: answers per
  oblast in the admin, then a per-region median with the national one as the fallback.
- **Update (2026-11-24 — status unchanged):** the owner wants a new master's catalog in his oblast's
  prices, and a viewer of another oblast's prices (a master's request). Plan, three-level resolution
  (position × oblast → oblast index → national), order of work and the owner's pending decisions:
  [plan-regional-prices.md](plan-regional-prices.md).
- **Update (2026-11-24, V222 + V223 — status unchanged):** step 1 built — oblast medians, a country
  baseline (one vote per oblast, so masters clustering in Kyiv/Lviv do not set «the country») and oblast
  factors computed weekly, shown in the admin only; the oblast asked at «Чим займаєтесь?». Recipe:
  the plan's «How it is computed».
- **Update (2026-11-24 — status unchanged):** masters also want MARKET prices from other sites/apps
  inside Majstr («все в одному місці»). Options (links out, our own multi-source «від–до» range,
  partnerships) and the questions for the owner's training: plan-regional-prices.md «Market prices
  from other sources». Waits for the masters' answers. Next: read the real per-oblast
  figures, then decide FREE/PRO and the threshold for the viewer (step 2).
- **Update (2026-11-25 — status unchanged):** the price hint is built and FREE — «Ринок, <область>: ~N ₴»
  under the price field (oblast median → baseline × factor → library price), «Порівняти ↗» opens a
  web search of rabotniki.ua; no live fetching from other sites. Owner decided: threshold 3 masters
  for any oblast; the other-oblast viewer is PRO and still to build (step 2).
- **Update (2026-11-25, PWA 1.93.0 — status unchanged):** step 2 built — catalog tab «По областях» (PRO):
  for each work in his catalog his price, the chosen oblast's (median or «орієнтовно») and the country's.
  Left: regional seeding for new masters and the «оновити N позицій» notice (step 3), the object's own
  oblast (step 4), and taking a price from the viewer into his catalog if masters ask.
- **Update (2026-11-26, V225 + PWA 1.93.1 — status unchanged):** owner decided — the medians read the
  master's catalog too: a price he typed, edited or imported (`catalog_items.own_price`), beside his
  estimate lines (unsigned ones were always in; only REJECTED is out). A library price he never touched
  stays out. «Порівняти» now offers four sites (rabotniki, kabanchik, budver, OLX). Our own multi-source
  range «від–до» (plan, option 2) — later, once someone collects the prices.
  Same day: «Порівняти» stands under every work, our figure or not; an old library wording (a master's
  kept copy after V167-style merges, old lines) counts as the wording it became in both weekly runs and
  gets the new wording's figures in the hint and «Ціни по областях» (`catalog_renamed_position`); the
  «З цінами області» chip now hides rows the server sent without a level (JSON `non_null`).
  Also: only estimates made in the last 6 months count (catalog prices always); the hint's «По країні»
  is the country baseline first, the library only without one — one figure with «По областях».
  Owner decided: markup/discount copies do NOT count (one master's earning; the base prices do).
  Still open: a master's prices all go to his own oblast wherever the object is (step 4); a markup
  typed into the lines by hand cannot be told apart.

### Community prices: custom (master-invented) trades' positions
- **Status:** OPEN
- **Since:** Community-prices iteration (2026-08-07)
- **Context:** The aggregation reads every non-REJECTED WORK line regardless of which trade
  (system or custom) it came from — a position under a master's own custom trade contributes to
  the median exactly like any other. That's fine for the price-drift/new-position math itself, but
  it means a position several masters priced under DIFFERENT custom trades (no shared reference
  catalog by design — see "Custom trades: promote a popular one to a real system trade") could in
  principle surface as a NEW_POSITION candidate and get promoted straight into the shared
  defaults, which would be the wrong move — a custom-trade pattern should be a signal to consider
  adding a real SYSTEM trade, not a shortcut around that decision.
- **Notes / options:** Not yet a problem in practice (promote is still a manual admin action with
  full visibility into the candidate), but worth flagging explicitly before this queue is ever
  auto-applied (see the item above). If it becomes a real issue, exclude custom-trade-sourced
  `catalog_items`/`estimate_items` from the NEW_POSITION half of the aggregate, or surface the
  originating trade on the candidate so an admin sees "these masters all filed this under their
  own invented trade" and treats it as the promote-a-system-trade signal it actually is.

### Community prices: materials are explicitly out of scope
- **Status:** OPEN
- **Since:** Community-prices iteration (2026-08-07)
- **Context:** The aggregation is WORK-only by design — a material's honest price comes from a
  receipt (what the master actually paid), not from what other masters wrote on an estimate line
  (markup, guesswork, or a stale catalog copy all pollute that signal in ways a work line's labour
  price doesn't).
- **Notes / options:** Same underlying question as the existing "How materials come back after
  V81" item's option (c) — per-master learned materials built from receipt-import data would be
  the honest version of "crowd-sourced material prices," but it's a different data source (receipt
  OCR, not estimate lines) and a different aggregate. Not started; tracked there, cross-linked
  here so the two don't drift into contradictory answers if picked up separately.

### Estimate templates (typical work sets per object type)
- **Status:** RESOLVED (status corrected 2026-09-24 — shipped long before, the label never moved).
  Bundles ship as system defaults and own templates, an estimate can be built from SEVERAL at once
  with only the ticked positions (`ApplyTemplatesRequest`), a default FORKS ON WRITE (V113
  `template_default_override`), a bundle can be born empty, and the picker is a trade tree. What
  the note below calls "the next stage" is the feature as it stands.
- **Since:** Default-catalog iteration (2026-06-22) — flagged as "next stage"
- **Context:** The catalog is a flat library of individual positions. The next
  level up is a **template estimate**: a ready set of works/materials for a typical
  job ("bathroom renovation 4 m²", "studio electrical rough-in") that the master
  drops into a project and tweaks, instead of assembling line-by-line every time.
- **Notes / options:** Distinct from `CatalogTemplate` (single positions) — this is
  a *bundle* (ordered items + default quantities, possibly parametrised by area).
  Open: global defaults vs master's own saved templates vs both? Parametrise by
  m²/units or fixed? Likely a new `EstimateTemplate` + `EstimateTemplateItem`
  (mirrors Estimate/EstimateItem) and a "create estimate from template" action.
- **In progress:** Estimate-templates iteration (docs/iteration-estimate-templates.md).
  Decided for v1: BOTH default (88 system templates, `is_default=true`, `owner=null`)
  AND master-owned ("save current estimate as template"). Quantities stored **empty**
  (the master fills per object). Prices **not** stored — substituted from the
  master's own catalog by name match at apply-time (empty if no match). Single
  `trade` per template (nullable = general). The two sub-decisions below are
  carved out as their own open questions.
- **Update (V31, 2026-06-28):** Defaults expanded 88→**102** templates: every
  existing bundle grew to ~5 positions (was ~3.8), plus ~14 new bundles
  (venetian plaster, premium boiler room, suspended ceiling, parquet sanding,
  PVC-membrane roof, …). Master-owned templates are now editable position-by-
  position (add/remove), not just renamable. See
  [iteration-catalog-enrichment.md](iteration-catalog-enrichment.md).
- **Update (template sequences + CRUD, V112/V113, 2026-08-22 — status unchanged):** the shape of a
  default bundle got a rule, and templates became fully editable. The 21 PAINTER defaults collapsed
  into **3 ordered sequences** — a bundle is a SEQUENCE (what follows what), not a set, and a
  3-position bundle is not worth applying at all; see
  [architecture.md](architecture.md) → *A default bundle is a SEQUENCE, not a set*. Editing now
  covers a **system default** too: `EstimateTemplateService.resolveWritable` forks the shared row
  into the master's own copy on the first write, delete-on-a-default is a per-master hide
  (`template_default_override`, V113, undone by `POST /api/estimate-templates/restore-defaults`),
  and positions are drag-reordered via a declarative whole-order request. See
  [iteration-template-sequences-and-crud.md](iteration-template-sequences-and-crud.md).

### Typical (pre-filled) quantities in default estimate templates
- **Status:** OPEN
- **Since:** Estimate-templates iteration (2026-06-22)
- **Context:** Default templates ship with **empty** quantities — the master fills
  them per object (every job has a different m²/count). But a "typical" quantity
  (e.g. a standard 4 m² bathroom) could speed the common case, at the cost of
  masters who'd forget to correct a wrong pre-fill and send a bad estimate.
- **Notes / options:** Empty is the safe v1 (no wrong number ever leaves). If
  masters ask for pre-fills: add an optional `default_quantity` to template items,
  possibly parametrised by a per-template "area" input (quantity = area × factor).
  Revisit after real use — empty-first avoids the silent-wrong-number risk.

### Measurement → quantity calculator on estimate lines
- **Status:** RESOLVED (status corrected 2026-09-24) — `MeasureCalculator.tsx`, wired into
  `ItemForm`, is the v1 described below: area / length / openings computed on the quantity field,
  dimensions not persisted. The stored-breakdown want was met separately by Заміри (V46).
- **Since:** Excel-example review (2026-07-10)
- **Context:** The same master's Excel auto-computes area from side lengths
  (5.31 × 3.69 → 19.59 m²) and multiplies by the m² rate. Majstr requires the master to
  pre-compute the quantity and type it in — but masters measure sides, not areas.
- **Notes / options:** v1 = **frontend-only** helper on the quantity field: area
  (д×ш → м²), length/perimeter (→ м.пог), minus openings (прорізи: ш×в×к-ть); the result is
  written into the existing `quantity` field. Dimensions are **not persisted** (empty-first,
  no silent-wrong-number — same discipline as template quantities above). If masters later
  want the breakdown stored/editable, add dimension fields to `EstimateItem` then. No backend
  change for v1.
- **Update (Object-measurements iteration, 2026-07-11):** the "stored/editable breakdown" want
  is now met at the **object** level — Заміри (`measurement_room`/`measurement_item`, V46) persist
  the entered dimensions (payload) and are substituted into line quantities via "Вибрати з
  замірів". This single-line calculator stays as the quick per-line helper (unchanged, надбудова).

### Object measurements: complex shapes (mansard / triangle / cut corner) in SURFACE
- **Status:** RESOLVED (status corrected 2026-09-24) — the surface-shapes iteration shipped it:
  `src/lib/shapes.ts` holds the geometry (rectangle / trapezoid / mansard ×2 / triangle ×2 / cut
  corner, area via the shoelace formula) shared by BOTH the single-line calculator and the SURFACE
  editor, each shape with its SVG diagram. Arbitrary contours and circular forms stay their own
  OPEN items below.
- **Since:** Object-measurements iteration (2026-07-11)
- **Context:** SURFACE is Σ(д×ш) − прорізи (like the single-line calculator). Rooms with a
  mansard, triangular gable, or cut corner need a shape calculator with figures.
- **Notes / options:** Add a figures calculator (rectangle/triangle/trapezoid with a formula
  hint) into the SURFACE editor when demand is confirmed — most jobs are "периметр × висота −
  проєми". The standalone figure calculator built earlier can be grafted in then.
  (Duplicate copies of this item and the three below were merged into one each on 2026-07-16.)
- **In progress (Surface-shapes iteration, 2026-07-16):** demand confirmed — taken up in
  [iteration-surface-shapes.md](iteration-surface-shapes.md). A SURFACE plane becomes
  `{shape, mode?, unit, values}` (rectangle / trapezoid / mansard ×2 modes / triangle ×2 modes /
  cut corner), each with an SVG diagram whose letters are the input fields; surface = Σ planes −
  Σ openings. Geometry is grafted from the standalone reference calculator
  (`C:\Work\prompts\area-calculator.jsx`) into a shared module used by BOTH the single-line
  calculator and the measurements SURFACE editor. Area via the **shoelace formula** over built
  vertices (no per-shape formulas) — ported to the backend too, since the server stays the source
  of truth for `result`. Legacy `{l, w}` planes read as rectangles (no migration).

### Object measurements: LIVE link (re-measure → prompt to update the estimate)
- **Status:** DEFERRED
- **Since:** Object-measurements iteration (2026-07-11)
- **Context:** v1 is **selection memory** only — a line stores which elements it summed
  (`measurement_refs`), but changing a measurement does NOT auto-update lines that used it.
- **Notes / options:** A live link (re-measured a room → banner "N lines use this — update?")
  would be convenient but risks silently changing signed/sent sums. Keep memory-only until asked;
  if built, gate it behind reopen/re-sign like every other edit to a SIGNED estimate.

### Object measurements: rooms as templates (typical bathroom)
- **Status:** OPEN
- **Since:** Object-measurements iteration (2026-07-11)
- **Context:** A master measures similar rooms repeatedly (a "typical bathroom": ceiling +
  walls + reveal). A room template would seed the elements to re-measure.
- **Notes / options:** A saved room template (element skeleton, empty dimensions — same
  empty-first discipline as estimate templates) dropped into an object. Build on feedback.

### Object measurements: mixing different units into one line — forbidden
- **Status:** RESOLVED (by design)
- **Since:** Object-measurements iteration (2026-07-11)
- **Context:** Could a line sum m² AND м.пог elements? No.
- **Resolution:** Deliberately disallowed — the "Вибрати з замірів" picker filters to the line's
  unit, and `MeasurementService.sumForRefs` rejects a unit mismatch (400 `unit-mismatch`). A line
  has one unit; mixing metres and square-metres into one quantity is meaningless.

### Surface shapes: real camera photo of the wall with dimension labels on top
- **Status:** IN_PROGRESS (2026-12-03) — step 1 built as a BETA: «Розмітка на фото» (V233 + V234 follow-ups, PWA 1.101.0) —
  sizes, openings, numbered points, labels and the «Приховані роботи» stamp drawn over an object photo, the
  composite shown to the client; 2026-12-07 «Траса», «В кошторис з фото» and «В обміри» (PWA only). Not
  committed yet at the time of writing. See [iteration-photo-markup.md](iteration-photo-markup.md) and the
  follow-ups below.
- **Since:** Surface-shapes iteration (2026-07-16)
- **Context:** The shapes iteration draws **schematic SVG diagrams** (letters = input fields) —
  deliberately NOT a camera photo. A master might instead want to snap the actual wall and label
  the measured sides on the picture.
- **Notes / options:** Different feature entirely — camera access, image storage, per-photo
  annotation overlay. Would reuse the private-photo plumbing (`project_photo`, authenticated
  stream) from the consolidated/receipts/photos iteration. Build only if masters ask; the drawn
  schema is what removes the "which side is which" confusion, and it costs no storage.

### Surface shapes: L-shaped / arbitrary contours via vertex entry
- **Status:** IN_PROGRESS (2026-11-30) — «Контур по сторонах» (`poly`) built: an orthogonal contour walked
  side by side, arrows for directions, a closure check; the sketch returns it for complex rooms. Pushed
  2026-11-30 (`97e7bc4`, PWA `871228c`). Arbitrary angles stay open. See
  [iteration-sketch-walls-and-contour.md](iteration-sketch-walls-and-contour.md).
- **Since:** Surface-shapes iteration (2026-07-16)
- **Context:** The five shapes cover the common cases. An L-shaped room or a bay window still has
  to be split into several planes by hand (which the "surface = Σ planes" model supports).
- **Notes / options:** The shoelace engine already computes ANY polygon from vertices, so an
  "enter the contour" mode is cheap on the math side — the cost is UI (a vertex editor is hard on
  a phone) and it fights SPEC §G2's "don't model complex geometry automatically". Splitting into
  simple planes stays the recommended path. Revisit on feedback.

### Surface shapes: circular / arched forms
- **Status:** OPEN
- **Since:** Surface-shapes iteration (2026-07-16)
- **Context:** Arches, round windows and semicircular niches aren't expressible — shoelace works
  on straight-edged polygons only.
- **Notes / options:** Either add dedicated formulas (circle/segment/arch = rectangle + half-
  ellipse) outside the shoelace path, or approximate the curve with many vertices (shoelace then
  works unchanged, error negligible at ~64 segments). Rare in finishing work; wait for a real ask.

### Estimate templates spanning multiple trades
- **Status:** OPEN
- **Since:** Estimate-templates iteration (2026-06-22)
- **Context:** v1 ties each template to a single `trade` (nullable = general) for
  the relevance filter — matches the 88 defaults, each grouped under one trade. A
  full-flat "квартира під ключ" template would legitimately span tiling + plumbing
  + electrical + painting, which a single-trade field can't express.
- **Notes / options:** Either a `Set<Trade>` on `EstimateTemplate` (filter shows it
  if ANY trade matches the master) or a dedicated `GENERAL`/multi tag. Cheap to
  migrate later (single → set). Defer until a real cross-trade default is authored;
  single-trade covers every current default.
- **Update (tetris templates, V50, 2026-07-13):** the 23 tetris section-templates ship with
  **best-guess trades** (per section) — the master will fine-tune them (e.g. ГІДРОІЗОЛЯЦІЯ,
  ЗВУКОІЗОЛЯЦІЯ are debatable) via the admin catalog/template editor, or a follow-up migration.
  A single-trade tag still covers all 23. Not blocking.
- **Update (multi-template selection, 2026-07-31):** the motivating case — "квартира під ключ"
  spanning several trades — is now **reachable without changing the data model**: an estimate can
  be built from SEVERAL bundles at once
  (`POST /api/projects/{id}/estimates/from-templates?ids=a,b,c`), deduplicated by name, so a
  master picks tiling + plumbing + electrical bundles and gets one estimate. That is arguably
  better than a cross-trade template: the master chooses which trades this particular flat needs,
  instead of us guessing a fixed combination. **What stays open** is only the *filter* question —
  a single-trade tag still decides which bundles are offered to whom. Lower priority than before.

### Tetris default catalog: punctuation-stripped names + market-price gap
- **Status:** OPEN — **but only the PRICE half now.** The names/duplicates half was fixed by
  V70–V73 (2026-07-26): the stripped-punctuation rows were exactly why V50's
  "punctuation-insensitive" dedupe could not see what it was duplicating, so one work ended up
  sold under two names with big and small templates pointing at different rows. V71 collapses
  those groups (highest price wins, as V49 did), V72 breaks up the four categories that only
  repeated the trade name, and V73 carries both into catalogs masters already hold. Created
  estimates were deliberately untouched — line items are snapshots with no FK. Guarded by
  `SeedCatalogInvariantsIntegrationTest` + `CatalogCleanupOnLegacyDataIntegrationTest`.
  **What remains open:** whether the pre-existing positions ever get the master's own market
  prices, which is still the opt-in-diff question below, never a silent overwrite.
- **Since:** Tetris-templates iteration (2026-07-13)
- **Context:** The existing default catalog (V27) was seeded from the same tetris source with
  **punctuation stripped** from names, so V50 had to reference those canonical (uglier) names in
  templates for price resolution and add only the 201 net-new positions. The 355 pre-existing
  positions keep their V31 prices, not the master's tetris prices (data-sacred).
- **Notes / options:** If we later want the nicer-punctuated names or the master's exact prices on
  the pre-existing 355, that's the broader "market-price updates for existing catalog items"
  opt-in-diff work (see that item) — never a silent overwrite. Low priority; templates resolve and
  read fine today.
- **Update (tiling rebuild, V82–V84, 2026-07-31):** for **TILING this item is moot** — the whole
  trade was replaced rather than repaired (167 works, 11 categories, sourced from a real published
  price list), so no tetris-era wording or price survives there. The other trades still carry the
  pre-rebuild catalogs, so the item stays OPEN for them. Note the rebuild also demonstrated the
  answer to the "silent overwrite" worry: a master's LIBRARY row is only removed if its price still
  equals what WE shipped, and they are told what changed
  (`catalog_update_notices`). See [iteration-tiling-catalog-rebuild.md](iteration-tiling-catalog-rebuild.md).

### Rebuild the remaining trades' catalogs the way tiling was rebuilt
- **Status:** OPEN — PAINTER done (differently than planned, see update below); other trades remain.
- **Since:** Tiling-catalog rebuild (2026-07-31)
- **Context:** V82–V84 replaced the tiling catalog with 167 works read off a real published price
  list, and the exercise surfaced **10 positions no published list carries** — carrying, rubbish
  removal, covering with film, cleaning up, the warranty callout, measuring and drawing the layout.
  Those generalise: every trade carries rubbish away. The user called this out explicitly as
  reusable ("за тих 10 позицій це класна знахідка і вона нам пригодиться по інших трейдах").
- **Notes / options:** Per trade, the same four steps — find a real price list, rebuild the
  catalog at a new `added_in_version`, push to existing masters with a notice, rewrite the
  bundles. The machinery now exists and is tested; what does not exist is a vetted source per
  trade. Open sub-question: whether the "always-billed four" belong in **every** trade's bundles
  or only tiling's.
- **Convention to carry:** categories are **sentence case** («Підготовчі роботи»), never the source
  price list's CAPS, and never a repeat of the trade name.
  `SeedCatalogInvariantsIntegrationTest` enforces both — a rebuilt trade that imports a supplier's
  capitalisation verbatim will fail the build, which is the intended outcome.
- **Update (painter rework, V96–V98, 2026-08-10):** PAINTER's live catalog turned out to already
  hold 152 real, mostly non-zero-priced positions across 16 categories the new source didn't
  mention — a literal delete-then-rebuild would have erased ~85–90 real positions. Confirmed with
  the user before writing any SQL; the pattern for a trade with an already-rich catalog is
  **extend, don't replace**: only exact duplicates get removed, everything else new gets added on
  top. Templates still get the full rebuild (they're curated, not reference data). Whichever
  pattern fits a given trade — full V82-style replace, or V96-style extend — depends entirely on
  how much real data that trade's live catalog already carries; check before assuming either one.
  See [iteration-painter-catalog-rework.md](iteration-painter-catalog-rework.md).
- **Update (V116, 2026-08-31 - status unchanged, DRYWALL done):** DRYWALL was rebuilt with a THIRD
  pattern, because its live catalog was neither thin (like tiling's) nor rich-and-clean (like
  painter's) - it was **rich and self-contradictory**: two import waves (V27/V31 and the V50 tetris
  batch) described the same eight jobs in different words at different prices, and the bundles were
  split across both wordings, so two masters got 240 and 900 for the same radius partition
  depending on which bundle they tapped. So the pattern here was **merge, not extend or replace**:
  pick a canon wording per duplicate group, repoint every bundle at it, drop the loser. Worth
  knowing before the next trade: **check for intra-trade semantic duplicates first** - the existing
  `noPositionIsSoldTwiceUnderTwoWordings` invariant only normalises punctuation, so it saw none of
  these eight. V116 adds a dictionary-normalising sibling that does.
  See [iteration-drywall-catalog.md](iteration-drywall-catalog.md).
- **Update (V112, 2026-08-22 — status unchanged):** PAINTER's *bundles* were rebuilt a second time,
  this time for shape rather than content: 21 sets → 3 ordered sequences, catalog untouched («ми
  чіпаємо тільки шаблони, з позицій нічого не викидаємо»). When the next trade's catalog is
  rebuilt, its bundles should be authored as sequences from the start. Also note V109 shipped **no
  propagation push**, so V112 PART 5 carries `added_in_version IN (12, 13)` — check that the
  previous rebuild actually pushed before stamping a new `last_synced_catalog_version`.

### PAINTER: three price variances shipped with a resolved default, not confirmed by the master
- **Status:** OPEN
- **Since:** Painter-catalog rework (V96, 2026-08-10)
- **Context:** Three canonical positions had a real spread across the 4 source price lists and
  shipped with a resolved default rather than blocking the migration on a follow-up conversation:
  «Фарбування стін/стель» (білий) 160 / (у кольорі) 180 [sources 130/160/220 — median chosen];
  «Поклейка повітряних дифузорів» 200 [range 100/200/300 — midpoint chosen]; «Фарбування 3D
  панелей» 400 [range 300-500 — midpoint chosen].
- **Notes / options:** Confirm with the master (the person who supplied the 4 price lists and
  signed off on the defaults becoming shared) whether these three defaults match what he'd
  actually quote, or whether one price list is stale/an outlier and should be weighted down.
  Adjusting after confirmation is a plain `UPDATE catalog_templates SET suggested_price = ...` —
  no new migration category needed, this isn't a duplicate/dedup question.

### PAINTER: should "приховані двері, тіньові шви, треки, люки" be its own sub-trade?
- **Status:** OPEN
- **Since:** Painter-catalog rework (V98, 2026-08-10)
- **Context:** Hidden-door/shadow-gap work got its own estimate template (V98, template 6) rather
  than being folded into finishing, because it's priced and skilled distinctly enough — a single
  hidden door line prices at 2500 ₴, an order of magnitude above most other PAINTER lines. The
  source prompt flagged this as worth a decision, not something to resolve unilaterally.
- **Notes / options:** Leave it as a PAINTER category (current state, no further work) vs. promote
  it to a `custom_trade`-style distinct trade tag the way V91 lets a master define their own. The
  category-only approach costs nothing and already works; a distinct trade would only pay off if
  masters who specialise in hidden-door installs want to filter/report on it separately from
  general painting — no signal yet that they do.

### PAINTER: V96's near-duplicate report is documentation-only, no review workflow
- **Status:** OPEN
- **Since:** Painter-catalog rework (V96, 2026-08-10)
- **Context:** Comparing the new spec against the live catalog found roughly a dozen near-duplicate
  pairs — same real-world job, different wording/price, from two different price-list sources
  (e.g. new «Армування стін сіткою» 150₴ vs live «Армування сіткою» 140₴). Per the source prompt's
  own rule, these were logged in V96's header comment and left untouched rather than auto-merged —
  auto-merging near-matches (not exact ones) is exactly how the tiling rebuild silently lost 110
  positions the first time it tried.
- **Notes / options:** The community-prices feature (V94, `price_insight_candidate`) already built
  an admin-reviewable queue for a related problem (price drift on an exact-name match). A future
  pass could extend that queue to cover near-duplicate wording too, letting an admin pick a
  canonical name/price per pair instead of the two rows silently coexisting forever. Not attempted
  here — this iteration's scope was catalog content + templates, not a new review surface.

### PAINTER: 22 †split positions lost their LINEAR_METER billing option (V99)
- **Status:** OPEN
- **Since:** Painter-catalog rework (V99, 2026-08-10)
- **Context:** V96 shipped 22 positions as two rows each (M2 and LINEAR_METER, same price) so a
  master could bill either per area or per running metre. Naming them with a `(м²)`/`(м.п.)`
  suffix to keep the rows distinct turned out to break `EstimateTemplateService`'s by-name-only
  join/dedup (see the iteration doc, "the rule that shaped every migration" #7). V99 collapsed
  each pair to a single M2 row rather than fix the join key. Confirmed with the user as an accepted
  trade-off, not an oversight.
- **Notes / options:** If real usage shows masters frequently need to bill one of these 22 per
  running metre (a narrow strip primed rather than a whole wall, say), the correct fix is a proper
  unit-aware key in `EstimateTemplateService` (catalog lookup keyed on name+unit, not name alone),
  not reviving the suffix-in-name workaround. That's a small, contained change once it's clear it's
  worth making — no other trade has ever needed two same-named, different-unit catalog rows before.

### PAINTER: 11 organizational-service positions ship at price 0 (V99)
- **Status:** OPEN
- **Since:** Painter-catalog rework (V99, 2026-08-10)
- **Context:** Added to mirror tiling's own "ОРГАНІЗАЦІЙНІ ПОСЛУГИ" category (site-visit,
  consultation, transport, cleanup, warranty callout) after the user pointed at tiling's version
  with a screenshot and asked for the painter equivalent. Unlike the rest of V96/V99, none of these
  11 came from the 4 real painter price lists that were this rework's actual pricing source — so
  they ship at 0, honestly, the same reasoning V82 already used for tiling's own zero-priced
  "договірна" positions.
- **Notes / options:** Confirm real prices with the master for these 11, the same follow-up as the
  three ⚠-variance items above. A plain `UPDATE catalog_templates SET suggested_price = ...` once
  confirmed — no migration-shape question here.

### DRYWALL: cross-trade price contradictions found while rebuilding the catalog (V116)
- **Status:** OPEN (item 2; items 1 and 4 RESOLVED by V120, 2026-09-01; item 3 by V157, 2026-10-13)
- **Since:** Drywall-catalog rebuild (V116, 2026-08-31)
- **Context:** Auditing DRYWALL surfaced three pricing defects that live in OTHER trades, so V116
  deliberately did not touch them - a drywall migration silently editing PAINTER/ELECTRICAL rows is
  exactly the kind of blast radius the catalog migrations have been careful to avoid.
  1. ~~**PAINTER «Каркасна звукоізоляція ГКЛ два слоя стелі/стін» = 80 / 60 ₴**~~ **RESOLVED** -
     «беремо 850» (2026-09-01). V120 raises both PAINTER rows to DRYWALL's 850 / 650 ₴ and queues a
     PRICE_DRIFT notice per master still holding the old number. The 10x gap was what it looked
     like: the framed rows had inherited the price of the *безкаркасна* variant beside them.
  2. **ELECTRICAL carries four near-duplicate «свердління по ГКЛ» pairs** (100 vs 90, 200 vs 90) -
     same job, two wordings, two prices, the same shape V116 merged inside DRYWALL.
  3. ~~**PAINTER «Захист вхідних дверей картоном» ships at 0.00 ₴**~~ **RESOLVED** — V157 (2026-10-13)
     raises it to DEMOLITION's 200 ₴ for the same wording, with PRICE_DRIFT notices.
  4. ~~**PAINTER «Армування стиків ГКЛ» = 75 ₴/м.п.**~~ **RESOLVED** - «беремо ... 100»
     (2026-09-01). V120 raises it to DRYWALL's 100 ₴/м.п. His own catalog row already read 100: he
     had re-priced it by hand before he said it, which is why that number was taken as the real one.
     The two rows are still two wordings of arguably one job - see the merge item below.
- **Notes / options:** (2) needs the V116 merge treatment (pick the canon wording, repoint the
  bundles, refresh masters' catalogs) - small, but it is a migration, not an UPDATE. (3) is a plain
  `UPDATE catalog_templates SET suggested_price = ...` once the master says what the number is.
  Both want his word first; neither blocks anything today. Note the stem-based duplicate detector
  groups **by trade**, so it structurally cannot see this class: cross-trade collisions are found by
  reading, not by the invariant.

### Three positions are now sold under two wordings at ONE price - merge or leave?
- **Status:** OPEN
- **Since:** V120 (2026-09-01)
- **Context:** V120 settled the numbers but deliberately retired no wording, so each of these jobs
  now sits in the library twice at the same price:
  - PAINTER «Каркасна звукоізоляція ГКЛ два слоя стелі/стін» vs DRYWALL «Каркасна звукоізоляція
    (ГКЛ в два слоя) стелі/стін» - and `CatalogNameKey.of` already yields the **same key** for them
    («в» is a connector, word order is sorted away), so they split their own `price_insight_candidate`
    signal in half and only `acceptUpdateNotice`'s `price == oldPrice` guard keeps a notice for one
    from moving the other.
  - BUILDER «Облаштування дверного пройому звуження розширення» vs «Облаштування дверної пройми» -
    same trade, same unit, now both 1350 ₴. The stem detector does NOT catch this one: «пройом» and
    «пройми» differ inside the first six letters.
  - PAINTER «Армування стиків ГКЛ» vs DRYWALL «Заповнення та армування стиків ГКЛ» - one operation
    (a joint cannot be armoured without being filled), now both 100 ₴/м.п.
- **Notes / options:** With the prices equal the merge is finally cheap in money terms, but it is
  not cheap in blast radius: retiring a wording deletes rows from masters' catalogs, needs the
  V116 trade-aware delete guard, and repoints default bundles (DRYWALL's soundproofing bundle
  references its own pair; PAINTER's copies are referenced by none). A V116-shaped migration, not an
  UPDATE - and worth doing in one pass with item (2) above rather than three times.

### BUILDER «Армування кладки»: two rows, two units, and his own third number
- **Status:** RESOLVED 2026-12-11 — V242 removed the per-м.п. row from the library. The M2 row (95 ₴), which the bundles use, stays.
- **Since:** V120 (2026-09-01)
- **Context:** «Армування кладки (сіткою, арматурою)» is 90 ₴/м.п. and «Армування кладки сіткою
  арматурою» is 50 ₴/м² - the same job, punctuation apart, sold by two different measures, which is
  exactly the m²/м.п. pair V99 PART 2 says needs a SCOPE qualifier or nothing. The master's own copy
  of the m² row reads 100 ₴. This is **not** the «Армування стиків ГКЛ» item V120 settled;
  iteration-catalog-order-and-explanations.md §7 originally conflated the two by name.
- **Notes / options:** Ask which measure he actually bills masonry reinforcement by, then either
  drop the loser (a migration, with the V116 delete guard) or give both a scope qualifier. Nothing
  depends on it today.

### DRYWALL: what is an extra layer of ГКЛ worth on its own?
- **Status:** OPEN — **waiting on the master, not on us** (label corrected 2026-09-24: nothing is
  in progress and nothing can be until one number arrives). Promoted 2026-09-07.
- **Since:** V120 (2026-09-01)
- **Context:** Kyiv price lists sell «Монтаж додаткового шару ГКЛ» as its own m² line and we do not.
  We do ship both ends of it - «Монтаж конструкцій (перегородки 2 сторони) із гіпсокартону в 1 шар»
  800 ₴ and «...в 2 шари» 900 ₴ - and the difference implies **~50 ₴/м² per extra face**, which is
  low enough that shipping it as a derived number felt wrong: *a norm we invented, that the master
  then billed a client for, is worse than no norm at all.*
- **Notes / options:** One question to the master («скільки коштує додатковий шар ГКЛ окремо?») and
  it is a one-row INSERT in the next catalog migration, in «Каркас і обшивка». Until then a master
  prices it by picking the 2-шари row, which is what he does today.

### Catalog position `description` is backend-only until the PWA renders it
- **Status:** OPEN
- **Since:** Drywall-catalog rebuild (V116, 2026-08-31)
- **Context:** V116 added `description` to `catalog_templates` and `catalog_items` (copied by value
  into a master's catalog like every other field) because the three Q-level positions are
  *indistinguishable by name alone* - Q3 vs Q3+ vs Q4 differ by sliding-light control points, wet
  dedusting and which paints may go on top, which is a sentence, not a name. The backend ships it on
  the response DTOs; **`majstr-pwa` does not display or edit it yet**, so today the description is
  written by migrations and read by nobody.
- **Notes / options:** PWA work, separate repo, separate iteration: show it under the position name
  in the catalog list (collapsed - it is a sentence, and the list is a phone screen), and expose it
  in the position edit form so a master can write their own. Until then, do NOT add descriptions to
  more positions on the assumption anyone can see them - the Q-levels are the deliberate exception
  because their names would otherwise lie.
- **Partially done (catalog-picker iteration, PWA 1.32.0, 2026-09-01):** the shared `CatalogPicker`
  now renders it - one clamped line under the position name plus an `(i)` holding the full text - so
  it is no longer "read by nobody" on the one screen where Q3 vs Q4 costs a wrong pick. Still OPEN
  for the other half: the catalog LIST page does not show it, and nothing WRITES it (the PWA sends
  `CatalogItemRequest`, which deliberately has no `description`, so a master cannot author one and a
  PATCH must never null it). `api/types.ts` carries it as `description?: string | null`.
- **Read half now DONE (V119 iteration, PWA 1.33.0, 2026-09-01):** the catalog LIST page renders it
  too, and `estimate_items.description` carries a snapshot onto the estimate board, the `ItemForm`
  panel, the client portal and the PDF - see
  [iteration-catalog-order-and-explanations.md](iteration-catalog-order-and-explanations.md) §3.
  What stays OPEN is only **authoring**: `CatalogItemRequest` still has no `description`, so a
  master cannot write one, and the rule above still holds - do not add descriptions to positions
  whose names do not lie without them.

### BUILDER: «Гідроізоляція плівкова» / «Гідроізоляція плівкою» — the one allowlisted duplicate
- **Status:** RESOLVED 2026-12-11 — V242 merged BUILDER's «Гідроізоляція плівкова» into «Плівкова ізоляція під стяжку». «Гідроізоляція плівкою» stays as the foundation's job, at 120 (owner). `KNOWN_LEGACY_DUPLICATES` is empty.
- **Since:** Drywall-catalog rebuild (V116, 2026-08-31)
- **Context:** V116's new stem-based duplicate detector
  (`SeedCatalogInvariantsIntegrationTest.noPositionIsSoldTwiceUnderWordingsThatDifferByWordsRatherThanPunctuation`)
  finds exactly one group outside DRYWALL: BUILDER sells one job under two endings. It is the same
  defect V116 spent its length undoing inside DRYWALL - two names split
  `price_insight_candidate`'s per-name crowd median in half on both. It was NOT fixed here, because
  retiring a BUILDER row means refreshing every builder's own `catalog_items` with the trade-aware
  delete guard, a data migration of its own, and a drywall migration editing BUILDER rows is exactly
  the blast radius these migrations avoid.
- **Notes / options:** It is listed **by name** in `KNOWN_LEGACY_DUPLICATES` rather than being
  normalised away, so it has to be **deleted from that list** - not merely noticed - when BUILDER's
  catalog is rebuilt. If that list ever grows a second entry without a matching item here, the
  allowlist has started hiding defects instead of scheduling them.

### How materials come back after V81
- **Status:** RESOLVED (status corrected 2026-09-24) — option (b) shipped and is what masters use:
  the calculator turns an estimate's work lines into quantities and the shopping list is where the
  answer lands (V126/V127), carrying **no price**, which is the whole point V81 was arguing about.
  V129 then settled where the MONEY enters — a receipt at the till, a receivable by default. The
  question «how do materials come back» has an answer in production; what materials are still
  UNNORMED is tracked by the calculator item above, not here.
- **Since:** Material removal (V81, 2026-07-31)
- **Context:** V81 removed materials from the default catalog in every trade, on the grounds that
  we shipped invented prices nobody maintains while receipt-photo import supplies the real price
  from the shop. That closes the *after-purchase* case cleanly. It does **not** cover a master
  pricing a job **before** buying anything — they now have nothing to pick from and must type each
  material by hand.
- **Notes / options:** (a) leave it — materials are often the client's problem, not the
  contractor's; (b) a materials list with **no prices at all**, so the name is reusable and the
  number is always the master's; (c) per-master learned materials, built from what their own
  receipt imports have already produced (no invention, no shared price). (c) is the only one that
  produces a real number without us guessing, but it needs usage data we do not have yet.
  Deliberately deferred — the user's words were «наразі викидай повністю, лишаємо суто роботи».
- **Answered by the material calculator (2026-09-07):** option **(b)** is what that iteration
  builds — a **brand-free, price-free** MATERIAL catalog, seeded per trade, whose only purpose is to
  give a consumption norm something to point at and a quantity somewhere to land. No price ships, so
  the V81 grievance («ми возили вигадані ціни, які ніхто не підтримує») does not return. Option (c)
  stays open on top of it: once these positions exist, a master's own receipt imports have a stable
  name to attach a real price to.
- **Related (2026-08-07):** the community-prices iteration built exactly this pattern for WORK
  lines (crowd-median off estimate data) and deliberately left materials out of its aggregate —
  see "Community prices: materials are explicitly out of scope" below. Option (c) here is the
  material-side equivalent, off a different data source (receipt imports, not estimate lines).

### Bulk-assign trade to the "Інше" (OTHER) catalog pile
- **Status:** OPEN
- **Since:** Catalog-trade-filter iteration (2026-06-23)
- **Context:** `catalog_items.trade` (V30) is backfilled best-effort by category —
  only where a category maps to exactly one trade in `catalog_templates`. Shared
  categories, renamed/manual items, and anything the V24-era backup didn't match land
  in **OTHER** ("Інше"). A master with many such items still scrolls past "Інше". New
  items (copied from templates / created with a chosen trade) are always tagged.
- **Update (V33, 2026-06-30):** the old NULL-untagged bucket was collapsed into the
  single OTHER catch-all (there were two "Інше" before — `Trade.OTHER` + null). So the
  pile is now the OTHER trade, not null; the bulk-assign want is unchanged — let a
  master move a batch of OTHER items to a real trade.
- **Notes / options:** Cheap manual fix already exists — edit the item and pick a
  trade. If the tail is large in practice: a one-shot "assign trade to these N items"
  bulk action (select untagged → set trade), or a smarter backfill (fuzzy category
  match / per-item template-name match). Defer until a real master reports a painful
  "Інше" pile; the per-item edit + always-tagged-new-items covers the common case.
- **Update (dictation cut 1, 2026-09-04, then CORRECTED 2026-09-06):** cut 1 added a save-to-catalog
  flow with no trade picker, so every position learned that way landed in the OTHER pile — and this
  entry said it "got MORE likely to bite". **Trade-tree phase 4 added the picker** (dropdown under
  the tick, master's own + custom trades), so the flow now offers a real trade before saving. The
  pile can still grow, because **OTHER stays the default** when the dropdown is untouched — but it
  grows from a choice not taken, not from a missing control. Net effect on this item: unchanged
  priority, not raised.
- **Update (2026-11-12, transfer):** imported positions no longer all land in OTHER — «Перенести в Majstr» files each under the trade the master's own catalog or our library gives it (`TradeFiler`). The plain price-list import still takes ONE trade per batch; the bulk-move want for the existing pile is unchanged.

### Price-list import from a photo / handwriting (vision-LLM)
- **Status:** RESOLVED 2026-11-12 — `PriceListReader`: a PDF or a photo on `/api/catalog/import/parse` is read by the model into the SAME `CatalogImportParseResponse`; Excel/CSV keep the deterministic parser. The file is never stored.
- **Since:** Catalog price-import iteration (2026-07-06)
- **Context:** The Excel/CSV/paste import (this iteration) lands on a review screen built to
  be **modality-agnostic**. The natural next modality is a photo of a paper price list or a
  handwritten notebook page → OCR/vision-LLM → the *same* review screen. Deliberately out of
  this step: it needs an external vision API (cost, rate limits, latency) and a "don't store
  the photo" policy, unlike the fully-local deterministic parser.
- **Notes / options:** When the Excel import shows real usage, add a `POST /parse` variant
  that takes an image, calls a vision model to extract `{name, unit, price}` rows, and
  returns the **same** `CatalogImportParseResponse` — so the whole review/commit funnel is
  reused. Env-gated + fail-soft like the other external integrations; the image is parsed and
  discarded (never persisted). Decide the provider/prompt then.
- **Update (2026-07-11):** the sibling **estimate** import (see "Import an ESTIMATE from a
  file") now builds exactly this vision-LLM machinery — `ClaudeExtractionService` (raw HTTP to
  Anthropic, Opus 4.8, base64 `image` block, structured JSON out). To add photo/handwriting
  import for the **catalog price list**, reuse that service with a `{name, unit, price}` schema
  and return the existing `CatalogImportParseResponse`. Provider/prompt are now decided.


### Import an ESTIMATE (not a price list) from a file
- **Status:** RESOLVED
- **Since:** Catalog price-import iteration (2026-07-06)
- **Context:** This iteration imports a master's **price list into the catalog**. A different
  ask is importing a whole **estimate** (positions + quantities for one object) from a file —
  e.g. a master already priced a job in Excel and wants it as a Majstr estimate.
- **Notes / options:** Reuses the parser but targets `Estimate`/`EstimateItem` (with a
  quantity column) instead of `CatalogItem`, and needs a target project. Build only if asked;
  the catalog import is the higher-leverage onboarding unlock.
- **Decision (2026-07-10):** Chosen approach = **LLM extraction (Claude / AI_ASSISTANT)** —
  the only path that parses masters' arbitrary real Excels (each format differs; a
  deterministic parser can't handle the 2D room+ops+totals layouts). Reuses the price-import
  review/commit screen, targets `Estimate`/`EstimateItem`, env-gated + fail-soft, PRO-gated,
  file parsed then discarded (never persisted). Scheduled **after** the deposit/balance +
  measurement-calculator iteration (quick wins first).
- **In progress (Estimate-import-LLM iteration, 2026-07-11):** see
  [iteration-estimate-import-llm.md](iteration-estimate-import-llm.md). Backend: raw-HTTP
  `ClaudeExtractionService` → Anthropic `/v1/messages` (**Opus 4.8**, `output_config.format`
  JSON schema, no beta headers), two input branches — **Excel/CSV** via POI → text grid,
  **photo** (printed + handwritten) via base64 `image` block (vision). Returns a
  **review payload** (no auto-commit); commit creates `Estimate`+`EstimateItem` on a chosen
  object **and** upserts positions into the master's catalog. Also extracts a nullable
  `depositAmount` (ties to the deposit/balance item). Gated by a **new `Feature.ESTIMATE_IMPORT`
  granted to PRO+TEAM** (NOT the TEAM-only `AI_ASSISTANT`). Env-gated on `ANTHROPIC_API_KEY`
  (blank → feature 503, not a silent no-op — the import is synchronous, the master waits on it);
  the uploaded file is parsed then discarded, never persisted. Two PWA entry points agreed
  (object-create "тип кошторису: З файлу/фото" + the "+ Новий" picker on a project); catalog
  name-conflicts resolved **on the review screen** (per-item, master decides). "Import-append
  into an already-open estimate" (editor entry point) deliberately deferred — see below.
- **Resolution:** Estimate-import-LLM iteration ([iteration-estimate-import-llm.md](iteration-estimate-import-llm.md))
  — shipped. `POST /api/estimates/import/parse|commit`, `ClaudeEstimateExtractor` (Anthropic raw HTTP, Opus 4.8,
  vision + `output_config.format` JSON schema), POI text-grid for Excel/CSV, base64 image for photos (printed +
  hand-written). Review screen (units normalized, **0 qty/price allowed** — a master may know the price before the
  count), commit creates the estimate on the object + upserts the ticked positions into the catalog (reuses
  `CatalogImportService.commit`). PRO-gated (`Feature.ESTIMATE_IMPORT`, PRO+TEAM). Two PWA entry points
  (object-create tile + project "+ Новий" picker). Follow-up: new `KM` unit (V45) + `м.кв.`→м² recognition. PWA
  green (tsc / 84 tests / build); backend build on the user.

### Import-append into an already-open estimate (editor entry point)
- **Status:** DEFERRED
- **Since:** Estimate-import-LLM iteration (2026-07-11)
- **Context:** The estimate import (above) always **creates a new** estimate from a file/photo.
  A third possible entry point is "Додати позиції з файлу" **inside an open estimate editor** —
  appending parsed rows into the current item list rather than creating a new estimate.
- **Notes / options:** Deferred from v1 — different semantics (merge into an existing list vs
  create), a heavier UX (dedup against current rows, unit/price reconciliation), and the
  signed-estimate immutability rule would have to gate it. The extraction backend is the same
  `ClaudeExtractionService`; only a new "append" commit path + editor UI would be needed.
  Revisit if masters ask to grow an existing estimate from a file.

### Add items from a receipt photo into an OPEN estimate (LLM)
- **Status:** RESOLVED
- **Since:** Consolidated/receipts/photos iteration (2026-07-12)
- **Context:** Narrower than the deferred "import-append into an already-open estimate" — masters
  wanted to photograph a store/terminal/handwritten **receipt** and have its lines added to the
  estimate they're editing, with sums recomputed. Prices from receipts are NOT added to the catalog.
- **Resolution:** `POST /api/estimates/{id}/receipt-items/parse|commit` — reuses
  `ClaudeEstimateExtractor` (vision) with a receipt-tuned system prompt; parse returns a review
  payload, commit appends the reviewed lines into the estimate (SIGNED → 409), no catalog upsert.
  New `Feature.RECEIPT_IMPORT` (PRO+TEAM); FREE sees the fab item → upgrade painted-door. The
  general "append parsed rows into an open estimate from Excel" case stays DEFERRED (below) — this
  resolves only the receipt-photo path. See
  [iteration-consolidated-receipts-photos.md](iteration-consolidated-receipts-photos.md).

### Recognise a room SKETCH photo into measurements (LLM vision)
- **Status:** RESOLVED
- **Since:** Sketch-import iteration (2026-07-16)
- **Context:** Masters already draw field sketches (кроки) of rooms with sizes on paper. Reading
  the sketch beats a photo of the room itself: the numbers are *written* (the LLM reads, doesn't
  guess scale) and the drawing gives topology. The danger isn't "can't read" but "reads a real
  number and attaches it to the wrong side" → a plausible area → a silent money error.
- **Resolution:** `POST /api/projects/{id}/measurements/sketch/parse|commit` — the **third** prompt
  on `ClaudeEstimateExtractor` (estimate + receipt were the first two), reusing its ONE Anthropic
  client via the new `requestJson(content, systemPrompt, schema)`. Parse maps the model's output
  into the SAME payload the manual editor uses and computes each `result` with `MeasurementCalc`
  (the model never calculates area, never invents an unreadable size — blank + low confidence). The
  **guard against the misassigned-number error** is the review screen: the sketch photo sits above
  OUR redrawn `ShapeDiagram` for each element, so the master compares two drawings at a glance; a
  low-confidence element is highlighted and blocks commit until fixed or removed. New
  `Feature.SKETCH_IMPORT` (PRO+TEAM). The image is discarded after parse; the master may optionally
  keep it as a PRIVATE object photo. See [iteration-sketch-import.md](iteration-sketch-import.md).

### Recognise ARCHITECTURAL drawings (PDF floor plans) into measurements
- **Status:** RESOLVED (project-import iteration, 2026-07-23)
- **Since:** Sketch-import iteration (2026-07-16)
- **Context:** A step beyond hand sketches — a real architect's PDF/printed floor plan (labelled room
  areas, wall runs). Harder: scale bars, axes, wall thickness, section heights on separate views.
- **Resolution:** shipped as the **project-documentation import** (docs/iteration-project-import.md):
  filename classification client-side, TEXT-LAYER extraction first (pdfbox — exact figures, no
  vision) with the native document block as the scan fallback, rooms created as a PACKAGE
  (підлога/стеля/стіни/плінтус/відкоси) with floors (`measurement_room.floor`, V63). No PDF→image
  rendering was ever needed — Anthropic renders PDFs natively. Follow-ups tracked below
  (sections/facades for heights, drawings-as-documents storage, 7z, wall accuracy).

### Project import: sections/facades (розрізи) for ceiling heights
- **Status:** OPEN
- **Since:** Project-import iteration (2026-07-23)
- **Context:** The real archive had NO absolute ceiling height (only relative drops «від нуля
  стелі»), so the import asks the master per floor. Heights DO live on section/facade sheets —
  recognising those could remove the question.
- **Notes / options:** A SECTIONS kind in the classifier («розріз», «фасад») + a prompt reading
  only absolute floor-to-ceiling figures. Low value until masters hit the height question often.

### Project import: store the drawings on the object as documents
- **Status:** OPEN
- **Since:** Project-import iteration (2026-07-23)
- **Context:** Files are parsed and discarded (policy). Masters may want the drawings kept on the
  object («зберегти креслення до обʼєкта») for later reference.
- **Notes / options:** PRIVATE `project_photo`-like storage or a new document type; needs caps and
  a viewer. Decide when asked for — storage cost and viewer complexity are non-trivial.

### Project import: 7z archives
- **Status:** RESOLVED (0.26.1 fix pass, 2026-07-23)
- **Since:** Project-import iteration (2026-07-23)
- **Context:** Client-side unzip is fflate (zip only). A 7z from a designer got a
  friendly «розпакуйте і надішліть zip» message — but designers send 7z as the norm.
- **Resolution:** 7z-wasm in the browser, imported LAZILY only when a .7z is dropped
  (~1.5 MB chunk), 100 MB input cap + the same entry filters as zip; extraction verified by a
  real in-test round-trip. Unpack failure falls back to the clear «розпакуйте і надішліть PDF
  або zip» message.

### Project import: auto floor detection for documents with no floor markers at all
- **Status:** OPEN
- **Since:** Project-import fixes (2026-07-23)
- **Context:** Floor now resolves room name → sheet stamp → filename. A document with NONE of
  those (an unnamed scan, rooms without floor words) lands in «Без поверху» and the master
  moves rooms by hand (the mass-move action helps, but it's still manual).
- **Notes / options:** Heuristics (room-number ranges per floor: 1–10 vs 11–20), or asking the
  LLM to infer the floor from context with low confidence, or simply a per-file «це який
  поверх?» question when nothing was detected. Wait for real frequency data.

### Project import: dimension chains with no room number to attach them to
- **Status:** OPEN
- **Since:** Project-import working version (2026-07-23)
- **Context:** Gabarits are only accepted when the CHECKSUM proves them against the table
  area. On a plan where a room's chains can't be tied to its number (dense drawing, chains
  shared between rooms), the model returns 0 and the master types a width instead.
- **Notes / options:** Could try a second pass asking only about the unresolved rooms with
  the expected area as a hint («which chain pair multiplies to 17,69?»), or leave it to the
  manual field. Measure how often it actually happens before adding a call.

### Project import: wall thickness (90/195/320 mm) from the plan
- **Status:** OPEN
- **Since:** Project-import working version (2026-07-23)
- **Context:** The prompt suggested extracting wall thickness for reveal DEPTH. Deliberately
  skipped: reveals are computed in running metres, so depth takes no part in any formula —
  an extra schema field would only add recognition noise.
- **Notes / options:** Revisit if reveals ever become m² (depth × run) or if a price
  depends on the depth.

### Project import: coverings spec → estimate as a bill of quantities
- **Status:** OPEN
- **Since:** Project-import working version (2026-07-23)
- **Context:** «Специфікація покриттів» (плитка 94,5 м², плінтус 60,4 м.п.) is now recognised
  but creates NOTHING — it isn't per-room geometry, so it doesn't belong in Заміри.
- **Notes / options:** Its natural home is the ESTIMATE: a bill of quantities that pre-fills
  material lines. Would reuse the estimate-import commit path. Wait until masters ask.

### Project import: wall accuracy — perimeter vs per-wall segments
- **Status:** RESOLVED (measurement editor v2, 0.29.0 + surface-takeoff-merge, 0.30.0)
- **Since:** Project-import iteration (2026-07-23)
- **Context:** Walls were computed as one perimeter × height − openings figure; real rooms have
  niches/ledges — a per-wall breakdown is more precise (and can name each wall).
- **Notes / options:** Keep per-segment data through review and create one SURFACE per wall on
  demand; or leave to the master's manual edit.
- **Resolution:** editor v2 ([iteration-measurement-editor-v2.md](iteration-measurement-editor-v2.md))
  replaced the single «Стіни» with **FOUR named walls** (Стіна 1…4), each its own editable
  width×height rect (gabarits seed 2×w, 2×l; else empty-to-measure). The 0.30.0 surface pass
  ([iteration-surface-takeoff-merge.md](iteration-surface-takeoff-merge.md)) added `toFloor`
  plinth interruption, a Підвіконня element, and shared interior doors deducted from both rooms.
  A room with more/fewer than 4 walls is handled by the master enabling/adding elements in the
  editor; a true per-segment contour is still out of scope (see «L-shaped / arbitrary contours»).

### Album takeoff pipeline (from the archived second-agent electro-feature)
- **Status:** RESOLVED (2026-07-27) — adopted and then **split into two products**. `service/album/`
  now holds `ClaudeAlbumExtractor`, `AlbumExtraction`, `AlbumSchemas`, `RoomSurfaceCalc`,
  `ElectroTakeoffCalc` and the 3 real-album fixtures from the archive, plus our own addition on
  top: `SurfaceTakeoffService` («площі», for painters/plasterers/tilers) and
  `ElectroTakeoffService` («електрика») run only their own LLM passes, so a master who needs
  areas never pays for electrical recognition and vice versa. Prompt caching means a second flow
  on the same album reads the document from cache. `AlbumFixtureHarnessTest` replays the fixtures
  through the calculators, so formulas are guarded without spending an LLM call. The
  whole-album auto-run and our cheap per-page pick now coexist rather than compete.
- **Since:** Archive review (2026-07-24)
- **Context:** A second agent delivered (in `C:\Users\AndriyKushka\Downloads\majstr.7z`) a whole
  server-side "design-album → takeoff" feature: `ClaudeAlbumExtractor` (5-pass Opus, Files API,
  prompt caching, structured outputs), `RoomSurfaceCalc` (площі) + `ElectroTakeoffCalc` (cable/
  chase/back-box BOM), `AlbumExtraction` model, JSON schemas, prompts, 34 tests + 3 real-album
  fixtures, and a validated methodology (`PROMPT-takeoff-electro.md`: coefficients, cable-journal
  algorithm, UA drawing conventions). It's the *whole album, one expensive auto-run* model —
  distinct from our cheap per-page pick + client-compute merge.
- **Notes / options:** We took only the площі-relevant refinements into our flow (0.30.0:
  `toFloor`, sills, shared doors, height conventions, honesty block — see
  [iteration-surface-takeoff-merge.md](iteration-surface-takeoff-merge.md)). Still on the table
  as a **separate big feature**: (a) an album auto-run mode (async job, merge multi-file PDFs,
  cross-checks) over our existing editor; (b) the **cable journal** deliverable (not in the Java
  `ElectroTakeoffCalc` yet) for electricians; (c) the `ElectroTakeoffCalc` coefficients/formulas as
  the base when the parked electrical measurements are unfrozen. Open product question: album
  auto-run as a PRO "dear auto mode" on top of the manual editor, or converge with the parked
  electrical flow. The methodology + prompts are the durable IP to keep even if the Java is rewritten.

### Code-quality audit backlog (from the archive)
- **Status:** OPEN
- **Since:** Archive review (2026-07-24)
- **Context:** The same archive included a professional audit of both repos (at `a405e55` /
  `7d4117c`, i.e. BEFORE the 0.24–0.30 work — some items may already be closed). Real findings
  worth triaging into fixes, not one-offs.
- **Notes / options:** Highest-signal: backend **H1/H2** (billing webhook check-then-act with no
  lock → duplicate webhook double-extends PRO; amount check no-ops on missing/non-numeric amount),
  **H3** (no connect/read timeouts on Claude/monobank/Resend clients — a hung upstream starves the
  Tomcat pool; note the archived `ClaudeAlbumExtractor` already sets timeouts), **M1** (password-
  reset + email-verification tokens stored raw — hash like refresh tokens), **M3** (private
  receipt/progress photos servable unauth via `/api/files/**` — restrict to `logos/`); PWA **H1/H2**
  (outbox op that exhausts MAX_ATTEMPTS becomes a permanent "syncing" phantom; dropping a blocked
  parent orphans queued children). Verify each against current HEAD before acting — the audit
  predates this session's work. Full text in the archive's `majstr-code-review/`.

### Paper LIST of measurements (columns of numbers, not a drawing)
- **Status:** OPEN
- **Since:** Sketch-import iteration (2026-07-16)
- **Context:** Some masters write measurements as a table (room / element / size), not a drawing.
  That's the receipt/estimate-import shape (rows of values), not the sketch shape (topology).
- **Notes / options:** The same `ClaudeEstimateExtractor` transport with a list-tuned prompt → the
  sketch review screen (or a simpler table review). Low effort once demand is shown; the sketch flow
  already handles the drawing case which is the harder, higher-value one.

### Sketch-import accuracy metric (edits per review)
- **Status:** OPEN
- **Since:** Sketch-import iteration (2026-07-16)
- **Context:** The feature earns its keep only if the master makes FEW corrections on the review
  screen. Many edits = it creates work instead of saving it — the metric of whether it's worth it.
- **Notes / options:** Instrument the review → commit: count fields edited / elements deleted / a
  wrong unit switched, per parse. Feed it back into the prompt. Deferred until the feature has real
  usage to measure.

### Export the catalog back to xlsx
- **Status:** OPEN
- **Since:** Catalog price-import iteration (2026-07-06)
- **Context:** Symmetry with import — let a master export their catalog to .xlsx (backup, or
  editing in Excel then re-importing).
- **Notes / options:** POI is now on the classpath, so a `GET /api/catalog/export` streaming
  an xlsx is cheap. Build on request — no demonstrated need yet.

### Email notifications
- **Status:** RESOLVED
- **Since:** step 3
- **Context:** Client signs an estimate or asks a question via portal — contractor learns about it only by refreshing the API.
- **Notes / options:** Need an email transport (Postmark, Resend, SES). Once it exists, wire it into `PublicEstimateService.sign` and `askQuestion`. Transport now exists (`EmailService` / Resend, Fix D) — unblocked; just add the notification calls + templates.
- **Resolution:** Крок 8 (web push) — instead of email, real-time browser push (VAPID / Web Push) notifies the contractor when a client signs an estimate or leaves a question. `PushService.sendToUser` is wired into `PublicEstimateService.sign` and `askQuestion`, fail-soft. An email channel for the same events remains a possible future addition, but the "contractor only learns by refreshing" gap is closed.

### Production web push (VAPID keys + iOS installed-PWA requirement)
- **Status:** RESOLVED (2026-08-20) — the production Railway service carries `VAPID_PUBLIC_KEY`,
  `VAPID_PRIVATE_KEY` and `VAPID_SUBJECT`, so the keypair exists and is stable (never rotate it —
  that invalidates every live subscription). The iOS half shipped too: `lib/push.ts` exports
  `isIOS()`/`isStandalone()` and `ProfilePage` shows the "add to Home Screen" hint when a
  non-installed iOS browser reports `unsupported`. NOT done: the optional periodic sweep of dead
  subscriptions — lazy 404/410 pruning still carries it; reopen separately if the table grows.
- **Since:** Крок 8 (2026-06-04)
- **Context:** Web push ships behind VAPID keys supplied via env (`VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT`). In dev the keys may be blank — `PushService` then logs & skips, mirroring the email transport. For production a stable VAPID keypair must be generated once and kept (rotating it invalidates every existing browser subscription, forcing all clients to re-subscribe).
- **Notes / options:** Generate the keypair once (any web-push tool / the README snippet), store the private key as a secret, expose the public key via `GET /api/push/vapid-public-key`. iOS only delivers web push to a PWA **added to the Home Screen** (installed / standalone) on iOS 16.4+ — a plain Safari tab gets nothing; the frontend must detect this and hint the user to install. Also: subscriptions accumulate in `push_subscriptions`; dead ones are pruned lazily on 404/410 from the push service, but a periodic sweep could join the refresh-token / verification-token cleanup job.

### FREE gates the landing's headline features (measurements / recognition / economy)
- **Status:** OPEN
- **Since:** Landing-copy-v2 iteration (2026-07-16)
- **Context:** The landing's four headline benefits are measurements, recognition (sketch/receipt/
  estimate), the client portal, and object economy — **three of the four are PRO-only**
  (`PlanConfig` FREE = `CLIENT_PORTAL` + `ONLINE_SIGNATURE` + `PHOTO_REPORTS`, 2 projects). A master
  landing on "Заміряй об'єкт, склади кошторис…" meets a paywall on step one. For now the landing is
  **honest about it** (a `PRO` badge on those benefits + a free-tier micro-line) rather than papering
  over it.
- **Notes / options:** The open product question is whether **MEASUREMENTS should move to FREE** — it's
  the top-of-funnel hook and the thing the whole page leads with; gating it may be suppressing signup→
  activation. A one-line `PlanConfig` edit. Counter-argument: measuring pays off on big jobs (crews =
  PRO), and recognition/economy/logo already carry the paid value. Decide with real conversion data
  (the by-trigger upgrade breakdown already tracks which ceiling drives clicks). Offered to the user
  during the copy iteration and **declined for now** — honesty first, re-gate later if the data says so.

### Stale PlanConfig comment: "Only BRANDED_PDF and AI_ASSISTANT stay paid"
- **Status:** RESOLVED 2026-11-11 — re-worded in the admin-sessions iteration (FREE is capped on quantity AND features; the set is the rule).
- **Since:** Landing-copy-v2 iteration (2026-07-16)
- **Context:** `PlanConfig`'s FREE block comment states the plan is "capped on quantity, not features"
  and that "Only BRANDED_PDF and AI_ASSISTANT stay paid". That stopped being true once MEASUREMENTS,
  OBJECT_ECONOMY, ESTIMATE_IMPORT, RECEIPT_IMPORT and SKETCH_IMPORT landed as PRO — FREE is now capped
  on **both** quantity and features.
- **Notes / options:** A comment-only fix (no behaviour change), deliberately not made inside a copy
  iteration. Fold it into whichever iteration next touches `PlanConfig` — and re-word it to state the
  actual rule, since this comment is what a future reader will trust.


### Landing og:image is the app icon, not a promo image
- **Status:** RESOLVED (found 2026-10-28) — the PWA's `npm run og:images` renders 1200×630 cards from a
  real app screen: `og-default.png` for the landing, one per calculator page and per sample page.
- **Since:** Landing-copy-v2 iteration (2026-07-16)
- **Context:** `og:image`/`twitter:image` point at `/icons/icon-512.png` — a plain square logo. Link
  previews (Viber/Telegram/Facebook, where masters actually share) would convert better with a real
  promo image (phone + estimate + the headline).
- **Notes / options:** Needs a designed 1200×630 asset, then swap the two meta tags and set
  `twitter:card` to `summary_large_image`. Content/design task, not code. Same batch as the onboarding
  deck refresh (it still shows neither measurements nor the LLM features).

### "Зміни / додаткові роботи" on an object (the freed «Зміни» tab idea)
- **Status:** OPEN
- **Since:** Project-notes iteration (2026-07-16)
- **Context:** The object screen had a placeholder «Зміни» tab from the original vision that **no
  master ever asked for**; the Notes iteration reused that tab SLOT for «Нотатки» (a real request).
  The *idea* behind «Зміни» is kept here, not discarded — it may resurface via SIGNED re-signing:
  recording **additional works** agreed mid-job as a separate change-order, without breaking the
  original signed deal.
- **Notes / options:** A change-order would likely be its own record (agreed extra items + price +
  a client acknowledgement), distinct from a note. Ties into the SIGNED-estimate reopen/re-sign flow
  and the "what changed" highlighting item. Build only when a master actually needs to formalise
  extras; until then a note ("+ вивіз сміття, 500 ₴, узгоджено 12.07") covers the informal case.

### Notes at the CLIENT level (not just per-object)
- **Status:** OPEN
- **Since:** Project-notes iteration (2026-07-16)
- **Context:** Object notes ship. A master may also want notes tied to a **client** (spanning that
  client's several objects) — "prefers calls after 18:00", "always pays in cash".
- **Notes / options:** Mirror `project_note` as `client_note` (owner-scoped via the client). Small,
  same pattern; build on feedback — per-object covers the on-site case first.

### Checklist / to-do notes
- **Status:** OPEN
- **Since:** Project-notes iteration (2026-07-16)
- **Context:** A note is free text today. A checklist variant (tickable items — "замовити плитку",
  "викликати електрика") is a natural extension for job prep.
- **Notes / options:** Either a note `kind` (TEXT | CHECKLIST) with a structured body, or a separate
  entity. Keep the plain note as the default; add checklists only if masters ask — empty-first, no
  premature structure (the whole point of notes is "write what you want").

### Share a single note with the client (like a shared photo)
- **Status:** OPEN
- **Since:** Project-notes iteration (2026-07-16)
- **Context:** Notes are PRIVATE by design (they may hold a subcontractor's phone or "client doesn't
  pick up"). But a master might want to share ONE specific note with the client on the portal — e.g.
  "access code 1234", "we start Monday 8:00".
- **Notes / options:** A per-note `SHARED` toggle (mirror the photo visibility model) surfacing
  shared notes on the portal. Requires care — the default must stay PRIVATE and the share must be
  explicit and per-note. Build only if asked; the privacy default is the safe v1.

### Nothing shows WHAT differs between a parent estimate and its marked-up copy
- **Status:** OPEN
- **Since:** Duplicate-with-markup iteration (2026-08-03)
- **Context:** A бригадир now keeps two estimates for one job — his crew's prices and the client's.
  Comparing them means reading both, line by line, and the interesting lines are exactly the ones
  that diverged: a price he edited after duplicating, a line added to the copy that the crew is not
  paid for (`source_unit_price IS NULL`), a line deleted from the copy. The data to answer this is
  already stored per line; nothing displays it.
- **Notes / options:** A diff view on the copy — «змінено проти батьківського» — driven by
  `source_unit_price` and `source_item_id`, which is exactly what those columns record. Same shape
  as the long-standing "what changed since the client last signed" gap on `reopen`, and the two
  should probably be one component rather than two.
- **Note (2026-09-14, in-place markup):** «Націнка на вибрані позиції» deliberately writes **no**
  provenance — not even `source_unit_price` — so a line raised in place is invisible to any such diff
  view. That is the owner's explicit «нічого не зберігаємо», not an oversight; it only means the diff,
  when built, answers "parent vs copy" and never "what did he re-price by hand".

### An in-place markup leaves no trace at all
- **Status:** OPEN
- **Since:** In-place markup iteration (2026-09-14)
- **Context:** `POST /api/estimates/{id}/items/markup` overwrites `unit_price` and records nothing —
  no history, no flag, no old value. Chosen deliberately (the master is editing his own estimate, and
  a mark carried by only *some* price edits would be a half-truth for whoever reads it later), and it
  is why the feature needed no migration. The open part is only whether anything should ever *depend*
  on knowing: a master who applies +10 % twice by accident has no undo beyond re-typing the prices,
  and nothing can tell him it happened.
- **Notes / options:** Leave as is unless a master actually reports the double-apply. If it ever needs
  answering, the honest shape is a general per-line edit history (which would also cover hand edits),
  **not** a markup-specific column — a flag that only some price changes set is the half-truth this
  design rejected. Related: the estimate-diff gap above.

### Portal payments card is now de-facto PRO-only — confirm this is acceptable
- **Status:** OPEN
- **Since:** Economy-polish iteration (2026-08-09)
- **Context:** The portal's own payments card (`PublicPortalView.PaymentsCard`) is unchanged code
  and stays gated only by the `payments_visible` toggle, regardless of the master's plan. But
  economy-polish moved payment MUTATIONS behind `Feature.OBJECT_ECONOMY` — a FREE master can no
  longer create a `project_payment` row at all. So in practice, a FREE master who toggles
  `payments_visible` on now shows the client an empty card (за договором with nothing planned/
  received), where before this iteration they could at least log a завдаток manually. Nothing is
  broken — the card still renders correctly for zero rows — but the FEATURE is now effectively
  PRO-gated end to end even though its own toggle doesn't say so.
- **Notes / options:** Either accept this (a FREE master's client-facing payment story is thin
  either way, consistent with FREE's other limits) or reconsider: keep payment CREATE (not the
  fuller split/mark-received flows) open to FREE so a FREE master can still show a simple
  завдаток figure on the portal. The prompt this shipped under deferred the decision explicitly —
  revisit once real FREE-plan portal usage data exists.
- **Update (portal-two-contexts iteration, 2026-08-11):** re-confirmed, now scoped precisely —
  the payments card is no longer reachable from the SIGNATURE portal at all (`viewPortal` always
  passes `payments: null`, no `payments_visible` read); it exists **only** on the new ECONOMY
  portal (`viewEconomyPortal`, gated by the same `payments_visible` toggle on the `ECONOMY`-kind
  link). The FREE-vs-PRO question above is unchanged in substance, just now unambiguously "should
  the ECONOMY payments card require PRO" rather than "the portal's" (there is only one portal that
  can ever show one). Still open — same revisit-with-real-usage-data plan.

### Should the client be able to sign directly from the ECONOMY portal? (currently no)
- **Status:** OPEN
- **Since:** Portal-two-contexts iteration (2026-08-11)
- **Context:** The ECONOMY portal only ever shows SIGNED acts (`economyVisible` requires SIGNED,
  enforced both at write time in `ProjectPortalService.updateEconomy` and read time in
  `PublicEstimateService.viewEconomyPortal`'s defense-in-depth filter), so it was built read-only
  by design — no sign button, no `POST .../sign` endpoint on `PublicEconomyPortalController` at
  all. This is correct for the common case (an act shown there is already a done deal) but doesn't
  cover every real workflow: e.g. a master duplicates a signed act with a markup change and wants
  the client to re-sign the new one from the SAME link/context they're already looking at, rather
  than being sent back to the (separate) SIGNATURE portal.
- **Notes / options:** Decided **no** for this iteration — keep ECONOMY strictly read-only, since
  mixing "read the settled deal" and "sign a new one" on one page blurs the two-context split the
  whole prompt was about. If this becomes a real friction point, the duplicate's own SIGNATURE
  portal link is always the correct place to route the client to sign it, not a sign button bolted
  onto ECONOMY. Revisit only if masters actually ask for it.

### Raw «Знижка PERCENT −15» line in the portal/PDF items table
- **Status:** RESOLVED (acts iteration, Prompt 4 verification) — the PDF side was already covered:
  `UnitLabel.ua(Unit.PERCENT)` returns «%» (added by the `percent-unit-fix`), and
  `EstimatePdfService.addItemsTable` renders the unit column via `UnitLabel.ua`, so a PERCENT line's
  unit cell already shows «%», not the raw enum. Portal side was fixed in portal-two-contexts. Both
  client-facing tables now read «%». No code change needed — the fix «belongs in UnitLabel», and it
  is there.
- **(historical) Status:** IN_PROGRESS — portal side fixed in the portal-two-contexts iteration (2026-08-11);
  PDF side still open.
- **Since:** Portal-pdf-polish iteration (2026-08-09)
- **Context:** `portal-pdf-polish` added the % to the markup/discount RECAP row (the small line
  under the totals — «Знижка 15% · 3 900 грн»). It deliberately left the raw TABLE row for a
  PERCENT-unit line untouched: the portal's items table and the PDF's items table both still print
  the line's own unit as the literal enum-adjacent text (quantity `−15`, unit column showing the
  unit code), not «−15%» the way the app's own item list would show it. Same underlying gap the
  `percent-unit-fix-prompt` already fixed elsewhere in the app (PERCENT unit reading "%" not
  "PERCENT") — this is the two remaining client-facing surfaces (portal table, PDF table) that
  fix never reached, because that iteration predates the portal/PDF category+percent work.
- **Notes / options:** In `static/portal/index.html`'s `renderItems` and
  `EstimatePdfService.addItemsTable`, format a `PERCENT`-unit line's quantity cell as `−15%`/`15%`
  instead of the bare number + a `PERCENT`/unit-code cell. Small, isolated change — deferred only
  because the prompt scoped this iteration to the recap, not the raw table.
- **Update (portal-two-contexts iteration, 2026-08-11):** fixed the portal half — `UNIT_LABEL` in
  `static/portal/index.html` now maps `PERCENT` → `'%'`, same as every other unit code, so a
  PERCENT line's unit cell reads «%» instead of the raw enum text (the quantity cell already
  carried the correct signed number, e.g. `−15`, so this alone resolves the portal's items table).
  `EstimatePdfService.addItemsTable` (the PDF's own items table) was **not** touched — out of
  scope for this iteration, which only had a reason to be inside the portal HTML file. Still
  IN_PROGRESS until the PDF side is done too.

### The act «ДОВІДКОВО» block is live/object-wide and excluded from doc_hash — is that the right trade?
- **Status:** RESOLVED (acts-fix, 2026-08-17) — deliberate design decision, logged so it isn't
  "fixed" back into a bug.
- **Since:** Acts-fix iteration (2026-08-17)
- **Context:** The rewritten «ДОВІДКОВО» reference (виконано з початку / за кошторисами / залишок)
  is sourced from the SAME live, object-wide queries as the economy works axis, so PDF and app can
  never disagree. But those figures grow as *later* acts/estimates sign, while `doc_hash` (Prompt 5)
  hashes the whole rendered PDF — so if the block were hashed, a signed act would stop reproducing
  its own hash the moment any later act signed.
- **Resolution / rationale:** The canonical (hashed) render passes `cumulative = null`, so the block
  is **excluded from doc_hash** — it is an informational, live, object-wide reference, explicitly NOT
  part of the tamper-evidence guarantee. The client's binding acceptance (priced works table, totals,
  signatures) IS hashed. Alternatives rejected: freezing the figures onto the act at sign time
  contradicts the codebase's "progress is never denormalized" rule and re-introduces drift between PDF
  and app; leaving the block in the hash breaks reproducibility for every multi-act object. If a
  regulator ever needs the reference itself to be tamper-evident, the freeze-at-sign approach is the
  fallback — but only then.

### Do masters work on budget (state-funded) objects → is a КБ-2в act needed?
- **Status:** OPEN — needs field validation before building anything
- **Since:** Acts iteration, Prompt 5 (2026-08-16)
- **Context:** The work-completion act shipped (Prompts 3–5) is a **free-form** «Акт виконаних робіт»,
  which is the correct and sufficient primary document for private/commercial subcontracting (ст. 882
  ЦК). State-funded / budget construction, however, is legally required to use the **КБ-2в (форма
  ДБН)** «Акт приймання виконаних будівельних робіт» + **КБ-3** «Довідка про вартість» — a rigid
  form tied to ДСТУ Б Д.1.1 estimating, with коефіцієнти, накладні, прибуток, etc. Our masters are
  individual contractors / ФОП doing apartments and private houses, for whom КБ-2в is overkill and
  usually not required.
- **Notes / options:** Before investing in КБ-2в generation (a large, form-rigid feature): validate
  whether ANY meaningful share of our masters take budget/subcontract-to-a-general-contractor jobs
  where the GC demands КБ-2в. If yes → a separate export format on top of the existing act data, not
  a change to the free-form act. If no (the likely answer) → leave it; a free-form act is what our
  segment needs. Do NOT build speculatively.

### Additional works vs. a replacement estimate — how not to double-count income
- **Status:** OPEN — the REPLACES half got a real (partial) answer; ADDITIONAL is still manual
- **Since:** Payments-economy-portal iteration (2026-08-07)
- **Update (economy-rework iteration, 2026-08-09):** the REPLACES case got a real mechanism for
  its most common shape — signing a duplicate whose parent is STILL signed now auto-reopens the
  parent to DRAFT (`estimates.superseded_by_estimate_id`, V95) instead of relying on the master to
  notice and untick `count_in_economy` himself. A DRAFT doesn't show as an economy "act" at all, so
  double-counting the two is now structurally impossible for THIS shape — the answer turned out to
  be "detect it and change state," not "add a relationship field" as guessed below. What's still
  open: this only fires when signing triggers it (both sides went through client-portal signing) —
  a master manually duplicating without a second signature, or the genuinely ADDITIONAL-work case
  (both should stay signed and both should count), still has no dedicated UI signal and falls back
  to the plain `count_in_economy` toggle exactly as before. See
  [iteration-economy-rework.md](iteration-economy-rework.md) for the exact boundary of what V95
  covers.
- **Context:** "Зміни" on a signed object (mid-job additional works, or a scope change) becomes a
  new estimate today (duplication, V85, already exists) rather than mutating the signed act. But
  nothing distinguishes "this new estimate is genuinely ADDITIONAL work, add its income to the
  object total" from "this new estimate REPLACES part of what the signed one covered, don't just
  sum them" — a master flagging both `count_in_economy` risks the object's contracted total
  reading as more money than was actually agreed. Deliberately left to the master's manual
  `count_in_economy` toggle for now, per his own instruction while scoping this iteration.
- **Notes / options:** Needs a real decision, not a UI nicety — possibly a relationship field
  (`ADDITIONAL` vs `REPLACES` vs plain `PARENT`/`DUPLICATE` as today) that the economy sum can
  reason about instead of a bare boolean. Related to the sibling "Зміни / додаткові роботи" idea
  and to "nothing shows WHAT differs between a parent estimate and its marked-up copy" above — all
  three are facets of "the object's signed estimates aren't independent, but economy sums them as
  if they were."

### Reopen: hide the UI vs. remove the flow entirely
- **Status:** RESOLVED (2026-11-23) — back in the UI after two masters asked to fix or delete a signed
  estimate. Owner ruling: allowed with payments on the object (they stay; «За договором» leaves the
  estimate out until it is signed again, and the confirmation says so); any act not REJECTED refuses
  it, a DRAFT one with «спершу видаліть чернетку акта». See
  [iteration-percent-bases-crew-additions.md](iteration-percent-bases-crew-additions.md).
- **Since:** Payments-economy-portal iteration (2026-08-07)
- **Context:** Owner-only `reopen` (SIGNED → DRAFT) is now hidden from both UI locations (the
  editor's signed banner, the object row menu) behind `REOPEN_ENABLED = false` consts, while the
  backend endpoint stays fully live — the master's explicit instruction was "hide for now, might
  come back." Signed-estimate changes now route through duplication (V85) instead.
- **Notes / options:** If reopen never comes back, the honest next step is deleting the endpoint,
  its tests, and the two flags outright rather than leaving a permanently-false const in two files.
  If it does come back, it likely wants a gate rather than a bare toggle — e.g. only within N days
  of signing, or only before any payment has been recorded against the object (reopening an
  estimate with money already logged against it is a different, riskier situation). Revisit when
  the master decides.

### Unforeseen (manual-source) expenses — bring the section back
- **Status:** RESOLVED (economy-rework iteration, 2026-08-09)
- **Since:** Payments-economy-portal iteration (2026-08-07)
- **Context:** The itemized MANUAL-source expense list, its `spentManual` tile, and the "+
  Непередбачувана витрата" button are hidden behind `UNFORESEEN_EXPENSES_ENABLED = false`
  (`ObjectEconomySection.tsx`) as part of the economy-tab redesign — data and endpoints are
  untouched, only the UI is gated off, pending the master's decision on the redesigned tab's final
  shape.
- **Resolution:** The redesigned tab's shape landed — `Прибуток = contracted − Σ all expenses`
  (economy-rework iteration) needs a master to be able to log ANY expense, materials or otherwise
  (crew wages as LABOR now double as the бригадир margin's replacement, see the "Duplicate with
  markup" CLAUDE.md note), so hiding manual entry was no longer just a UI nicety — it would starve
  the new profit formula of half its input. The flag is removed; the add-expense button and journal
  list are unconditionally visible.

### Object economy: Прибуток/Витрати parked again — needs an honest earnings model
- **Status:** RESOLVED (2026-09-24, crew-margin iteration) — **removed, not un-parked**, and replaced
  by a figure that needs no journal. Reading the code settled it: no screen in the app adds an
  expense against an OBJECT (`object_expenses` fills only from act receipts and a till receipt
  flipped to «моя витрата»; crew pay goes to «Мої гроші» as a `CREW` row with no object), so the
  formula had no inputs and would have read ≈ «За договором» for everyone — while the бригадир who
  records everything would have got a number that disagrees with «Мої гроші». «Скільки я заробив» is
  answered there, where it counts everything. The object now shows «Бригаді / Твоя націнка» on a
  marked-up copy, computed from `estimate_items.source_unit_price` (V85) — from what the master
  TYPED, not from what he remembered to record. See
  [iteration-economy-crew-margin.md](iteration-economy-crew-margin.md).
- **Since:** Economy-hide-internals iteration (2026-08-09)
- **Context:** Full circle from the item above — after a live trial, the very formula that
  justified un-hiding the expense journal (`Прибуток = contracted − Σ all expenses`) turned out to
  read as "what I earned" without actually being that: it never accounts for what a master pays
  his crew unless he remembers to log it as a LABOR expense, so a бригадир who forgets sees a
  profit figure that's really his gross, not his take. `ObjectEconomySection.tsx`'s
  `INTERNALS_ENABLED = false` hides the Прибуток/Витрати card and the expense journal again;
  backend (`ObjectExpenseService`, `ObjectEconomyInternalsResponse`) is fully live and untouched.
- **Notes / options:** Needs a conversation with the master about what "заробіток" should actually
  mean before this comes back — candidates: require a LABOR entry (or a crew-cost field) before
  showing profit at all; split "gross" (current formula, clearly labeled) from a "net" that
  subtracts a mandatory crew-cost figure; or drop the profit figure entirely and show only
  aggregate expenses (no derived "earnings" claim at all). Whichever shape wins, flip
  `INTERNALS_ENABLED` back to `true` — no other code change needed, the data path was never
  touched.

### Drop `estimates.deposit_amount` once the V93 migration is stable
- **Status:** OPEN
- **Since:** Payments-economy-portal iteration (2026-08-07)
- **Context:** V93 migrated every `deposit_amount > 0` into a `project_payment` row and nothing
  in the app reads the column for new math anymore (`EstimateUpdateRequest`, `PublicPortalView.
  Section`, and the deposit-derived economy math were all removed from the write/read paths this
  iteration). The column itself was deliberately left in the schema rather than dropped in the
  same migration — a safety margin in case the data migration needs a second look in production.
- **Notes / options:** Once the migration has run in production and the totals have been
  spot-checked (Σ deposits before = Σ `project_payment.paidAmount` after, per the drill this
  iteration's tests already assert against test data), a follow-up migration can drop the column
  and the now-dead `Estimate.depositAmount` field/getter. Low risk, just sequenced after real
  data has proven the migration correct.

### Drop `project_payment.paid_amount`/`paid_at` once V100 is stable
- **Status:** OPEN
- **Since:** Payments plan/fact iteration (2026-08-11)
- **Context:** Same pattern as the item above, one layer up: V100 moved fact from
  `project_payment.paidAmount`/`paidAt` into `payment_receipt`, and nothing reads the two old
  columns for new math anymore (`ProjectPaymentResponse`/`ProjectPaymentRequest` dropped both
  fields, `PaymentService` never writes them). Left in the schema — `@Deprecated` on the entity
  fields, `COMMENT ON COLUMN` in V100 — as a safety margin, same reasoning as the deposit-column
  item.
- **Notes / options:** Once the V100 data migration has run in production and been spot-checked
  (`PaymentReceiptMigrationOnLiveDataIntegrationTest` already asserts Σ=Σ against planted test
  data), a follow-up migration can drop both columns and the now-dead
  `ProjectPayment.paidAmount`/`paidAt` fields.

### V100 data migration: is "Вже отримано" → plan+equal-receipt the right read?
- **Status:** OPEN
- **Since:** Payments plan/fact iteration (2026-08-11)
- **Context:** The old one-step "Вже отримано" create (plan `amount` and fact `paidAmount` set
  equal at creation) becomes, after V100, one `project_payment` row plus one `payment_receipt` that
  closes it exactly — indistinguishable from a plan a master entered first and then paid off in one
  go. This reads as correct (a closed stage either way), but is a genuine modeling choice, not a
  fact — flagging it explicitly rather than deciding silently.
- **Notes / options:** Revisit only if a real master's history looks wrong after the migration —
  the drill (Σ paid_amount before = Σ payment_receipt.amount after) proves the money is right
  either way; this item is only about whether the resulting SHAPE (one closed stage vs. some other
  representation) tells the right story.

### Portal: how to show an unplanned receipt or a RESERVE overpayment
- **Status:** RESOLVED (2026-08-11, same day — found live)
- **Since:** Payments plan/fact iteration (2026-08-11)
- **Context:** V100 added two shapes the portal's `PaymentsCard` had no distinct way to show:
  an unplanned receipt (no matching plan stage, e.g. "Частково за матеріали") isn't a stage the
  client's payment schedule expects, and a RESERVE-resolved overpayment reads as a stage that
  received more than planned ("7 000 з 5 000"). This surfaced immediately on first live use — a
  master tested a 2 700 ₴ unplanned receipt and the client-facing portal showed "Отримано 11 700"
  with itemized rows only summing to 9 000, no explanation for the gap.
- **Resolution:** `PublicPortalView.PaymentsCard` gained `unplannedReceipts: List<UnplannedReceiptRow>`
  (`label`/`amount`/`receivedAt`) — `PublicEstimateService.buildPaymentsCard` reads them from
  `PaymentReceiptRepository.findByProjectIdOrderByReceivedAtAscCreatedAtAsc`, filtered to
  `planPayment == null`. Rendered as their own line items on the portal (`static/portal/index.html`'s
  `renderUnplannedRow`, same row styling as a plan stage, always a green "received" dot, no due-date
  condition — just the label and date). Isolation test's exact field-list updated. The RESERVE case
  needed no code change — `renderPaymentRow`'s `amountText` already prints `received з amount`
  unconditionally, so an over-received stage already read as "7 000 з 5 000" with no special-casing.

### Overpayment TRANSFER: no cascade if the surplus itself overflows the next stage
- **Status:** OPEN
- **Since:** Payments plan/fact iteration (2026-08-11)
- **Context:** `PaymentService.addReceipt`'s TRANSFER resolution moves the surplus onto the single
  next open stage, even if that surplus is itself bigger than the next stage's own remaining amount
  (the next stage would then read as its own over-received "X з Y", with no further prompt). This
  was a deliberate simplicity choice, not an oversight — the prompt that shipped this iteration
  called it out explicitly: no cascading through multiple stages, the master gets a fresh chance to
  resolve it the next time they touch that stage.
- **Notes / options:** Leave as-is unless a real multi-stage overpayment case shows this reads as
  broken rather than "resolve later" — the next-open-stage lookup + resolution flow already handles
  it correctly on a second pass, just not automatically in one submission.

### Raw receipt-as-photo sharing — which plan tier gates it
- **Status:** RESOLVED
- **Since:** Payments-economy-portal iteration (2026-08-07)
- **Context:** `RECEIPT_IMPORT` (parsing a receipt's line items into an estimate via LLM vision) is
  a PRO feature with its own photo budget (`MAX_RECEIPT_PHOTOS_PER_OBJECT`, 0 for FREE today). This
  iteration adds a second, unrelated capability — sharing a receipt PHOTO with the client as-is, no
  parsing, just proof of spend (portal + PDF appendix) — reusing the same `RECEIPT` photo source.
  Whether "just show the client a receipt photo" should be free (client-facing value, same spirit
  as the payments card) or stay behind the existing PRO receipt budget was left unresolved rather
  than silently decided.
- **Notes / options:** If it should be FREE, it needs its own limit/gate separate from
  `RECEIPT_IMPORT`'s parsing budget (today they share one photo-count ceiling by virtue of sharing
  `source=RECEIPT`). If it should stay PRO, the current shared-budget behavior already does that
  and nothing changes. Revisit when the master decides; today the receipts folder + share-toggle
  ships gated exactly the same way `RECEIPT_IMPORT` already was.
- **Update (act-receipts round 2, 2026-08-21):** a third consumer now shares the same budget. An act
  receipt's photo is mandatory (`WORK_ACT_RECEIPT_PHOTO_REQUIRED`) and its own `storage_key` is
  act-scoped, but «Зберегти фото чека також у розділі Фото» copies it into the object's «Чеки»
  folder as an ordinary `source = RECEIPT` `ProjectPhoto` — so it draws on
  `MAX_RECEIPT_PHOTOS_PER_OBJECT` exactly like a parsed receipt does, even though nothing was
  parsed. The copy is fail-soft (`REQUIRES_NEW` + catch at the caller: a hit cap skips the copy,
  never fails the receipt). That sharpens the same undecided question rather than changing it —
  proof-of-spend photos and LLM parsing still share one ceiling.
- **Resolution (2026-08-23): sharing a receipt PHOTO is FREE, reading it is what costs.** The
  question was decided in two steps, and the shared-ceiling worry dissolved with it. (1) The photo
  side went FREE when the photo-folders round found `MAX_RECEIPT_PHOTOS_PER_OBJECT = 0` for FREE —
  a leftover from when only the PRO import could mint a `RECEIPT` photo — and raised it to **5**,
  the same as progress photos, on the reasoning that FILING a receipt photo calls no LLM. So proof
  of spend (portal + PDF appendix + the «Чеки» folder + an act receipt's gallery copy) is free
  within that cap. (2) The recognition side split per MODE (master decision, same day): the meta
  pass — label/date/total off the footer, haiku — is FREE, and only `withItems` (the item table,
  sonnet) sits behind `Feature.RECEIPT_IMPORT`. The two capabilities therefore no longer share one
  gate at all: the photo budget bounds photos, `Feature.RECEIPT_IMPORT` bounds the expensive read,
  and the newly-FREE cheap read is bounded by `ReceiptScanRateLimiter` (30/hour per account),
  because it persists nothing and no business counter would otherwise touch it. The separate
  limit/gate this item asked for exists; nothing is left undecided. **(3) 2026-08-28: the item mode
  was removed from the ACT path entirely** (`docs/iteration-receipts-batch.md` §15), so what is left
  there is one free footer read bounded by the rate limiter alone; `Feature.RECEIPT_IMPORT` now
  gates only the estimate-side receipt import, where the positions are the point.

### Client payment reminders (email / portal)
- **Status:** OPEN
- **Since:** Payments-economy-portal iteration (2026-08-07)
- **Context:** The new payment schedule shows the master an OVERDUE status and a due-date
  condition, but nothing proactively nudges the **client** — no reminder email, no portal banner
  when a due date has passed. Today the master has to notice and follow up out-of-band, same as the
  existing one-way client-messages inbox.
- **Notes / options:** A due-date-passed reminder email to the client (if an email is on file) is
  the natural first version, mirroring the trial/auto-renew reminder pattern (`@Scheduled`, dedup
  stamp so it fires once). Needs product sign-off on tone — the in-app wording deliberately avoids
  "ви винні"; a reminder email would need the same care. Not built; wanted but unscoped.

### Recalculating a payment schedule when the estimate total changes
- **Status:** OPEN
- **Since:** Payments-economy-portal iteration (2026-08-07)
- **Context:** A payment split is computed once from the contracted total at creation time and then
  stored as plain numbers — deliberately not a live percentage (percentages that recompute
  silently on estimate changes are exactly the failure mode `base_origin_label`/frozen-% provenance
  exists to avoid elsewhere in this codebase). Today the UI plan calls for a soft "Кошторис змінився
  (було X, стало Y) — перерахувати графік?" nudge, but the nudge itself is not wired up this
  iteration — a contracted-total change today leaves an existing schedule exactly as it was, with
  no prompt.
- **Notes / options:** Compare the summary's live `contractedTotal` against the sum of existing
  `project_payment.amount` rows; if they diverge, surface the nudge with a "recalculate" action that
  re-runs the split against the new total (same preset/custom percents, if recoverable, else prompt
  for a fresh split). Low risk to build once wanted — the split-computation code already exists and
  is idempotent to re-run.

### The "up to 10 sheets" cap is written in three places
- **Status:** OPEN
- **Since:** Import-quality run (2026-08-03)
- **Context:** `ProjectImportService.MAX_PDF_PAGES`, `SketchReviewSheet.MAX_SHEETS`, and the literal
  «до 10 аркушів» inside `error.import.too-many-pages` in both message bundles. `SketchImportService`
  already borrows the backend constant, so the server side is one number — but the PWA's copy and
  the message text are independent, and changing the cap means remembering all three.
- **Notes / options:** Low priority while the number is stable. If it moves: serve the cap from
  `/api/plan/limits` (the PWA already reads that for every other cap) and make the message take it
  as a `{0}` argument rather than spelling it out.

### Auto-hint to complete an object when Отримано ≥ За договором
- **Status:** OPEN
- **Since:** Object-status-unification iteration (2026-08-09)
- **Context:** The prompt's own doc list asked for this as a follow-up: once a master has been paid
  in full (`payments.received >= payments.contractedTotal`), the object is very likely done, but
  nothing suggests "Завершити?" — the master has to remember the ⋮ menu action himself.
- **Notes / options:** A small banner/toast on the object page (or the Економіка tab, where the
  payment totals already render) when the condition is met, offering the same `PATCH .../status`
  (COMPLETED) the manual "Завершити" action already uses — no new endpoint. Careful with the
  wording: a suggestion, not a nag repeated every visit (dismiss-once, or only show while the
  object isn't already COMPLETED/CANCELLED). Deferred — this iteration shipped the manual actions
  only; the auto-hint is a distinct, smaller follow-up.

### Cancelled objects: no dedicated filter chip — should "Усі" hide them too?
- **Status:** RESOLVED (2026-08-20) — answered by the archived-objects reveal, which took the
  hidden reading for BOTH terminal stages: COMPLETED and CANCELLED are out of "Усі" by default and
  come back — with their own two chips — via the list's FAB, so a mis-cancel is always recoverable.
  The follow-up (FAB and chips disappearing together with the last archived object) is written and
  green locally, pending the master's own test before it lands.
- **Since:** Object-status-unification iteration (2026-08-09)
- **Context:** The prompt's own spec left this genuinely undecided — "Скасовані — окремо/сховано"
  (separate, OR hidden). This session chose the less destructive reading: CANCELLED gets no
  dedicated filter chip (a master rarely filters TO cancelled objects), but "Усі" still counts and
  shows them, so a mis-cancel doesn't make an object vanish from the UI with no way back.
- **Notes / options:** If the master would rather cancelled objects disappeared from "Усі" entirely
  (truly archived), that's a one-line change to `ProjectsPage.matches` — `f === 'ALL' ? p.stage !==
  'CANCELLED' : …`. Revisit once there's real usage — does anyone actually accumulate cancelled
  clutter in the list, or is out-of-sight-out-of-mind actually preferred?

### More InfoPopover spots (feedback-driven)
- **Status:** OPEN
- **Since:** Object-status-unification iteration (2026-08-09)
- **Context:** The prompt explicitly scoped placement to a curated list (status legend; contracted/
  received/remaining; act-not-counted note; payment Сума/Отримано + Дата-умова; the signed-estimate
  read-only banner; one on the portal) and said not to sprinkle it everywhere. Real usage will
  surface other non-obvious spots.
- **Notes / options:** Add placements as real confusion is reported, not preemptively — the
  component (`components/InfoPopover.tsx`) is already reusable, so a new spot is a 2-line addition
  (import + `<InfoPopover text=… label=… />`), not new plumbing.

### Competitor scan — «ПРОраб» (АПК) and «Смета М2»: what to take, what not to
- **Status:** OPEN
- **Since:** Catalog-picker iteration (2026-09-01) — the master who gave us «не класифіковано, не
  систематизовано, плоскі списки» named both apps in the same message, so this is his own reference
  point, not a market survey we invented.
- **Context:** Two Russian-market apps a master pointed at.
  **«ПРОраб»** (`ru.gvpdroid.foreman`, Gvpdroid; Lite 4.4★/41, Pro 5.0★/19): a works estimate and a
  materials estimate as **separate documents**, a large set of material calculators, an editable
  price list of work types, a coefficient/percent on the whole estimate, a notepad, local
  backup/restore, income/expense, save to file or e-mail.
  **«Смета М2»** (`com.kvadrat_m2.kvadratm2` / App Store `id1564662649`, «Квадратный метр», Тюмень;
  RuStore 4.2★/238, ~220k installs): projects → estimates per discipline, a rates section the master
  fills with his own work types and prices, **voice input** of work types, **step-by-step** position
  adding, room measurement incl. complex shapes with diagonals and a drawn scheme, object finances,
  **contract** generation (legal-entity requisites, contract date synced to the estimate date) and
  acceptance acts, export to PDF/Excel, crew mode with per-employee access.
- **What their users complain about — and it validates our direction, so do not "fix" it twice:**
  ПРОраб's reviewers ask for **search from the main section, «бо іноді не знаєш, у якому розділі
  позиція»**, and for **manual sorting instead of alphabetical** — both are exactly what the
  catalog-picker iteration shipped (search renders only the categories that hold a hit and the
  heading names the section; rows keep the master's own `sortOrder`). «Смета М2»'s sharpest
  complaint is that its work base is **«гола», without real prices** — every master types his own
  price list from scratch; our seeded per-trade catalog plus community prices
  (`price_insight_candidate`) is the answer to that, and it is a moat, not a nice-to-have.
  Their second complaint is functionality moved behind a subscription **after** people relied on it
  — a warning about how we ever re-gate a FREE capability.
- **Notes / options:** Three candidates are split into their own items below (material calculators,
  voice input, contract generation) so they can be promoted one at a time. Deliberately NOT taken:
  **separate works/materials estimates** (we carry `type` on the line and print grouped — two
  documents would double the signing and portal surface for the same money), and **crew mode /
  per-employee access**, which is the existing «Team plan: actual multi-user workspaces» item and
  must not be started from a competitor's screenshot. **Excel export** of an estimate is not
  currently anywhere — the nearest item is «Export the catalog back to xlsx»; note that both apps
  offer it and our answer today is a PDF plus the client portal, which is a *better* answer for the
  client and a worse one for a master who wants to edit the numbers elsewhere.

### Material calculators (quantity → how much material to buy)
- **Status:** IN_PROGRESS — promoted 2026-09-07 by the master. **Cut 1 shipped** (V126: the
  shopping list + material dictionary + norm schema + master parameters + the `LITRE` unit —
  [iteration-shopping-list.md](iteration-shopping-list.md)). **Cut 2 shipped** (V127: the DRYWALL
  norms, the estimate→materials engine with the two-rung lookup, the coverage report, and the
  result screen — [iteration-material-calculator.md](iteration-material-calculator.md) §20).
  **Cut 3 shipped** (V133: the drywall figures re-derived from the manufacturers' datasheets — §26).
  **Cut 4 shipped** (V137, 2026-09-23: the **TILING** and **PAINTER** norms — 99 of 167 tiling
  positions and 95 of 233 painting ones — the fourth `NormBasis` **THICKNESS** for everything sold
  per m² per mm, `default_param` so a missing parameter carries its own suggestion, and the two
  master habits that rescale a shipped coefficient — §27). **Cut 4 follow-ups shipped** (V138: the
  facade paint, wood enamel and clear varnish the survey turned out to have after all; V139,
  2026-09-24: the AREA behind a painted moulding, baguette and door, which needed no Java — see
  §28). **Cut 5 shipped** (V145, 2026-10-04: primer bought once, grout as geometry with
  `baseline_param`, a bound per question; then **V146**, 2026-10-06: the trade-review batch 1 —
  every tile format's own grout figure off the manufacturers' formula, the adhesive class and notch,
  wallpaper glue twenty times too high, ten more shared positions re-filed, five tiling bundles that
  primed nothing, and the engine's per-position waste —
  [iteration-trades-review-batch-1.md](iteration-trades-review-batch-1.md)). **Cut 6 shipped**
  (V147, 2026-10-06: the trade-review batch 2 — **FLOORING's first norms**, 52 of its 54 positions
  answered out of a standing zero, 36 new dictionary rows, the layout surplus in the coefficient
  while the master's cutting allowance stays his, and the five positions BUILDER ships too filed at
  `trade = NULL` — [iteration-trades-review-flooring-norms.md](iteration-trades-review-flooring-norms.md)).
  The item stays IN_PROGRESS: **the long tail (BUILDER, PLUMBING, ELECTRICAL,
  METAL, DEMOLITION) still has no norms at all**, and the gaps deliberately left inside the trades
  already covered are now just three — epoxy grout, the decorative plasters beyond короїд/баранець,
  and the hidden aluminium skirting — each with its looked-up ranges recorded in V138's and V139's
  headers so nobody repeats the search. FLOORING adds two of its own, both named in V147's header:
  «Машинна стяжка самовирівнююча» (two incompatible products behind one name — a rename first) and
  «Монтаж та виготовлення ніші під плінтус прихованого монтажу» (a system we do not name). The §19
  audit left three things open for the master — the box/slope/niche parameters, whether «Каркасна
  звукоізоляція» plus «Монтаж ГКЛ на стелю» for one ceiling should be flagged as a possible
  double-count, and how the coverage report should word a position that is size-driven by nature.
- **Since:** Catalog-picker iteration (2026-09-01), from the competitor scan above.
- **Context:** This is ПРОраб's centre of gravity and the widest functional gap between us: mortar
  and concrete, brick, drywall ceilings / walls / partitions, tile with adhesive, wallpaper, slat
  ceiling, laminate **with a layout scheme**, linoleum, MDF/PVC panels, skirting, dry floors,
  decorative plaster. «Смета М2» does the same from the other end — by the time the measurement is
  finished it has issued a **«счёт на черновые материалы»**. We compute the quantity for a WORK line
  (Заміри, and the per-line calculator) and nothing at all derives the MATERIAL quantity from it.
- **Notes / options:** Related, do not duplicate: «Measurement → quantity calculator on estimate
  lines» (IN_PROGRESS) and «Material metrics per object» (OPEN) — the first is the input side, this
  is the output side. Likely first cut: the trades we already seed (DRYWALL sheets / profile /
  screws / putty per m² of a partition, TILER adhesive + grout, PAINTER primer and paint per m² per
  coat), frontend-only like the per-line calculator, no migration. **The risk is the norms, not the
  code**: a consumption norm we invent and the master bills is worse than no norm at all, so a norm
  must be visible («0.9 kg/m² × 2 шари»), editable per master, and never silently baked into a
  price. Ask the master which materials he actually miscounts before building the long tail.
- **Plan drafted (2026-09-01), status deliberately still OPEN — nothing is built:**
  [iteration-material-calculator.md](iteration-material-calculator.md). Its load-bearing decisions:
  a norm hangs off a catalog **position** (a tech card) rather than living in a standalone
  calculator screen — viable only because V116 made a position's name state its variant («в 1 шар» /
  «Q3» / «Q4»), so the parameters a separate screen would ask for are already answered; the
  **prerequisite is seeding a brand-free, price-free MATERIAL catalog**, since V81 made the default
  works-only and a norm needs something to point at; the value is in **waste %, package rounding and
  visible arithmetic**, not in the multiplication; the backend computes so no **third** mirrored
  formula is created, and the calculation **writes nothing** (the existing add-items path commits
  it), so there is no new offline entity. Cut 0 is not code: get the master's own norms for 10–15
  positions, the way the drywall PDF arrived.
- **Sourcing direction (master, 2026-09-02):** «в інтернеті є багато сервісів які дають ці
  калькулятори, будемо щось шукати» — so Cut 0 has a second half beside his own numbers: survey what
  the existing online calculators actually use. Read them as EVIDENCE, not as a source to copy: a
  published norm with no stated basis is exactly the invented number this item warns about, and most
  of those services are selling one manufacturer's material. What a survey is good for is the SHAPE
  (which parameters a trade's calculator asks for, what waste % is conventional, how packages round)
  and for spotting where several independent services agree — a norm three unrelated calculators and
  the master all put in the same range is one we can ship. Where they disagree, his number wins.
- **Decisions taken 2026-09-07 (master), all recorded in the iteration doc:** norms come from
  **his own practice**; **DRYWALL first**, then PAINTER/TILING, then **FLOORING** (added the same
  day, §9 Cut 2b); **FREE entirely**, no plan gate; **both outputs** are needed — «Додати в
  кошторис» AND «Список покупок». Two rules were added on top of the plan: **§15 — every parameter a
  norm needs but the position name does not carry is ENTERABLE, has a default, and the default is
  announced with a warning, never applied silently**; and **§16 — the shopping list is SAVED**, per ESTIMATE, which
  retires the plan's «the calculation writes nothing» claim (deriving stays a pure read; saving is a
  separate explicit write). Two further master rulings the same day: **the list is NOT money** — it
  never reaches the economy, receipts still arrive by fact through the act chain; and **the list
  belongs to the ESTIMATE**, because the estimate is what you build first and the materials are
  counted off it.
- **Defect found and closed 2026-09-23 (V137), worth keeping in the log because it hid for four
  cuts:** `master_material_pref` shipped SIX keys in V126 and the calculator read **two** of them —
  and **no screen ever called `/api/me/material-prefs` at all**, so even `GKL_SHEET`, which the
  calculator does read, could not be answered. A habit that is never read is invisible from both
  ends: the field looks answered and the figure never moves. The lesson generalises past this
  feature — **a stored preference needs a reader and a door in the same round it gets a column**,
  or it is worse than absent. §15's «announced, never silently applied» is what
  `MissingParameter.suggested` now implements for the one parameter that has an honest default.

### A personal consumption norm — when does a master get to override one
- **Status:** RESOLVED (2026-09-08) — option (a), «Моя норма, назавжди», shipped: an explicit
  control on the arithmetic line, forked on write like V113, no migration needed. Option (b) (offer
  after N corrections) is dropped, not deferred — no edit logging ships.
- **Since:** Material-calculator prompt v4 (2026-09-07)
- **Context:** Cut 1 ships **default norms only** (`material_norm.owner_id IS NULL`). The master can
  edit the *result* — every number on the calculator screen is editable, and an edited shopping-list
  row is never overwritten by a recalculation — but he cannot edit the norm itself. A master who
  spreads 25 kg of adhesive per m² where the norm says 5 will correct the same figure in every list,
  forever. That contradicts the decision that norms come from the master's own practice, so the
  column is reserved now rather than bolted on later.
- **Notes / options:** The growth path is fixed and must not be replaced by an ad-hoc "master
  coefficient" beside it: `material_norm.owner_id NULL = default`, forked on write exactly like
  `template_default_override` (V113) — the master's row hides the default under the same natural key.
  Open part is the **trigger**, not the mechanism: (a) an explicit «моя норма» control on the result
  row, discoverable but one more thing to learn; (b) offer it after the same figure is corrected N
  times (N=3?), which needs the corrections to be recorded somewhere they currently are not; (c) do
  nothing until a real master asks. (b) is the best fit for a non-technical audience but is the only
  one that needs its own storage — decide before cut 2, since (b) means logging edits from cut 1.
  **V128 does not move this** — a recalculation now parks its figure on the edited row
  (`suggested_quantity`) and the master answers ACCEPT / KEEP_MINE, but the answer is applied and
  discarded, never counted. Option (b) still needs storage that does not exist.
  **2026-09-08 — the master chose (a) («Моя норма, назавжди») and it is built**: an explicit control
  on the arithmetic line, forked on write as described above, **no migration needed** (V126 already
  put `owner_id` inside `ux_material_norm`). Resolution is a read-path collapse (`preferOwn`), not a
  third ladder rung. Option (b) is dropped, not deferred — no edit logging shipped. Ready to close
  as RESOLVED on the master's word; see `docs/iteration-material-calculator.md` §21.

### Trade-by-trade review (`TRADES-REVIEW.md`) — batches 1-8 shipped, batches 9+ open (V169 last)
- **Status:** IN_PROGRESS — batch 1 (§4.1 + §1.8) shipped as **V146**, 2026-10-06, see
  [iteration-trades-review-batch-1.md](iteration-trades-review-batch-1.md); batch 2 (§4 item 1 —
  FLOORING's norms + the §3.5 dictionary) as **V147**, same day, see
  [iteration-trades-review-flooring-norms.md](iteration-trades-review-flooring-norms.md); batch 3
  (§4 item 4 — every default bundle as a job sequence, 115 → 102, 141 positions added) as **V148**,
  2026-10-07, see [iteration-trades-review-bundles.md](iteration-trades-review-bundles.md); batch 4
  (§4 item 3 — BUILDER's first norms, 106 of 229 positions answered, 28 dictionary rows) as **V151**,
  2026-10-13, see [iteration-trades-review-builder-norms.md](iteration-trades-review-builder-norms.md);
  batch 5 (PLUMBING's first norms, 60 of 176 answered, plus the STEP basis) as **V152**, same day,
  see [iteration-trades-review-plumbing-norms.md](iteration-trades-review-plumbing-norms.md); batch 6
  (ELECTRICAL's first norms, 92 of 177 answered) as **V153**, same day, see
  [iteration-trades-review-electrical-norms.md](iteration-trades-review-electrical-norms.md); batch 7
  (DEMOLITION's norms, 44 of 55 answered, mostly recorded verdicts) as **V154**, same day, see
  [iteration-trades-review-demolition-norms.md](iteration-trades-review-demolition-norms.md); batch 8
  (METAL's first norms, 19 of 56 answered — every trade now has norms) as **V155**, same day, see
  [iteration-trades-review-metal-norms.md](iteration-trades-review-metal-norms.md); METAL's last
  bundle («Антресоль / майданчик», V156 — the other six were already V148's), same file; the
  price anomalies (14 library prices, nine anchored in our own catalog and five looked up) as
  **V157**, see [iteration-trades-review-price-anomalies.md](iteration-trades-review-price-anomalies.md).
- **Since:** 2026-10-06, a trade-by-trade read of the catalog, the bundles and the norms across all
  nine trades against a clean V145 DB.
- **Context:** batch 1 took only what buys the WRONG QUANTITY today — eleven data corrections plus
  the calculator-engine gaps of §1.8. Batch 2 took FLOORING from zero norms to 52 of 54 positions
  answered. What the review found and both batches deliberately left:
  - ~~norms for the trades that had none at all~~ — **done**: BUILDER V151, PLUMBING V152,
    ELECTRICAL V153, DEMOLITION V154, METAL V155 (METAL's primer/enamel on KG positions waits for an
    «area from mass» basis, kg × m²/t of the section; rebar waits for a «kg per m³» parameter) (the same gap the «Material calculators» item above tracks);
  - **FLOORING's §3.3 — the new positions V148 did not need for a bundle** (V148 added 14 of them
    with norms), plus the new LINEAR_METER damper-tape row;
  - ~~template ordering + the protection and cleanup steps~~ — **done in V148**;
  - **V148's leftovers:** the 141 new positions carry ORIENTIR prices (report midpoints; 40 ₴/м²
    cleanup, 600 ₴/м³ debris, 200 ₴/шт door protection outside TILING/PAINTER) to be settled by
    `price_insight_candidate`; ~~DEMOLITION's «Вантаження сміття в авто» (950/м³) double-counting
    haulage~~ — 200 since V157; METAL's «Виготовлення металевого каркасу сходів» at 900 ₴/шт only
    makes sense per step (a rename's job, V157 left it); piles, ФБС, monolithic work and the
    mineral-wool facade have no BUILDER bundle (owner ruling 6); ~~the five trades still without
    norms~~ — all normed by V155; still unpriced by a source: BUILDER's 1350 × 19 and 630 × 5,
    «Виготовлення терас веранд комплекс» 11 800/м², «Підйом будматеріалів на поверх» 263 (unit);
  - ~~catalog additions, renames and descriptions~~ — **done in V158-V166** (2026-10-13, see
    [iteration-trades-review-catalog.md](iteration-trades-review-catalog.md)); ~~de-duplication~~ —
    **V167**, 107 intra-trade pairs out of the library on the owner's word; ~~cross-trade pairs~~ —
    **V169** (2026-10-14), eleven pairs merged by renaming the loser trade's row in place (PAINTER ↔
    DRYWALL framed insulation, clinker, stone, quartz primer, BUILDER ↔ METAL profiled sheet, …);
    METAL posts and the stair frame stay apart (their content differs) with the other leftovers in
    [iteration-trades-review-catalog.md](iteration-trades-review-catalog.md). Original note: catalog additions, de-duplication and descriptions, and the renames (FLOORING's own §1b:
    «Монтаж утеплювача» says nothing about where, and the hidden skirting ships as a complex beside
    its two parts, so an estimate carrying all three double-buys);
  - ~~the shared-position re-filings beyond the ten~~ — **done in V169**: every norm on a position
    two or more trades ship is trade-less (77 keys; the last trade-bound ones were three DRYWALL
    verdicts PAINTER shares).
- **Notes / options:** the owner's two rulings from batch 1 stand for the later ones — grout is the
  «гібрид» (it stays on the laying positions; a grouting step that follows laying is a recorded
  «consumes nothing» verdict) and the deep primer belongs to the standalone «Грунтування» position
  while product primers stay on theirs. Batch 2 adds a third that generalises: **a shipped norm
  carries 0 waste** — its own `waste_percent` OVERRIDES the master's habit, so the layout surplus
  goes in the coefficient and the cutting allowance stays his. A later batch that INSERTs a
  `catalog_templates` row **must re-run V118's ranking verbatim** — V148 is the first batch that
  did. A fourth ruling from batch 3: **a later RENAME must rewrite the bundle lines in the same
  migration** — several V148 lines ride names the reports want renamed (plumbing chases,
  «Установка кранів», «Установка змішувача прихованого типу для душа (біде)»), and a renamed
  position without its lines prices them at 0 ₴.

### The calculator's per-position figure entered on the estimate line itself
- **Status:** OPEN
- **Since:** 2026-10-13, the owner's idea while batch 5 was planned
- **Context:** a thickness, a section and (since V152) a loop spacing are asked on the «Матеріали»
  screen, per estimate line, and stored in `estimate_material_param` (V142). The owner asked for the
  same figure as a field (or a dropdown with «свій») right in the line editor, so one position
  covers every variant and the master enters it once while pricing.
- **Notes / options:** no new storage — the editor would write the same `estimate_material_param`
  row the calculator already reads, shown only on lines whose norm has a THICKNESS / SECTION / STEP
  basis. Caveats: the PRICE does not follow the figure (a 30 mm plaster is dearer than 15 mm, and the
  line has one price), so it drives materials, not money; tile FORMAT stays separate positions
  because masters price large formats differently. Touches the PWA editor, the offline outbox and
  possibly the client-facing name/PDF. Its own iteration.

### The calculator bases the review asked for and batch 1 did not add
- **Status:** RESOLVED (2026-10-13) — STEP shipped in V152; LENGTH, REINFORCEMENT and CHASE_SECTION
  in **V168** ([iteration-calculator-bases-v168.md](iteration-calculator-bases-v168.md)). «Area from
  mass» was dropped on purpose: METAL's bundles price primer and paint as their own m² positions, so
  a norm on the kg position would buy them twice.
- **Since:** `TRADES-REVIEW.md` §1.8 (2026-10-06)
- **Context:** §1.8 named five engine gaps. Batch 1 shipped two of them (per-position waste, and the
  grout exemption for a norm written for a wide joint) plus the perimeter bound nothing was reading.
  Four were still open, and each is a new `NormBasis` or close to one. **inverse-to-step shipped
  as `NormBasis.STEP` in V152** (underfloor pipe and clips); the other three remain:
  - **LENGTH** — a riser (стояк) is bought by the metre of pipe, not by the position's own unit;
  - **rebar in kg/m³** — a concrete volume times a reinforcement ratio, which is a norm whose basis
    is ANOTHER material's quantity;
  - **inverse-to-step** — screws, hangers, dowels: the quantity falls as the step grows, so the
    coefficient divides where every current basis multiplies;
  - **a chase's CROSS-SECTION** — штроба is width × depth × length, and SECTION today is one number.
- **Notes / options:** none of them is urgent in the way a wrong coefficient is — an absent norm
  shows up as «we do not answer this», which is honest, while a wrong one buys the wrong thing
  silently. The electrical demand the last one serves is also the one we deliberately refuse to
  answer as metres of cable (see the item in «Features in the catalog enum but not implemented»).

### Two catalog positions the review needs and batch 1 could not add
- **Status:** RESOLVED (2026-10-07) — V148 added «Монтаж кроквяної системи» (the pitched-roof bundle
  is complete again, with counter-battens and battens) and «Звукоізоляція стелі мінеральною ватою»,
  which took the wall wool's norm while the ceiling frame lost its own wool in the same migration.
  See [iteration-trades-review-bundles.md](iteration-trades-review-bundles.md).
- **Since:** `TRADES-REVIEW.md` §4.1 (2026-10-06)
- **Context:** two corrections came out half-done because the position they need does not exist:
  - **«Монтаж кроквяної системи»** — V146 §9 removed the «комплекс» rollup from «Покрівля
    двоскатна» because it was priced beside its own parts, and the rafter system is the part of it
    the bundle never had as a step of its own. The bundle is now correct and incomplete.
  - **a ceiling mineral-wool position** — V146 §2 removed the duplicate wool row from the WALL frame
    position only. The plan was both frame positions; the snapshot proved there is no ceiling wool
    position for the ceiling's wool to move to, so deleting it there would have bought nothing at
    all. The ceiling frame therefore still carries wool that a separate insulation step would own.
- **Notes / options:** both are `catalog_templates` INSERTs, so the migration that adds them **must
  re-run V118's ranking verbatim**, and the bundle lines must copy the names character for character
  — a bundle line resolves its price off the master's own `catalog_items` by `lower(trim(name))` and
  a miss applies the line at 0 ₴ **silently** (V112).

### Masters do not discover the FAB — a field report, not a hypothesis
- **Status:** RESOLVED (2026-09-08) — the estimate-editor redesign shipped (PWA 1.41.0), taking options (a), (c) and (d) together: `EstimateNextStep` names the next action in words at the end of the list, the FAB is a single direct «＋ Додати позицію» again, and every secondary action moved to a header ⋮. (b), the coach mark, was not built. **This is the estimate editor only** — the FAB on every other screen still opens a menu, and whether the same misread bites there is untested — reopen as a new item if a second field report says so. Details: `docs/iteration-estimate-next-step.md`.
- **Since:** 2026-09-07, master's own conversation with another master
- **Context:** «тільки що мав розмову з одним і він навіть не розібрався, що є фаб батон який має
  меню всередині і там можна поділитись з кошторисом з клієнтом, він просто кидав скріншоти
  кошторису по частинках». One real user never found the FAB at all, and fell back to sending the
  client screenshots of the estimate in pieces — while the product's single best feature, the client
  portal with online signing, sat one tap away behind a круглу кнопку. This is not a discoverability
  nitpick: the whole share → sign → act chain is unreachable for a master who does not open that menu.
- **Notes / options:** The FAB is used on **every** screen (`components/Fab.tsx`), so this is
  product-wide, not an estimate-screen bug. Directions, none chosen: (a) promote the one or two
  actions that matter most out of the menu into the screen itself, where content lives — a named
  button under the list beats a pill behind a «＋»; (b) a first-run coach mark, cheap but it teaches
  once and is skipped by exactly the people who need it; (c) an **empty/finished-state** call to
  action — an estimate with positions and no share link is a place to say «Надішліть клієнту» in
  words; (d) rename the button's affordance — a «＋» promises «додати», not «дії», which is arguably
  the whole misread. Related, and blocked by this: the material calculator's entry point
  (iteration-material-calculator.md §17) currently rests on the same assumption this report breaks.

### «Нагадати клієнту» has no semantics of its own — it is the share email sent twice
- **Status:** DEFERRED (2026-09-08) — the master dropped the action rather than the question: «для чого ми взагалі підняли те питання, думаю давай його пропустимо, не треба нічого ще раз нагадувати поки немає такого запиту». No reminder ships, and `SENT` gets a different primary action. Reopen only if a master actually asks for one.
- **Since:** estimate-editor-redesign recon (2026-09-08)
- **Context:** The redesign's `EstimateNextStep` gives the `SENT` state one primary action,
  «🔔 Нагадати клієнту». No reminder flow exists — there is no locale key and no endpoint for one.
  What does exist is `POST /api/estimates/{id}/share/send-email` (`ShareLinkService.sendByEmail`,
  rate-limited, reuses the existing link), so the cheapest implementation sends the client **the
  identical email a second time**: same subject, same body, «ось ваш кошторис».
- **Notes / options:** (a) re-send as is — free, ships with the redesign, but a client who ignored
  the first letter gets a copy that reads like a duplicate, not a nudge; (b) a `reminder` flag on
  the same endpoint that swaps subject and opening line («нагадуємо про кошторис …»), one template
  and one boolean, no new route; (c) a real reminder feature with its own history and «востаннє
  нагадано {дата}» in the footer block, which is the only variant that stops a master from sending
  four identical letters in a day (the rate limiter caps volume, not repetition). The footer block
  makes this visible for the first time — until now the action lived behind a FAB nobody opened.

### How a master measures a two-sided partition — RESOLVED by the master
- **Status:** RESOLVED (2026-09-08) — **the m² he typed IS the sheathing area, both sides included.
  Nothing is multiplied by 2.**
- **Since:** DRYWALL unit audit, cut 2 step 1 (2026-09-08)
- **Context:** «Монтаж конструкцій (перегородки 2 сторони) із гіпсокартону в 1 шар» is priced per m²
  at 800 ₴ while the one-sided «Монтаж гіпсокартону на стіни» is 430 ₴ — almost exactly double,
  which reads as «the m² is the partition face, the price covers both sides». Prompt B's norm table,
  on the other hand, is written «на 1 м² **обшивки**». The two contradict, and the gap is 2x on
  every sheet, screw and profile in four positions (straight and radius partitions, 1 and 2 layers).
- **Resolution (master's words):** «нічого множити на 2 не треба, якщо майстер вказав 20 м2, то це
  має бути метраж всієї перегородки з обидвох боків і це його вже проблема якщо він помилився, ми
  тут не вгадуємо, а використовуємо дані які він же сам ввів». The rule generalises past this one
  position: **the calculator never reinterprets a quantity the master typed.** Consequences for
  V127: ГКЛ is 1 m²/m² per layer against the entered figure, and the frame norms (CW/UW, TN25,
  ущільнювальна стрічка) are written per m² of **sheathing** too — roughly half of any handbook
  figure quoted per m² of partition face. Second half of the same ruling: **layers default to 1
  unless the position name says otherwise** («в 2 шари», «ГКЛ в два слоя» → 2), and whatever the
  calculator assumed **must be shown and must be editable on the result screen** — announced, never
  silent, which is §15 of the plan applied to an assumption rather than to a parameter.

### `EstimateStatus.REJECTED` is unreachable — there is no door a client or master can open
- **Status:** OPEN
- **Since:** estimate-editor-redesign recon (2026-09-08)
- **Context:** `EstimateStatus` carries `REJECTED`, but nothing in the product can produce it. The
  only write is `EstimateService.updateEstimate` (`if (req.status() == EstimateStatus.REJECTED)`,
  which also clears `countInEconomy`), so it takes a hand-made `PUT /api/estimates/{id}`. The client
  portal has no reject action at all (`static/portal/index.html` contains no `reject`), and the PWA
  ships only the type, a `danger` badge colour and the label «Відхилено» — no component sets it.
  Work acts, by contrast, do have a real path: `PATCH /api/acts/{id}/status`, `SENT → REJECTED`.
- **Consequence taken now:** `EstimateNextStep` does **not** build a REJECTED screen — REJECTED
  renders exactly like DRAFT (the estimate is editable and re-sendable), so there is one branch and
  no dead UI. If a door is ever opened, the state already has a home.
- **Notes / options:** (a) leave it — a signed estimate is the outcome that matters and a refusal is
  handled out-of-band, which is how masters work today; (b) an owner-side «клієнт відмовився» move,
  mirroring the act's `PATCH …/status`, so a dead estimate stops polluting the DRAFT/SENT working
  set without being deleted; (c) a client-side reject button in the portal, which is the loudest
  option and the one most likely to end a deal that a phone call would have saved. The question is
  product, not technical: **is a refusal a state we want to record at all?**

### A consumption norm must survive a position RENAME
- **Status:** OPEN
- **Since:** Material-calculator planning (2026-09-07)
- **Context:** A norm keys on the catalog position **name** (`lower(trim(name))`) — the same key a
  template item already resolves its price through. V116 and V121/V122 prove renames and deletions
  happen, and the failure is **silent**: the position still applies, the price still resolves, only
  the materials quietly stop appearing. That is the exact shape of the V118 bug where `missingItems`
  never set a rank — nothing errors, a column of output is just absent.
- **Notes / options:** (a) key the norm on the template id instead — wrong, because a master's own
  `catalog_items` row is not a template and V113 forks defaults on write; (b) keep the name key and
  make a rename **carry** its norms (an explicit UPDATE in the same migration that renames, plus a
  self-check inside the migration, the way V112 already self-checks its bundle names); (c) key on
  name but report coverage loudly, which §6 of the iteration doc requires anyway («норму знаємо для
  12 з 19 позицій») — so a lost norm shows up as a coverage drop rather than as silence. (b) + (c)
  together is the honest answer; (c) alone is the cheap safety net that must exist regardless.

### A calculator parameter is remembered on the DEVICE, not on the estimate
- **Status:** RESOLVED — V142 (2026-09-27): its own table `estimate_material_param`, option (b) in
  the shape the notes below argue for, but keyed on the POSITION rather than as a column (one line
  can be asked both a SECTION and a THICKNESS). `PUT …/materials/params` is a PATCH, one card at a
  time; a 0 forgets an answer; the GET merges the stored set under the query string's own and returns
  `answers` so the FIRST request on the second device already carries his figures. No
  `requireNotSigned` and nothing touches the estimate's `@Version` — answering a thickness is not an
  edit of the document. A duplicate carries the answers; a consolidation still asks. `localStorage`
  is gone. See [docs/iteration-material-calculator.md](iteration-material-calculator.md) §29.
- **Since:** 2026-09-26, master's own report (screenshot of «Матеріали — орієнтовно» on a tiling
  estimate): «коли я натискаю порахувати — воно рахує на основі того що введено, і наступний раз як
  я відкриваю діалог, знову просить порахувати, хоча на головній матеріали вже є купити… треба
  зробити так, якщо вже майстер натиснув розрахувати, то воно це діло запамʼятовує автоматично».
- **Context:** The calculation stores nothing by design (V127 — the GET recomputes, the two POSTs
  carry what the master left on the screen), so the three figures it cannot derive — the room's
  PERIMETER, a короб's SECTION (V131), a layer's THICKNESS (V137) — lived in React state and died
  with the screen. He typed 5 mm, tapped «Порахувати», sent the list, came back and the same card
  asked the same question with our `default_param` in it, while the shopping list already held the
  answer. **Shipped now (PWA, no backend change): `features/materials/useMaterialParams.ts`** keeps
  the raw strings he typed in `localStorage` under `materials:<estimateId>:params`, written on the
  tap of «Порахувати» (not on keystroke — that would store the «1» of «15»), read into the INITIAL
  state so the first request already carries them and the card never re-asks. Same round: the card
  no longer disappears once answered (an answered position is read back off `sources`, which carry
  `basis` + `param`), because a figure remembered forever with nowhere to correct it is a worse trap
  than being re-asked; and the unit moved into the field's LABEL — it sat only in the placeholder,
  which is never on screen, since every one of these fields opens pre-filled.
- **Notes / options:** What is deferred is the STORAGE, not the behaviour. `localStorage` is
  per-device and per-browser: the same estimate opened on the master's laptop asks again, and a
  cleared site / reinstalled PWA forgets. Options, none chosen: (a) leave it — the calculator is a
  scratchpad, the cost of a miss is one re-entry and never a wrong list, which is the same trade
  `useCollapsedCategories` already makes; (b) a column on `estimate_items` (`material_param
  numeric`, one per position, plus the estimate's perimeter somewhere) — it survives everything and
  syncs, but it needs a PATCH door of its own, because writing it from the GET would break V127's
  «nothing is stored» and put a write on a read path; (c) a small per-estimate JSON blob beside the
  estimate, which is (b) without a schema for something that is not a document field. The honest
  question behind the choice: **is a thickness a fact about the WORK (then it belongs on the line,
  and an act or a PDF could one day quote it) or a scratch input to one calculation (then the device
  is the right place)?** V137 answers half of it already — the thickness is asked per POSITION
  exactly because «штукатурка до 2 см» is a bound and not a thickness, i.e. it IS a fact about that
  line — which argues for (b). Related: «A consumption norm must survive a position RENAME» (the
  same key-by-position problem from the other side) and «A personal consumption norm» (RESOLVED —
  a HABIT of the master went to the server, `master_material_pref`; this is the same shape one level
  down, an answer about one line rather than about the master).
- **What actually settled it (2026-09-27):** the master reported the other half himself — *«я оце
  зробив порахувати і воно порахувало і тепер пише перерахувати на телефоні, відкриваю на компютері і
  дальше так як було, чому воно не синхронізоване між девайсами?»* Option (a) «leave it» died on
  that sentence: the cost of a miss is not one re-entry, it is two shopping lists off one estimate
  with nothing on either screen saying they disagree. The deferred question above («fact about the
  WORK or scratch input?») was answered by V137 before it was asked — a thickness is asked per
  POSITION exactly because the position name gives a bound and not a thickness.

### Calculate materials for a WHOLE OBJECT from Заміри
- **Status:** OPEN
- **Since:** Material-calculator planning (2026-09-07), master's own framing
- **Context:** «можна також порахувати із замірів обєкта, типу на весь обєкт якщо заміри повністю
  додані, але наразі давай ми це не робимо». The first cut computes strictly from the **positions
  already in an estimate**. The measurement route is the «Смета М2» shape — a quantity exists before
  any estimate does — and the iteration doc's §2 already lists it as one of three intended inputs.
- **Notes / options:** It needs a precondition nothing enforces today: **measurements complete for
  the whole object**, and no definition of «complete» exists. Without one the output silently
  under-counts, which is §6's worst failure («the master reads the list as complete and
  under-buys»). Deliberately out of the first cut. Related: «Measurement → quantity calculator on
  estimate lines» (IN_PROGRESS) is the same input side, one line at a time.

### Voice input of a position
- **Status:** IN_PROGRESS — **all three rounds shipped and pushed**: cut 0 (2026-09-03), cut 1
  (2026-09-04, in-app microphone + save-to-catalog + synonyms, V124), polish (2026-09-06, mic
  auto-restart + trade badge + trade picker, filed under trade-tree phase 4). Still IN_PROGRESS for
  (b)/(c)/(d) below, not for lack of shipping.
- **Since:** Catalog-picker iteration (2026-09-01), from the competitor scan above.
- **Context:** «Смета М2» added voice input of work types (v526). The situation is real — a master
  on an object, gloves on, phone in a dusty hand, typing a Ukrainian position name into a small
  field.
- **Notes / options:** **Clarify the want before building anything.** If it is "add a position
  without typing", the picker and templates may already answer it and a microphone adds nothing. If
  it is genuinely "dictate", the cheapest honest version is the **OS keyboard's own dictation**,
  which every master already has on the field and which costs us zero code — check whether he knows
  it is there. Building it ourselves: the Web Speech API needs network and is not evenly available
  (**this file used to claim iOS Safari has no `SpeechRecognition` — that was wrong, see the cut 1
  correction below**), so it would be a half-platform feature; routing audio through
  `service/ai/` instead would be the **first audio input in the product**, costs a model call per
  use, and would need a plan gate and a rate limiter like every other LLM path here.
- **Cut 0 (2026-09-02):** exactly the cheapest honest version this item proposed — **the OS
  keyboard's own dictation** into a plain text field. No audio, no recording, no transcription of
  ours. (**Windows voice typing has no Ukrainian** — verified 2026-09-03 on the master's machine —
  so the desktop is a typing test only, and the premise stays unproven until a phone tries it.) What we added is the half the OS cannot
  do: `AiFlow.DICTATION` splits the sentence, and a deterministic `CatalogMatcher` pins each
  position to the master's own `catalog_items` — **a miss comes back flagged, never priced at
  0 UAH**. Ungated (a per-account hourly bucket bounds it), online-only, nothing stored.
  [docs/iteration-dictation.md](iteration-dictation.md).
- **(a) RESOLVED (2026-09-04)** — the premise held. The master dictated on **Android** and reported
  «з клавіатури з андроїда надиктовка працює супер». So the want WAS «dictate», the picker had not
  already answered it, and the FAB item stays. **iOS is still untried** — he has not tested there.
- **Still open after cut 0:** (b) recording audio ourselves — **re-framed by cut 1's iOS finding
  below: this is no longer "because iOS has no API", it is the only path that can ever work inside
  an installed iOS PWA**; (c) offline (the parse is a model call, so a queued dictation would replay
  a *read*, which no outbox entity does today).
- **(d) a PRO gate — still undecided, but no longer BLOCKED (2026-09-07, PWA 1.39.1).** This entry
  used to say "nothing currently MEASURES dictation use, so this cannot be decided from data yet",
  which made the deferral self-perpetuating: the decision waited on data nobody was collecting.
  Two PostHog events now collect it — `dictation_parsed` (on reaching the review) and
  `dictation_committed` (once lines land). The boundary rule permits this precisely because
  dictation is the mirror image of `checkout_started`: `parse` persists nothing and `commit` goes
  through `appendItems`, which cannot record that the lines were dictated, so **there is no backend
  row a second count could drift from — PostHog is the only possible source.** Read
  `dictation_committed / dictation_parsed` as a rate: a master who dictates, sees a bad review and
  leaves is using the feature and getting nothing, and a commit-only count cannot see him.
  `unmatchedCount` separates the two opposite conclusions a low rate could support — `CatalogMatcher`
  failing in the field vs dictation being unwanted. **Revisit once there is a month of data**; the
  dictated text itself never leaves the device (only counts), pinned by a test.
- **Cut 1 (2026-09-04, code complete):** promoted by the master with «давай, але враховуй всі моменти
  для айосу». Three parts, all shipped: an in-app microphone (Web Speech API, `lib/speech.ts`
  ladder that refuses installed-iOS BEFORE feature detection because iOS's failure is silent — see
  the iOS fact below), «Зберегти в мій каталог» per unmatched-and-priced row (`saveToCatalog`
  branch in `DictationSheet.commit`), and **(e) synonyms — RESOLVED**: new table
  `catalog_item_synonym` (V124, per-master, `UNIQUE(owner, spoken_normalized)`, FKs CASCADE),
  `CatalogMatcher.match(..., synonyms)` consults it BEFORE the Dice pass so a taught wording wins
  outright, `POST /api/dictation/synonyms` writes it, PWA offers «Наступного разу розпізнавати X як
  цю позицію» on a matched-but-different row and calls it after the estimate lines land (a failure
  never rolls back the commit). See [docs/iteration-dictation.md](iteration-dictation.md) §7.
- **THE iOS FACT, corrected — load-bearing for cut 1.** The claim above (and in `SPEC.md` and
  `docs/iteration-dictation.md`) that **iOS Safari has no `SpeechRecognition` was WRONG**: it has
  had `webkitSpeechRecognition` since **Safari 14.5 (2021)**. The real limitation is narrower and
  worse for us: **it does not work in a PWA installed to the home screen.** An installed PWA runs in
  a WKWebView-based container, where Apple has not enabled the speech service — feature detection
  **succeeds**, no microphone permission is ever requested, and nothing happens. Our manifest is
  `display: 'standalone'`, so that is exactly our case. Two more iOS-specific traps: `continuous =
  true` hangs the microphone (it never stops and no result arrives), and the failure surfaces as
  `service-not-allowed`. **Consequence for cut 1:** the microphone is a LADDER that degrades and
  never fails — feature-detect, refuse in an installed iOS PWA, treat a runtime error as "no mic" —
  and what it degrades TO is what already ships today: the plain text field plus the OS keyboard's
  own microphone, which works fine on iOS. Sources: caniuse `speech-recognition`; Apple Developer
  Forums thread 748048; `react-speech-recognition` issue #104.

### A dictated position saved to the catalog is priced by hand, and «Інше» is where it lands
- **Status:** RESOLVED (2026-09-04, dictation cut 1) — per-row «Зберегти в мій каталог» tick in the
  review, DEAD until the row has a price, calls `createCatalogItem` after commit with `trade: OTHER`.
- **Since:** the master, 2026-09-04: «якщо все ж таки такої позиції взагалі немає і ми просто її
  додаємо, то треба пропонувати зберегти в каталог як нову позицію».
- **Context:** `CatalogMatcher` flags a dictated position that matches nothing (`issues` gains
  `"catalog"`). Today the master fixes the row and the knowledge dies with the estimate — the next
  dictation of the same words is flagged again.
- **Decisions made when shipping it:** (1) it is a **per-row tick in the review**, not a modal — a
  dictation is a batch, and one dialog per unmatched row is the flow the master was complaining
  about; (2) **the tick is unavailable while the row has no price.** That second one is
  load-bearing and not obvious: a 0 UAH catalog row is exactly what the whole flagging rule exists
  to prevent, and saving one here would let the NEXT dictation MATCH it and price the line at 0
  silently, a week later, through a back door. So the amber row must be priced before it can be
  learned.
- **The trade — RESOLVED (2026-09-06, trade-tree phase 4).** This entry used to end "the save does
  not ask for one, so the position lands in OTHER". It does ask now: a trade dropdown sits under the
  tick, visible only when it is checked AND priced, offering the master's own system trades plus his
  custom ones (`custom:<id>`, which rides under system `OTHER` per the V91 invariant). **OTHER is
  still the default**, so a master who never opens the dropdown gets exactly the old behaviour — the
  "Інше" pile can still grow, just no longer without an offer to prevent it.
- **Still open:** nothing offers to save a position that the master **corrected** into an existing
  one (that is the synonym path below), and there is no "save all N unmatched" bulk tick —
  deliberately, since each row needs its own price first.

### A learned synonym outlives the catalog position it points at
- **Status:** OPEN
- **Since:** dictation cut 1 (2026-09-04), while designing (e) synonyms.
- **Context:** a synonym is a row saying «this spoken wording means THAT `catalog_items` row». The
  catalog is fully editable: a master renames positions, deletes them, and a catalog rebuild
  migration retires names outright (V83/V97/V116/V121 all did).
- **What is decided:** the FK is `ON DELETE CASCADE` — a synonym for a position that no longer
  exists is not a fact about anything, and keeping it would resurrect a deleted position's name in a
  match. A **rename** deliberately keeps the synonym pointing at the same row, since the row is the
  same job under a new wording.
- **Still open:** (a) nothing tells the master a synonym exists, so nothing lets him remove a wrong
  one — the only correction available is to teach a new one over it; a catalog-item detail listing
  «розпізнається також як: …» is the obvious home, deferred until there is a reason to believe
  masters teach enough synonyms to need managing — **`dictation_committed.synonymsTaught` (PostHog,
  2026-09-07) is now that evidence**, collected at no extra event beside the PRO-gate measurement;
  (b) a synonym is per-master by design (his words,
  his catalog) — whether a crowd-level version belongs beside `price_insight_candidate` is a much
  later question and would need the same anti-abuse care.

### Contract («договір») generation, beside the act
- **Status:** OPEN
- **Since:** Catalog-picker iteration (2026-09-01), from the competitor scan above.
- **Context:** «Смета М2» generates a contract with legal-entity requisites, its date synced to the
  estimate's, next to its acceptance act. We hold the signed estimate, the signed act and the client
  portal — i.e. everything **except** the document that opens the relationship.
- **Notes / options:** Mechanically it is cheap, because the act already built every piece: a PDF
  service, a `ShareLinkKind`, a public portal sign path, `doc_hash` tamper-evidence, an e-mailed
  signed copy. **The hard half is not code** — a contract is a legal document, its wording is
  jurisdiction-specific (Ukraine, ФОП vs a private person vs a legal entity), and shipping a bad
  template is worse than shipping none: the same honesty rule as the act's «Підтвердити приймання
  робіт», which deliberately never claims legal equivalence. So: first ask the master whether he
  signs a paper contract today and what text he uses, and treat the template as the deliverable.
  Do not start until he asks for it.

### A work act still shows «Q4» undecoded
- **Status:** OPEN
- **Since:** catalog-order-and-explanations iteration (2026-09-01).
- **Context:** V119 gave `estimate_items` a `description` snapshot, so a finishing level explains
  itself in the estimate board, the client portal and the estimate PDF. `work_act_item` freezes
  name/category/unit/price the same way and shows the same trade names in its own PDF and its own
  `?a=` portal — so the client who signs the ACT still reads a bare «Підготовка ГКЛ під фарбування ·
  Q4 (еліт)». That is the same question the master asked («звідки клієнт має знати що це таке?»),
  one document later.
- **Notes / options:** Mechanically it is V119 again: a `work_act_item.description` column copied
  from the estimate line when the act is built (never a join — an act line is frozen, and its PDF is
  hashed into `doc_hash`), plus two render surfaces. The reason it is not done here: the act PDF's
  canonical render is the hashed one, so touching it deserves a deliberate iteration rather than a
  rider on a catalog fix.
- **Widened by V121 (drywall-quality-levels iteration, 2026-09-01):** the act does not carry
  `estimates.quality_note` either. The client read the finish level and its tolerances under the
  estimate table, then signed an ACT for the same work that said nothing about it. Same fix, same
  reason for deferring — but note the act would want the ESTIMATE's snapshot, not a fresh join.
- **Narrowed 2026-09-02 (template-position-picking iteration):** the master switched every
  client-facing explanation off («приберемо для клієнта взагалі покищо, йому це не треба»), so the
  act is no longer the ONE document that stays silent — the estimate portal and the estimate PDF are
  silent too. The inconsistency that made this urgent is gone; the question itself is not, and it
  comes back the moment the client half is re-enabled. Kept OPEN deliberately: whoever turns those
  renderers back on has to answer for the act in the same pass, or re-create the exact gap.

### An estimate can end up promising two different finish levels
- **Status:** OPEN
- **Since:** drywall-quality-levels iteration (2026-09-01).
- **Context:** `estimates.quality_note` is the join of the applied bundles' descriptions (V121).
  Applying the same level twice is deduped, but applying Q3 to the ceiling and Q4 to the walls joins
  two paragraphs that contradict each other, and the client reads both under one table with nothing
  saying which surface each belongs to. That is a real job — different rooms genuinely get different
  levels — so it is not a misuse to block.
- **Notes / options:** Two shapes, both bigger than this iteration. (a) Scope the note to a section
  of the estimate, which means the note stops being one field. (b) Let the master EDIT the snapshot
  on the estimate (it is read-only today: no request field, so a wrong pick is fixed by re-applying
  the bundle onto a fresh estimate). (b) is the cheap one and is probably what he asks for first —
  and note it also answers «I picked the wrong bundle», which is the more likely first complaint.
  Wait for him to hit either.
- **Update 2026-09-02:** the client no longer reads the note at all (it is a master-side panel now),
  so two contradicting paragraphs currently confuse only the master, who knows which surface is
  which. That lowers the urgency without changing the answer — and note the same round shipped
  per-position picking, which gives him a third way out: apply Q4 and untick the lines the ceiling
  does not get, instead of applying two levels.

### The client's half of the explanations is switched off, not deleted
- **Status:** OPEN
- **Since:** template-position-picking iteration (2026-09-02).
- **Context:** «по порталі і пдф — давай ми це все … приберемо для клієнта **взагалі покищо**, йому
  це не треба». «Покищо» is the whole item: the render was removed, the DATA was not.
  `estimate_items.description` and `estimates.quality_note` are still snapshotted on every copy path
  (add-from-catalog, batch add, duplicate, consolidate, apply-template), so the columns keep filling
  correctly while nobody reads them, and bringing the client's half back is a render change rather
  than a migration plus a backfill that could never reconstruct what was signed.
- **Notes / options:** Three things to decide when he asks for it back, and they are the reason this
  is logged rather than closed. (1) **Where it goes** — inline under the line is what he rejected
  («все пливе»), and the portal's row `(i)` was the answer that shipped; the PDF has no `(i)`, so
  the paragraph has to live somewhere the table does not flow around. (2) **All or nothing** — a
  per-estimate toggle («show explanations to the client») is the obvious ask and is a new field on
  `Estimate`, not a setting, because the client signed a document. (3) The work-act gap above must
  be answered in the same pass. Until then: do not "tidy up" the unread columns, and do not add a
  `description` to `EstimateItemRequest` on the grounds that nothing reads it.

### Should a master be able to edit a line's explanation?
- **Status:** OPEN
- **Since:** catalog-order-and-explanations iteration (2026-09-01).
- **Context:** `description` is deliberately absent from `EstimateItemRequest`: the sentence explains
  the CATALOG position the line was copied from, and the client-facing wording should not be
  rewritten line by line. Two consequences the master has not seen yet. (1) He cannot correct or
  delete the text on one line — only in his catalog, and only for lines added afterwards. (2)
  `updateItem` does **not** clear it on a rename, so renaming «…стін» to «…стелі» leaves the old
  explanation attached; the alternative (clear on any rename) would silently drop a client-facing
  sentence on a typo fix, which looked worse.
- **Notes / options:** Wait for him to hit it. If he does, the smallest honest shape is a per-line
  OVERRIDE (edit it, or blank it) rather than a plain editable field — a blanked line must stay
  blanked when it is duplicated or consolidated.
- **Update 2026-09-02:** the text is no longer client-facing (portal and PDF stopped rendering it),
  which removes the argument that carried half of this item — a wrong sentence now misleads nobody
  but the master, who can fix it in his own catalog. If the client half returns, so does the full
  question, including the rename case.

### An estimate line was filed by the catalog ROW, not by the trade the master was working in

- **Status:** RESOLVED (2026-09-24, fix O + V140).
- **Since:** V118 shipped the one-row-per-name rule; reported 2026-09-24 («появляються якісь не
  зрозумілі категорії з плитки, гіпсокартону»).
- **Context:** `catalog_items` holds ONE row per (owner, name, type, unit), under whichever trade
  claimed the name first, and every door that built an estimate line copied that row's `trade` and
  `category` verbatim — while the bundle's own trade, which the code had in hand, was discarded. A
  PAINTER bundle therefore produced «Шпаклювання фінішне» under DRYWALL / «Оздоблення під
  фарбування» and «Прибирання приміщення» under TILING. Not cosmetic: the same stamp filters
  consumption norms, so eight positions in the master's live catalog could not reach their own
  materials — «Фарбування фасаду» filed under BUILDER against a PAINTER norm, among them.
- **Resolution:** `CatalogFiling` — one rule behind all three doors. The caller names the trade the
  master was working in (the bundle's `trade`; the BRANCH of the picker tree, sent as an optional
  `trade` on the two from-catalog requests; null for everything else), and the line is re-filed ONLY
  if the shipped library files that exact name+type+unit under it. The trade is a hint from a
  screen, never an instruction — an unsourceable answer is a guess, and a guess moves a position
  into a folder the master never chose. Only the filing moves; price and wording stay his.
  **V140** repairs DRAFTS already written (his ruling — signed is a snapshot, sent is already on the
  client's phone), skipping lines with no trade, estimates with no majority trade, and names the
  majority does not ship. [docs/iteration-fix-o.md](iteration-fix-o.md).

### «Матеріали» was hidden on an estimate straight out of a bundle

- **Status:** RESOLVED (2026-09-24, fix O).
- **Since:** V129 added the availability probe; reported 2026-09-24 («я вибираю шаблон і потім я не
  бачу внизу того калькулятора»).
- **Context:** the probe shared `workLines` with the calculation «so the two can never disagree», and
  that filter drops `quantity <= 0` — right for the calculation, wrong for the probe, because an
  estimate applied from a bundle carries nothing but zeros. The button was therefore hidden at
  exactly the moment the estimate was created. It then failed to come back when quantities were
  typed, because nothing invalidated `MATERIALS_AVAILABILITY_KEY` (60 s `staleTime`, no refetch on
  focus, week-long `gcTime`) — which is why it looked as though adding a drywall line had unlocked it.
- **Resolution:** the probe asks about position NAMES (`buyableLines`), the calculation keeps the
  quantity filter (`priced`), and `MaterialCalculationResponse.quantitiesMissing` carries the
  difference so the screen says «Впишіть кількості» rather than «ми не знаємо норм для цих робіт».
  The query key now hangs off `useInvalidateEstimate`.

### The catalog PAGE still browses by chips, while the picker is a tree
- **Status:** OPEN
- **Since:** catalog-order-and-explanations round 3 (2026-09-02).
- **Context:** «прибрати чіпси і зробити дерево, трейд->категорії->позиції» was asked about, and
  shipped for, the ADD-position picker. `CatalogPage` deliberately kept `TradeFilterChips`, so the
  two screens now browse the same data two different ways. The reason is that there the filter is
  not only navigation: it prefills `defaultTradeKey` for a new position, and it defines what
  «Видалити все» deletes. Both would need an answer before the page can become a tree.
- **Notes / options:** The questions to settle, in order. (1) What does a destructive bulk action
  mean on a branch — «delete this trade's positions» is a much sharper gesture than «delete what the
  filter shows», and a position shared by two trades would be shown under both. (2) Where a new
  position's default trade comes from with no filter — most likely the branch its «+» was tapped in.
  (3) Whether the page keeps a filter AS WELL (the tree answers "whose folder is this", a filter
  answers "show me only this trade"; they are not the same job). Until then the inconsistency is
  deliberate, not an oversight — do not "finish" it by dropping the page's chips.
- **Update (round 4, 2026-09-02):** the TEMPLATE picker became a tree too, and `TemplatesPage`
  keeps its own trade chips for the same kind of reason — there the filter also prefills the trade
  of a NEW template. So the pattern now holds on both sides: **a PICKER is a tree, a management PAGE
  is chips**, because a page's filter is load-bearing beyond navigation. Note the templates page
  cannot reuse the catalog's chips even if this is ever unified — a template with no trade is
  `GENERAL`, a catalog row is `OTHER`.

### Review round 3 (the money audit) — what §0 answered, and what it deliberately did not
- **Status:** RESOLVED (2026-10-05) — every section of this round is built. §0 committed
  (`35e314c`); **§1, §2, §3 and §4 closed 2026-10-01** (§1's only remaining item was B-62; §2's were
  B-66…B-70; §3 is the crew margin B-71…B-75 and §4 the money should-fixes B-76…B-85, written up in
  [iteration-money-audit-3-crew-and-should-fix.md](iteration-money-audit-3-crew-and-should-fix.md));
  **§5-§6 (PWA, P-33…P-52) closed 2026-10-05**, written up in
  [iteration-review-pwa.md](iteration-review-pwa.md) — P-33/34/35 had shipped with §0 and P-39's two
  estimate-side call sites with §3, the rest in that pass.
  **What the round deliberately did NOT do keeps its own items below** — B-76, B-73's `crew_priced`,
  B-78's cross-act advance rule, B-84's `ExpenseRequest.source`, the shared parity fixture, and
  P-31's per-item shopping undo (named in the PWA iteration doc).
- **Since:** 2026-09-25, `C:\Work\prompts\FIXES-3.md` (backend `170a419`, PWA `cd43bec`).
- **Context:** the owner took the whole §0 «fix these first» list, both repos — the ten items where
  money is wrong or lost today. Written up in
  [iteration-money-audit-3.md](iteration-money-audit-3.md); schema change is **V141**
  (`work_act_item.line_kind`).
- **Decisions the owner gave, recorded here because the code cannot show a road not taken:**
  - **B-55** — an estimate's discounts reach an act as an **automatic ADJUSTMENT line** (option a),
    not as a total-level percentage on the act and not by re-pricing the positions. So an act stays
    a document about POSITIONS, and the discount is visible on the paper the client signs.
  - **B-65 + B-33** — the cash view: `refundApplied = min(Σ refunds, reimbursable)`,
    `workPaid = received − refundApplied`, `remaining = max(0, contracted − workPaid)`,
    `materialsOutstanding = reimbursable − refundApplied`; «Усе сплачено» only when BOTH are zero,
    and an overpayment is **shown**, never clamped. «Заробив» stays `income − outlays` and a refund
    is an info line beside it.
  - **B-70** — deleting an object that carries signed documents or money is **409 + «Архівувати»**,
    not a soft delete. Decided, **not built** (see its own item below).
  - **B-72** (asked 2026-10-01) — a «%» line added to a crew copy AFTERWARDS is **frozen at its
    client amount** in the crew view, and a NEGATIVE one at zero: a discount the master decides to
    give comes out of his own margin, not the crew's pay. Built, both repos.
  - **B-74** (asked 2026-10-01) — a markup copy's default name carries **no percent**, and every
    public surface **strips** a trailing rate from the names already stored. Built, both repos.
  - **B-42** (asked 2026-10-01) — V140's 50/50 ties are **left as they are**: the re-filing is
    applied, V140 recorded nothing about which rows it touched, and an undo would also move the ones
    it guessed right. The rule for any future re-run is corrected in V144's header.
  - **B-51** (asked 2026-10-01) — primer belongs to the **standalone «Грунтування» position only**
    (option a); the per-work `PRIMER_DEEP` rows come off. Decided, **not built** — it is a data
    migration over the shipped norms and has its own item below.

### Review round 2 (`FIXES-2.md`) — §1 done, §2-§5 open
- **Status:** RESOLVED (2026-10-05) — all five sections built. §1 green 2026-10-01 (V143); §2
  (B-41…B-54) and §3 (the norm data, V145) 2026-10-04, written up in
  [iteration-money-audit-2-should-fix.md](iteration-money-audit-2-should-fix.md); **§4-§5 (PWA,
  P-18…P-32) 2026-10-05**, in [iteration-review-pwa.md](iteration-review-pwa.md). Two of §2's asks
  are deliberately NOT done and say so in the code: B-46's validation annotations and
  primitive/wrapper rendering (the snapshot is read by a hand-written parser in the other repo, and
  the rule that matters is already in CLAUDE.md), and the markup's silent skip of a «%» line (the
  editor's picker cannot produce it). §5 has two deliberate non-fixes of its own, both named in the
  PWA doc: a per-item undo for the shopping list's optimistic patch, and `touch.test.ts` asserting
  CSS as text.
- **Since:** 2026-09-24, `C:\Work\prompts\FIXES-2.md` (backend `8726a82`, PWA `bd9bc09`).
- **Context:** round 2 was reviewed BEFORE round 3 and worked after it, so B-32 (+a/b/c), B-33, B-39
  and B-47 were already closed by round 3's §0. §1's own items were B-34, B-35, B-36, B-37, B-38,
  B-40 and B-19 — written up in [iteration-money-audit-2.md](iteration-money-audit-2.md).
- **Notes:** the review asked for one migration **V141**; V141 and V142 have shipped, so round 2's
  schema is **V143**. Two rules came out of it and are in the architecture index: a migration that
  re-files a shipped norm re-files the FORKS in the same statement, and a boolean that reverses the
  sign of money is an `@NotNull` wrapper, never a primitive.

### `doc_hash` cannot be reproduced, so nothing can verify it (B-76)
- **Status:** RESOLVED (2026-10-12, V150) — a signature stores a canonical JSON snapshot of every
  printed value, `doc_hash` = SHA-256 of that stored text, the stamped PDF is kept, and signed acts
  AND estimates render from the snapshot; documents signed before V150 stay live-rendered with their
  stamp as stored. See [iteration-signed-snapshots.md](iteration-signed-snapshots.md).
- **Since:** review round 3 §4.
- **Context:** the stamp is SHA-256 of the canonical PDF BYTES, and two identical renders 1,1 s apart
  differ: OpenPDF writes a time-based `/ID` and `CreationDate`. The canonical render also reads LIVE
  data — the contractor's requisites, IBAN, logo, the client's and the project's names — so a master
  who corrects his IBAN invalidates every act he ever signed. Nothing re-verifies a hash today, which
  is the only reason this has cost nobody anything.
- **Notes / options:** the coherent answer is to store a canonical JSON snapshot of every printed
  value at sign time, hash the JSON, and render a SIGNED act (and a signed estimate) FROM the
  snapshot, keeping the stamped PDF in storage. That is a new column, a second render path for two
  document types, and a decision about the hashes already stored — and a partial version would leave
  two notions of what the hash certifies. Deliberately not half-built with the §4 should-fixes.

### The portal shows no diff between two signed snapshots of one document
- **Status:** OPEN
- **Since:** 2026-10-12, out of the B-76 snapshot iteration
- **Context:** once every signature stores a canonical snapshot (B-76), «what changed since the
  client last signed» is a comparison of two stored snapshots, not a reconstruction. The older item
  «"What changed" highlighting on re-sign» waited for exactly this.
- **Notes / options:** show added/removed/changed lines on the portal's re-sign screen, read from the
  previous SIGNED snapshot of the same estimate. Deliberately not built in the snapshot iteration.

### The crew margin cannot tell a crew sheet from a premium variant (B-73 remainder)
- **Status:** OPEN — needs a question on a screen, not a column (2026-10-01).
- **Context:** the review asked for an explicit `crew_priced boolean` set only by
  duplicate-with-markup, instead of gating on `markup_percent > 0`. But `markup_percent` is written
  by `duplicate()` and nothing else, so the two conditions are the same condition — a new column with
  identical semantics. The real gap is that a solo master duplicating his own sheet at +20 % as a
  premium variant gets «Бригаді / Твоя націнка» over a crew that does not exist.
- **Notes / options:** the only honest source is the master. The duplicate sheet could ask («це ціни
  для бригади?»), which is one more tap on a flow he uses often; or the panel's wording could stop
  naming a crew. Not worth guessing while nobody has complained.

### An advance offset is document-only, and the review wants it reconciled (B-78 remainder)
- **Status:** OPEN — in tension with a shipped decision (2026-10-01).
- **Context:** B-78's second half asks that Σ advances over an object's SIGNED acts not exceed the
  work-only money received. V115 settled the opposite: `advance_offset` is a DOCUMENT-ONLY figure
  nothing in the economy reads or reconciles, and the editor only SUGGESTS it from «Мої гроші»,
  non-blocking. The per-act cap (advance ≤ what THIS act bills) is built; the cross-act one would
  make a save fail over a payment recorded, or not recorded, somewhere else entirely.
- **Notes:** the honest version of this is probably a WARNING on the act editor rather than a
  refusal, and it needs the owner's word on whether an un-recorded payment should block a document.

### `ExpenseRequest.source` is client-settable (B-84 remainder)
- **Status:** RESOLVED (object-money iteration, 2026-11-02) — the field is gone from
  `ExpenseRequest`; the server always writes MANUAL. Its one legitimate caller (the estimate receipt
  import's «Записати у витрати?») was removed in the same round. See
  [iteration-object-money.md](iteration-object-money.md).
- **Context:** a hand-entered expense can claim `source = RECEIPT`. There IS a legitimate client
  caller — the estimate-side receipt import offers to save the receipt total as an expense, where
  RECEIPT is the truth — so making the field server-only needs a second door for that flow. A lying
  client only mislabels its own row: `requireNotOwnedByAReceipt` keys on the back-link from
  `project_receipt`, never on this field, so no money rule reads it.

### The crew-margin parity fixture is still two fixtures (B-75 remainder)
- **Status:** OPEN — cosmetic, and the risk it covers is real (2026-10-01).
- **Context:** `CrewMarginIntegrationTest` and the PWA's `crewMargin.test.ts` assert the same
  scenarios to the same figures, written out twice in two languages. Both now cover the B-72 cases and
  both name the other as the reason to change it, but nothing MAKES them agree: a change to one that
  the author forgets to mirror reddens nothing. The review asks for one JSON file read by both suites.

### Primer is bought several times over one estimate (B-51)
- **Status:** RESOLVED (2026-10-04) — V145, the owner's option (a). The rule is DATA-DRIVEN rather
  than a list of names: an m² position keeps a primer norm only when primer is the ONLY thing it
  consumes. Its bound is the ruling itself — the standalone «Грунтування» step is priced per m², so a
  hidden-mount door priced per LEAF keeps its primer, while a foam/PU moulding loses it on PRODUCT
  grounds (§3 row 11). Forks go with their defaults (the B-35 rule).
- **Since:** review round 2 §2.
- **Context:** laying, painting, putty, waterproofing and self-levelling positions each carry their
  own `PRIMER_DEEP` norm row, and the shipped bundles ALSO contain a standalone «Грунтування»
  position. «Підлога плиткою» buys primer on 4 lines, «Санвузол під ключ» on 5, «Малярні роботи» on
  3. The master over-buys primer on every job the calculator answers.
- **Resolution (owner):** primer belongs to the standalone «Грунтування» position ONLY — «майстер і
  так окремо прайсить Грунтування як етап». The per-work rows come off.
- **Notes:** it is a migration over `material_norm` for `owner_id IS NULL`, and by the B-35 rule it
  must re-file the masters' FORKS in the same statement. The catalog-coverage guard
  (`everyShippedNormFindsItsPositionInTheShippedCatalog`) and the per-trade norm counts in V137's
  self-checks have to move with it.

### Two message bundles, and nothing read both
- **Status:** RESOLVED (2026-10-01) — `LocalizationBundleParityTest` compares the key sets of
  `messages.properties` and `messages_en.properties` in both directions. Six keys were
  Ukrainian-only (three act ones from round 3's §0, three material ones), so an English-locale master
  silently fell back to Ukrainian — a failure with no error, no log and nothing wrong on screen. The
  test says nothing about the wording: a translation is a human judgement, a missing key is not.

### An object holding signed money can still be deleted (B-70)
- **Status:** RESOLVED (2026-10-01) — `ProjectDeleteGuard` refuses with 409
  `PROJECT_HAS_SIGNED_MONEY` when the object carries a SIGNED estimate, a SIGNED act, any
  `payment_receipt` or any `object_expenses` row. Nothing new had to be built to offer the
  alternative: a terminal object is already hidden behind the archived reveal and the permanent
  delete is offered only on a terminal object, so the refusal lands on an object that is already out
  of the way. A reimbursable `project_receipt` is deliberately NOT in the set (it writes no expense,
  so it moves no month); an own-cost one is, through the `ObjectExpense` it posts.
- **Since:** review round 3 (2026-09-25).
- **Context:** `ProjectService.delete` cascades SIGNED estimates, signed acts, their ADDENDUMs,
  payments and expenses. A SIGNED estimate cannot be deleted on its own
  (`EstimateService.requireNotSigned`) — the object delete walks straight past that rule. «Мої
  гроші» is a LENS over those same rows, so deleting an object silently rewrites the master's
  closed months.
- **Resolution (owner, 2026-09-25):** refuse with 409 when signed documents or money exist and offer
  **«Архівувати»** instead. Not a soft delete: the master asked for an object that leaves the list
  and keeps its papers, which is what archiving says and what «видалено, але насправді ні» does not.
- **Notes:** the FREE cap counts LIFETIME creations (V107), so archiving costs the master nothing he
  was not already charged for, and nothing about the cap needs to change.

### A signed rollup over a MIX of signed and unsigned sources is under-counted (B-68 remainder)
- **Status:** OPEN — found while building B-68 (2026-10-01).
- **Context:** signing a consolidated rollup now counts it and uncounts its sources, but only when
  NO source is already SIGNED ∧ counted. With a mix — one signed 10 000 ₴ source rolled up together
  with an unsigned 5 000 ₴ one, the 15 000 ₴ rollup signed — «За договором» stays 10 000: the signed
  source is the contract and counting the rollup beside it would double it.
- **Notes / options:** the coherent answer is probably that a signed rollup SUPERSEDES its sources
  the way a signed duplicate supersedes its parent (`countInEconomy = false` +
  `supersededByEstimateId`, guarded by `requireNoActs`) — but that turns a tidy-up into a contract
  replacement, and it needs the owner's word rather than a guess. Deliberately not answered in
  §2. Nothing is double-counted today; the gap is only the unsigned part.

### «%» lines added to a crew copy afterwards, and the accepted margin (B-72)
- **Status:** RESOLVED (2026-10-01) — the owner was asked and answered: an unpriced «%» line is
  FROZEN at its client amount in the crew view and a NEGATIVE one counts ZERO (a discount he gives
  comes out of his own margin). Built on both sides with V144 — the freeze rides `baseDetached`,
  `EstimateMath` honours it on both percent passes like its PWA mirror always did, and
  `sumSignedActAdjustments` prorates «%» into the accepted half. Details:
  [iteration-money-audit-3-crew-and-should-fix.md](iteration-money-audit-3-crew-and-should-fix.md).
  The status line below was left behind by that round — the decision is also recorded under the
  round-3 item above.
- **Status (historic):** OPEN — **DECISION, not yet put to the owner.**
- **Since:** review round 3 (2026-09-25).
- **Context:** crew 10 000, client +20 % = 12 000, the master then adds «Знижка −10 %» (client
  10 800). The code says the margin is 1 800, the documented rule («a line with no crew price
  contributes zero») says 2 000, and the economics say 800 — the crew does not share his discount.
  Separately, «з прийнятого актами» (`WorkActItemRepository`) sums `(act price − crew price) × qty`
  at GROSS prices, so a full act reports 4 000 accepted margin against a 3 600 margin.
- **Notes / options:** the review recommends freezing an unpriced line at its client amount in the
  crew view (a negative unpriced line → 0, as the master's concession), and prorating «%» lines into
  the accepted margin exactly the way **B-55** now prorates them into the act. Both halves change the
  crew-margin parity fixture, which is asserted on BOTH sides (`CrewMarginCalculator` ↔
  `features/estimate/crewMargin.ts`) — so this is one change to two repos, and it needs the answer
  first.

### REJECTED→DRAFT ignores a SIGNED FINAL act (B-62)
- **Status:** RESOLVED (2026-10-01) — both halves built, and with it §1 of round 3 is closed.
- **Since:** review round 3 (2026-09-25).
- **Context:** `WorkActService`'s status move checks only for an OPEN act. Act 3 (60 m²) is REJECTED,
  act 4 is FINAL and signed (60 m²), act 3 goes back to DRAFT and is signed → 120 m² closed on a
  100 m² position, and an act dated after the FINAL one.
- **Resolution:** `ActFinalGuard` refuses when a SIGNED FINAL act other than this one closed the
  object (409 `WORK_ACT_FINAL_SIGNED`), on all three doors that can still produce a signature — the
  move to DRAFT, the publish to SENT, and `signOffline`, **which never asked about the status at
  all** and would have signed the rejected act without ever going through `changeStatus`. Only
  SIGNED counts, so a FINAL act sitting in DRAFT/REJECTED stays reopenable.
  `ActLineBinder.refreshCumulativeBefore` re-freezes «виконано раніше» on every move to DRAFT; that
  half is deliberately NOT a refusal — DRAFT is where the master fixes the quantity,
  `exceedsEstimate` names the line, and the B-56 cap still refuses at publish and at both signatures.
  Details: [iteration-money-audit-3.md](iteration-money-audit-3.md).

### The PWA still rounds money two different ways (P-39)
- **Status:** RESOLVED (2026-10-05) — `useEstimate.ts` and `crewMargin.ts` both delegate to
  `roundMoney` (as `round2`), and the last three sites went with the PWA review pass:
  `catalogItemSchema.parsePrice`, the catalog import's own parse and the receipt import's total.
  `roundQuantity` was added beside it for the one place a quantity SUBTRACTION reaches a document.
  Same round made `formatMoney` show kopecks when there are kopecks, so the figure on screen is the
  figure on the paper (P-43/P-46).
- **Status (historic):** OPEN — partially closed by round 3.
- **Since:** review round 3 (2026-09-25).
- **Context:** `roundMoney` now exists in `src/lib/decimal.ts` (the HALF_UP string detour that agrees
  with the server over 658 364 brute-forced cases) and act money goes through it, but
  `useEstimate.ts` and `crewMargin.ts` still carry their own `round2 = n => Math.round(n * 100) / 100`
  — ties toward +∞ plus float error. Measured: negative «%» lines differ in 5.89 % of cases
  (12 345,50 at −5 % → −617,27 vs the server's −617,28), q×p in 0.25 %.
- **Notes / options:** mechanical, but it lands on the two files the offline editor computes from, so
  it wants its own pass and its own parity fixture rather than riding along with a money fix. Note
  `crewMargin.ts` is one half of a **mirrored pair** — the fixture is asserted on both sides.

### The offline JOURNEY spec has rotted, and its last step may be a real bug
- **Status:** RESOLVED 2026-10-12 — it WAS a real bug: a persisted snapshot younger than `staleTime` restored as fresh and was never refetched; `markRestoredStale` (PWA 1.49.5) marks every restored query stale. The two stale steps were rewritten; the spec is green. See [iteration-review-leftovers.md](iteration-review-leftovers.md).
- **Found:** 2026-09-25 while running the round-3 gate.
- **Context:** `npm run test:e2e:offline` runs two specs and **CI only runs `shell.spec`** (green).
  `journey.spec` needs a backend on :8080 and had drifted from the app in three places: the privacy
  consent checkbox it never ticked (the form simply refused to submit), the new-object button
  renamed «Створити кошторис» → «Створити», and — after both were fixed — a projects list
  that renders «Ще немає обʼєктів» for an object the server HAS.
- **The part that is not just a stale selector:** for the failing run's user the row exists
  (`projects` = 1) and `GET /api/projects` with that user's token returns it, yet after
  `page.goto('/projects')` — a hard navigation, production build, SW controlling — the list shows
  «Усі · 0» for the full 120 s timeout. The SW caches **nothing** under `/api/` (`NavigationRoute`
  denylists it), so the empty list can only come from the persisted TanStack cache not being
  replaced by the refetch. Worth reproducing by hand before believing the test.
- **Notes:** `e2e/contractor-journey.spec.ts` and `e2e/smoke.spec.ts` carry the SAME stale button
  label and are presumably red for the same first reason; only the consent tick was repaired there,
  because nothing in this round runs the dev-server suite and a selector fixed blind is worse than a
  red test. Unrelated to the round-3 money work: nothing it touched is on the projects-list path.

---

### Public master profile, a «місто × професія» directory, and client leads
- **Status:** OPEN — after the 11 November meetup; validate demand first.
- **Since:** SEO/discoverability round (2026-10-28)
- **Context:** the strongest SEO lever left: indexable pages people search with intent to hire
  («плиточник Львів»). Three stages: (1) an opt-in profile `majstr.pro/m/<slug>` — name, trades,
  city, work photos the master picks from his objects, contact buttons; (2) a city × trade directory
  plus VERIFIED reviews (only a client who signed an act in the portal can leave one); (3) leads.
  Mockups of six screens were made in the session (master editor + published card; client search,
  directory, profile, post-signature review prompt).
- **Notes / options:** opt-in only, nothing exists until the master publishes; publish is instant
  with post-moderation, unpublish removes the page (gone from sitemap). Never public: object
  addresses, client names, sums; photos need EXIF GPS stripped. HTML must be server-rendered for
  Google (backend, like the portal) — routing `majstr.pro/m/*` to the backend (Cloudflare Pages
  Function/Worker vs a subdomain) is the open infra decision. Index a directory page only from ≥3
  published profiles (thin content). Validate with a painted-door button first (the PRO-interest
  pattern) or ask at the meetup.

### Payment plan hidden from the object — delete it, or bring it back as a waterfall
- **Status:** RESOLVED (2026-11-05) — deleted. The stage CRUD, split, overflow resolutions,
  surplus transfer and their DTOs are gone from the backend, the dead hooks/types from the PWA
  (1.69.3); an imported deposit is a plain receipt «Завдаток». `project_payment` and its 8 prod rows
  stay READ-ONLY, only to name the receipts recorded against them; dropping the table would first
  copy those names into `payment_receipt.label` (a data migration, not planned). A waterfall plan,
  if masters ask, is a new feature.
- **Since:** object-money iteration (2026-11-02)
- **Context:** «Розбити на частки» and «Запланований платіж» are no longer rendered: on prod 7 of 150
  objects had stages, 8 stages in all, every one a «завдаток». The backend (`project_payment`,
  split preview/commit, overflow TRANSFER/RESERVE, `surplusIdOf`) and `PaymentsBlock.tsx` still exist,
  unrendered. Moot while hidden: «Recalculating a payment schedule when the estimate total changes»,
  «Overpayment TRANSFER: no cascade…», «Client payment reminders».
- **Notes / options:** after the webinar either delete the dead code, or — if masters ask for a
  schedule — bring back ONE plan per object whose stages are closed by payments IN ORDER (no
  per-payment stage pick, no overflow resolution). Portal card: check it with no stages.
- **Progress (2026-11-04, review of the object-money round):** the portal no longer shows plan
  stages at all — only the payments that arrived (`PaymentsCard.receipts`; a receipt against an old
  stage is labelled by the stage), so a leftover stage can no longer read «наступний платіж» /
  «прострочено» to a client while the master has no button to remove it. `PaymentsBlock.tsx` is
  deleted from the PWA. Still left: the backend plan code (split, overflow TRANSFER/RESERVE,
  `surplusIdOf`) and the 8 stage rows on prod, untouched.

### Masters going «white» (ФОП) — what Majstr does and does not do for them
- **Status:** OPEN
- **Since:** 2026-12-14 (owner, from talks with masters)
- **Context:** more and more masters open a ФОП and leave cash-only work. They get new needs at once:
  documents for the client, a record of income, money put aside for the single tax + ЄСВ. The owner
  asked whether Majstr can help them, and where the line is.
- **Decided (owner, 2026-12-14) — NOT ours:**
  1. **Opening a ФОП** — the master does it himself in Дія, online. At most we link to it from content.
  2. **Tax declarations and bookkeeping** — no tax calculation, no declaration, no «бухгалтерія».
     Reasons: liability (a wrong figure is a fine for the master and the blame is the app's); the
     banks' ФОП apps (mono, Приват) already count the tax and file the declaration for free; and it
     blurs the product — Majstr is about the OBJECT (measurements → estimate → act → the client's money),
     bookkeeping is a separate world with law changes every year.
  - Marketing line that keeps this honest: «ФОП відкриваєш у Дії, податки — через банк, а все по
    об'єкту веде Majstr». Never claim Majstr «рахує податки» or «подає декларацію».
- **Already there:** «Налаштування» requisites (`RequisitesRequest`: legal name, РНОКПП, address,
  IBAN, bank, VAT payer/id, `taxGroup`, `taxRate`) printed on the work act (`WorkActPdfService`, frozen
  into the signed snapshot); the act itself is the document a ФОП hands the client; the client pays
  from the portal to the card / IBAN + NBU QR (V217); «Мої гроші» unions payments and expenses.
- **Notes / options — the «before the accountant» toolkit (each a separate step, none started):**
  1. **Check the estimate PDF** prints the same ФОП requisites as the act (today only the act is known
     to) — a white master sends the estimate as an offer.
  2. **«Рахунок на оплату»** — one tap from the object: requisites + IBAN + amount (the act's «До
     сплати» or the economy «Залишок»), PDF + portal link. Also covers «No amount in the QR» above
     (V217 item 3). No VAT logic beyond printing what the master set.
  3. **Income list for a period** — every client payment (`payment_receipt`) for a quarter, CSV/PDF, to
     reconcile with the bank / hand to an accountant. A LIST, never a tax figure.
  4. **«Відкласти на податки»** — the master types HIS monthly sum (e.g. 5 000 ₴) and «Мої гроші» shows
     it as an expense, so «заробив» is honest. We never compute the sum from `taxGroup`/`taxRate` —
     rates and minimum wage change yearly (2027 budget draft: МЗП 9 546 ₴; ПДВ for ФОП talked about but
     2027 stays on the current rules per Мінфін). Poll in the channel: only 33 % subtract taxes.
- **Content side (not code):** a lesson / live with an accountant «Відкриваю ФОП: група, КВЕД, скільки
  платити, які документи давати клієнту»; a short post on deadlines (changing the group from 1 Jan
  2027 — application by 16 Dec 2026, leaving the simplified system by 21 Dec). Advice on group/КВЕД
  comes from the accountant, not from us.

## Features in the catalog enum but not implemented

### PHOTO_REPORTS
- **Status:** RESOLVED (status corrected 2026-09-24) — the object «Фото» tab shipped (`project_photo`
  V47, sources RECEIPT|MANUAL, PRIVATE|SHARED, per-object caps, 8 MB server cap + client downscale,
  fullscreen lightbox), and V111 added named folders. Still deliberately deferred and small: the
  **swipe gesture** in the lightbox (chevrons only), and offline upload of a progress photo, which
  belongs to the offline blob outbox (O6) above.
- **Since:** step 3
- **Context:** Enum value exists in `Feature` and grants to **all plans incl. FREE** (part of
  the "show the client the product" workflow). No code path used it — dead until now.
- **Notes / options:** Likely a per-project gallery of contractor-uploaded photos with timestamped notes; reuses `StorageService`.
- **In progress (consolidated/receipts/photos iteration, 2026-07-12):** revived as the object
  «Фото» tab — one `project_photo` table (V47), source RECEIPT|MANUAL, visibility PRIVATE|SHARED.
  Gated by `PHOTO_REPORTS` (routed through `FeatureGuard`, so all plans see it today; flip to PRO
  is a one-line matrix edit). MANUAL progress photos can be shared to the client via the portal
  token (SHARED); RECEIPT photos are always PRIVATE. See
  [iteration-consolidated-receipts-photos.md](iteration-consolidated-receipts-photos.md).
- **Follow-ups (2026-07-13):** per-object photo caps (FREE 5 / PRO 50 progress, receipts 50) +
  8 MB server cap + client downscale; a **fullscreen lightbox** (tap-to-view, prev/next, Esc) —
  functionally complete now. Deferred: **swipe** gesture in the lightbox (arrows/chevrons only for
  now); a future move to PRO-only would be a one-line `PlanConfig` edit.
- **Update (receipts-in-estimate iteration, 2026-08-06):** receipts moved OUT of the object «Фото» tab
  and are surfaced under the estimate's **Materials** section (orphan receipts — estimate deleted —
  stay in «Фото» so they can't be lost). Receipts can be **embedded in the estimate PDF** (owner
  download only, `?receipts=` → a «ЧЕКИ» appendix; any project photo is embeddable, so a receipt saved
  as a plain photo works too). A **consolidated** estimate offers its source estimates' receipts (V90
  `estimate_consolidation_sources`; receipts stay on the sources). See
  [iteration-receipts-in-estimate.md](iteration-receipts-in-estimate.md).

### Promote a plain photo to a receipt permanently («Це чек»)
- **Status:** OPEN
- **Since:** Receipts-in-estimate iteration (2026-08-06)
- **Context:** At PDF time a master can attach an object photo that is really a receipt (ad-hoc, per
  that PDF). A *permanent* «Це чек» — relinking the MANUAL photo to the estimate as `source = RECEIPT`
  so it then lives under Materials and is default-selected next time — was deferred: `ProjectPhoto.source`
  is `updatable = false`, so it needs that lifted (or a re-create) plus a small PATCH endpoint.
- **Notes / options:** Add `PATCH …/photos/{id}` support for `source`+`estimateId` (or a dedicated
  `…/as-receipt` action), make `source` mutable, invalidate the photos + estimate caches. Convenience
  only — the ad-hoc PDF pick already covers the actual need; build if masters ask.
- **Update (act-receipts round 2, 2026-08-21):** photo **folders** shipped (V111) — `PATCH
  …/photos/{photoId}/folder` moves a photo between «Чеки» / «Інше» / a custom folder. That is
  placement only: `source` is still `updatable = false`, so moving a MANUAL photo into «Чеки» does
  NOT make it a receipt (it stays out of the estimate's Materials section, isn't default-selected for
  the PDF appendix, and doesn't count against the receipt budget). The «Це чек» promotion is still
  unbuilt — but the affordance now sits right next to it, so a master mistaking the folder move for
  it is the signal to build the real thing.

### FREE's 5-receipt-photo cap vs one shopping trip
- **Status:** OPEN
- **Since:** Object-receipts iteration (2026-09-09)
- **Context:** `MAX_RECEIPT_PHOTOS_PER_OBJECT` is 5 on FREE (raised from 0 in the photo-folders
  round, on the reasoning that FILING a receipt photo calls no LLM). Object receipts make that cap
  meet reality: one trip to a builders' merchant routinely produces more paper than that — several
  tills, a separate cash receipt for the delivery, a hand-written товарний чек from the yard.
- **Notes / options:** An object receipt's own photo is stored under its own key (act receipts work
  the same way — only the optional «Чеки» folder COPY draws on the photo budget), so the cap binds
  the copy, not the receipt. Undecided: whether object receipts get their own count limit, share the
  photo budget, or stay uncapped on the reasoning that a receipt is proof of money and money is not a
  paid feature. Decide when a real master hits it — the number to watch is receipts per object on
  FREE.

### Photo folders: the follow-ups round 4 deliberately left out
- **Status:** OPEN
- **Since:** photo-folders drill-in rework (2026-08-23, PWA 1.22.0)
- **Context:** The «Фото» tab became a two-level Windows-style browser (folder list → one folder's
  grid, no root to upload into, `POST …/photos` takes a `folder` param). The master asked to park the
  remaining folder questions rather than grow the round. What is NOT built: **renaming** a folder
  (photos reference folders **by name**, so a rename is an UPDATE across `project_photo` in the same
  transaction, not a single-row edit — that is the whole reason it was deferred); **nested** folders
  (`project_photo_folder` has no parent column and the UI has exactly two levels); **drag-and-drop /
  multi-select move** (moving is one photo at a time through the sheet); **folder ordering** (the two
  virtual defaults first, then whatever the repository returns); and a **per-folder cover/count on the
  object card**. Also unresolved: the FREE caps are per SOURCE (`MAX_PHOTOS_PER_OBJECT` 5 /
  `MAX_RECEIPT_PHOTOS_PER_OBJECT` 5, raised from 0 this round), not per folder, so a master reading
  «5 фото» inside «Інше» is reading a source budget, not a folder budget.
- **Notes / options:** Rename is the one with a real user pull; do it as a service method that
  normalizes the new name, refuses a reserved/duplicate one, and rewrites both the folder row and
  every photo carrying the old name under one transaction. Nested folders should wait for evidence —
  two levels matched «як у віндовз» for the object-sized galleries we actually see.
- **Decision recorded (receipts-batch, 2026-08-24):** a BATCH of receipt photos can exhaust the
  per-source cap mid-way (`MAX_RECEIPT_PHOTOS_PER_OBJECT` = 5 on FREE). Chosen behaviour: **check the
  remaining budget before uploading and say so plainly** — «чеки додам усі, у галерею збережу перші
  N» — rather than silently dropping the overflow. The cap governs only the SECOND copy in the
  object's gallery; the act's own frozen receipt photo is never counted against it, so a FREE master
  never loses receipt proof to this limit. See [iteration-receipts-batch.md](iteration-receipts-batch.md).
- **Decision recorded (2026-08-23):** «Чеки» now lists **every** RECEIPT photo including
  estimate-linked ones (the tab used to hide those as "already shown under the estimate"). A folder
  that silently withholds part of its contents was the master's complaint; the tile keeps its
  «Чек: <estimate>» label. Not a question any more — the reversal stands unless he says otherwise.


### Offline act receipts — photo + amount + date, and nothing else
- **Status:** RESOLVED (2026-09-02, PWA v1.36.0) — shipped exactly as the master specified: photo +
  amount + date, no recognition offline and none deferred, the photo still mandatory. A queued
  receipt is real immediately (it counts into «Разом за чеками» and «До сплати»), is editable and
  deletable in the queue itself, and says it has not been sent. PWA-only, no migration, no backend
  change. Doc: [iteration-offline-act-receipts.md](iteration-offline-act-receipts.md). Follow-up #6
  (blob outbox) stays OPEN for progress photos and the estimate-side receipt import.
- **Since:** 2026-08-23 (master's decision, after the templates iteration)
- **Context:** Today an act receipt cannot be authored offline at all. The photo is **mandatory**
  (400 `WORK_ACT_RECEIPT_PHOTO_REQUIRED`, act-receipts round 2) and there is no blob outbox, so a
  master standing on site without signal cannot record a paper receipt in any form — not even the
  number. Recognition is not the blocker: the vision call runs server-side and only ever **prefills**
  what the master confirms anyway.
- **Decision (master, 2026-08-23):** offline the master **photographs the receipt and types the
  amount and the date by hand — that is all**. The queued op carries photo + label + amount + date
  and replays as-is on reconnect. **No recognition offline and no deferred recognition** — nothing is
  re-checked or re-proposed after the fact; the numbers are the master's responsibility. This kills
  the whole "suggestion vs autofill" UX branch and the burst of expensive vision calls on reconnect.
  **The photo stays mandatory** — «фото має бути обовязково». A receipt row with no paper behind it
  is a number anyone could type, and it reaches the client through the act PDF and the act portal.
  An invariant a client can opt out of by asserting "I was offline" is not an invariant.
- **Notes / options:** This is a narrow slice of offline follow-up #6 (blob outbox) — one entity, not
  the general photo programme: store the File as a Blob in IndexedDB, replay the multipart POST.
  The form needs no new UX: it is the existing receipt form with «Розпізнати» greyed out and an
  honest «доступно онлайн» hint. Three things must be wired with it:
  1. **`X-Entity-Uuid` on `POST /api/acts/{id}/receipts`** — **DONE (receipts-batch, 2026-08-24)**,
     ahead of the offline work: a BATCH of photos over a weak connection retries for exactly the
     reason a queue replays, so the duplicate-receipt hole (duplicate money in the act and in the
     ADDENDUM rollup) was already reachable online. Same shape as the other creates — the client
     UUID becomes the row's PK, a replay returns the existing receipt. See
     [iteration-receipts-batch.md](iteration-receipts-batch.md).
  2. **The act may have been signed while the queue waited** — all three receipt writes sit behind
     `requireNotSigned`, so the drain hits 409. Do not swallow it: tell the master «чек не додано —
     акт уже підписано». It is his money.
  3. The «Чеки» gallery copy (`saveToPhotos`) needs no second queued op — the backend makes it on the
     same request.
- **Rejected:** on-device OCR (Tesseract-WASM). Several MB in the SW cache for poor Ukrainian
  reading of a creased ККМ slip, and the item table is an LLM job that OCR does not do at all.

### ДПС QR receipt lookup — a free, exact alternative to reading the photo

- **Status:** RESOLVED (receipts-batch iteration, 2026-08-24) — the master scanned real paper, and
  the bugs that surfaced are fixed and pinned (see [iteration-fiscal-qr.md](iteration-fiscal-qr.md)).
  Closed as a FEATURE because it stopped being one: the QR is no longer a separate action but the
  first rung inside «додати чек з фото» — the device looks for a fiscal code in the photo the master
  already picked, and only what the code cannot answer goes to the model. The «fast path, never the
  only path» note below is now structural rather than advisory. Risks 1-3 are unchanged and not
  resolvable from our side; they are why every failure degrades instead of surfacing.
- **Since:** 2026-08-23 (investigated after the act-receipt recognition rounds)
- **Context:** Every Ukrainian fiscal receipt prints a QR whose payload is exactly
  `mac / date / time / id / sm / fn`. The tax service's Electronic Cabinet resolves it through an
  **undocumented but public and currently unauthenticated** JSON endpoint, found by unpacking the
  cabinet's Angular bundle (`chunk-UOT3HP74.js` → `app-check` → `loadDataNew()`, base
  `D.rro_public = "../ws/api_public/rro"`):
  `GET https://cabinet.tax.gov.ua/ws/api_public/rro/chkAllWeb?id=&date=yyyy-MM-dd HH:mm:ss&type=3&captcha=&fn=&sm=`
  Verified live against the official example (ФН 3000898168, чек 45): it answers
  `{check, checkXml, checkP7s, …}`, all base64. `check` is the printed receipt as UTF-8 text;
  **`checkXml` is structured** (windows-1251) and carries one `<P>` per line —
  `NM` name, `PRC` price ×100, `Q` quantity ×1000, `SM` sum ×100, `CZD` УКТЗЕД, `TX` tax group —
  plus `<E>` with the total, ФН and timestamp. So a QR scan could fill an act receipt's label, date,
  total **and its item table** with no LLM call at all — exact data instead of recognized data.
- **Notes / options:** If this is ever built it must be a **fast path, never the only path**:
  «спробував QR → не вийшло → звичайне розпізнавання». The existing haiku/sonnet passes stay.
- **What shipped (fiscal-qr iteration):** a separate «🔳 Зчитати QR» option on BOTH receipt dialogs
  (estimate import and act receipts), the photo routes untouched beside it. Every risk below is
  answered by degrading rather than failing: an unreadable payload → not recognized; the lookup
  unreachable or refusing → still recognized, on the QR's own total and date, with no positions;
  positions that do not sum to that total (± 0.02) → dropped wholesale, meta kept. Everything the QR
  hands back is FREE, positions included (master decision) — the paid capability is reading a
  receipt PHOTO, so `ReceiptImportService.commit` lost its `RECEIPT_IMPORT` gate and the PWA's
  «перенести позиції» tick became free to tick, with the upsell moved onto the photo item-read.
  (2026-08-28: that tick and the act-side item read are gone — `docs/iteration-receipts-batch.md`
  §15 — so on the act path the QR fills three footer fields and never dials out at all. The estimate
  import still asks for positions, and still gates its photo read.)
- **Risks that make this OPEN rather than planned:**
  1. **Undocumented.** The official docs describe only the UI page `/cashregs/check` and specify no
     response format; `ws/api_public/rro/*` is nowhere in them. No compatibility guarantee.
  2. **CAPTCHA.** The page loads Google invisible reCAPTCHA and the front end passes a token in
     `&captcha=`. The server accepted an **empty** value in every probe — that is today's behaviour,
     not a contract. It can start being enforced without notice and the integration dies silently.
  3. **All fields must match exactly** — a wrong `sm` answers 400 «не вірна сума», a missing date
     400, an unknown number 400 «Не знайдено». So it only works from a real, readable QR.
  4. **Coverage.** Fiscal РРО/ПРРО receipts only. A builders'-merchant invoice, a handwritten slip or
     a faded ККМ tape with no scannable QR is still the recognition path's job.
  5. `checkXml` is windows-1251 with integer-scaled money — needs its own decoder, and `checkP7s`
     (the signed CMS) is empty on older classic РРО.

### AI_ASSISTANT
- **Status:** RESOLVED — superseded by «Помічник» (V247–V253, PWA 1.117.0, released 2026-12-24)
- **Resolution:** «Draft estimate from project description» is «Помічник»: the model reads his words, code prices
  them, for every plan with FREE caps (iteration-assistant-2a … 6). `Feature.AI_ASSISTANT` stays unused; PRO+ is a
  door, not a plan (iteration-assistant-5).
- **Since:** step 4
- **Context:** Only TEAM has it. No code path.
- **Notes / options:** "Draft estimate from project description" feels like the highest-value first cut. Anthropic Claude API integration; gated by `Feature.AI_ASSISTANT`.

---

## Testing & quality

### Register rate-limit conflicts with e2e (false 429 on repeated runs)
- **Status:** RESOLVED
- **Since:** Password-reset iteration (2026-07-17)
- **Context:** The register limiter (5/hour/IP, Fix I) gives repeated Playwright e2e runs a false 429 —
  many registrations from one IP look like abuse. Red tests you learn to ignore are dangerous.
- **Resolution:** The register (and the new `/forgot`) IP limits are lifted in `application-dev.yml`
  (max-attempts 100000/1min). The default profile is `dev` (`SPRING_PROFILES_ACTIVE:dev`), so this
  covers local dev AND the e2e backend; prod runs under the `prod` profile and inherits the real base
  caps (5/hour/IP) unchanged. Property-level merge, so other `app.*` config is untouched.

### Service worker update UX (silent reload can drop form input)
- **Status:** RESOLVED
- **Since:** Password-reset iteration (2026-07-17)
- **Context:** `registerSW`'s `onNeedRefresh` was a no-op with autoUpdate — a new build would swap in
  on the next navigation, potentially dropping unsaved form input (a 30-line estimate in progress).
- **Resolution (2026-07-17, INCOMPLETE — see below):** `onNeedRefresh` signals `lib/swUpdate.ts`
  (capturing the returned `updateSW`) and a React `<UpdateBanner>` at the app root shows a
  "нова версія — Оновити" banner, applied only on the master's click (`updateSW(true)`).
  `onOfflineReady` stays quiet, web push untouched, `UpdateBanner.test` covers show + apply.
- **Why that resolution was wrong (2026-08-31):** it described the code that was ADDED, not behaviour
  that was ever OBSERVED. The banner had never once appeared — the master said so («оцього банеру
  оновлення я ніколи не бачив») a year after this item was closed. Two independent causes, both
  present since the first service-worker commit: `registerType: 'autoUpdate'` makes vite-plugin-pwa's
  generated registration **destructure `onNeedRefresh` and never call it** (it reloads the page itself
  on `activated`, which is the exact silent reload this item exists to prevent), and `skipWaiting()` on
  install means no worker ever reaches `waiting`, the only state `onNeedRefresh` fires for. Every test
  stayed green throughout: they mocked the registration, so they proved the banner renders and applies,
  never that anything reaches it.
- **Actually shipped (PWA 1.29.3, 2026-08-31):** three changes, each necessary —
  `registerType: 'prompt'`, a `SKIP_WAITING` message handler in `src/sw.ts` (this worker is
  `injectManifest`, so workbox-window's `messageSkipWaiting()` post must be handled by hand), and
  `clients.claim()` on activate (without it the open page keeps the OLD controller, `controlling`
  never fires, and the tap does nothing). `src/lib/swUpdate.test.ts` asserts all three by READING
  `vite.config.ts` and `src/sw.ts` as text — deliberate: this feature's failure mode is that nothing
  appears, and jsdom cannot reach a build config or a SW lifecycle. Proven to bite (both regressions
  reintroduced → 2 of 5 failed). Full PWA gate green plus `test:e2e:offline:shell` on a real build.
  **Still unverified, and honestly so:** the banner on a live device across two real deploys — that
  needs two consecutive production builds and cannot be observed locally.
  Details: [iteration-sw-update-banner.md](iteration-sw-update-banner.md).
- **Rule taken from this:** a resolution that names the code it added is not a resolution. A resolution
  names what was OBSERVED.

### Multi-sheet project PDFs: which page(s) to send for recognition
- **Status:** OPEN
- **Since:** Electrical-core iteration (2026-07-19)
- **Context:** Real input is a whole project set (Belgradska_1405.pdf — tens of pages: plans,
  sections, visualisations), not a single sheet. Sending the entire PDF to the model is
  expensive and risky: it may count symbols across the wrong sheet (mixing floors, or reading
  a furniture plan as an electrical one). The 4-sheet sample set was one plan per file, which
  hid this.
- **Notes / options:** Ask the master which page(s) (a page picker with thumbnails), or have a
  cheap first pass classify pages and propose the electrical ones, or accept a page range in
  the parse request. Until then the prompt must at least be told a set may contain several
  plans and to report which sheet it counted (a warning).
- **Update (2026-07-21):** the **page-range** option was built — `pdf-lib` reads the page count
  client-side and a multi-page PDF prompts for pages («3» / «3-4» / «1,3,5»), extracting only those
  before upload, so the model never counts across the wrong sheet. Closes the common case; a
  thumbnail picker / auto-classify is a later nicety. Note: this rides on the electrical feature,
  which is currently **UI-disabled** (see the item above), so it's dormant until that unparks.

### Electricians ask LLMs for chase/cable METRES — the demand we deliberately refuse
- **Status:** OPEN — **feature built but PARKED (UI-disabled) 2026-07-21, pending a design rethink**
- **Since:** Electrical-core iteration (2026-07-19)
- **Context:** A real electrician fed his project PDF to ChatGPT and Gemini asking for chase
  lengths and how much cable he needs. Both answer confidently; the number cannot be trusted
  (geometry at scale, silent error, straight into a quote). We answer the same need the safe
  way: count points with the model, compute the run with visible arithmetic. But the DEMAND is
  for the one-shot answer, so masters will keep trying the chatbots.
- **Notes / options:** Make the refusal a feature, not a gap — show WHY (bus + drops, drawn),
  and be fast enough that the honest path beats the confident-wrong one. Watch whether masters
  accept entering points, or whether we need a rough estimate mode («points × coefficient»,
  clearly labelled as an estimate) as a bridge. Decide from real usage, not theory.
- **Update (2026-07-21):** the full flow was built after a real-plan test — points off a plan
  (flat list, variant 2), **cable ≠ chase split** (two estimate entities: `CABLE` unit м / material,
  `SHTROBA` м.пог / work, from one shared payload), an explicit bus length with per-drop «штробити»,
  the plan seeding the calculator directly (no separate чернетка), and a **2D room plan editor**
  (`PlanEditor`) where the master draws the bus and its length is measured off the drawing. All
  green (backend + PWA + tests). **Then deliberately DISABLED in the UI** behind
  `ELECTRICAL_MEASUREMENTS_ENABLED = false` (`MeasurementsSection.tsx`) — the plumbing is right, but
  the **product shape isn't settled**: how points/rooms/cable/chase should combine for a real
  electrician's workflow (per-room vs one bus, distribution, whether to persist the drawn plan)
  needs more thought, and a higher-priority task came first. Re-enabling is a one-line flag flip.
  The open decision is now **the shape, not the maths** — the deterministic calc + drawn-bus honesty
  are proven; what's unresolved is the UX/model that makes it worth a master's time. Details:
  [iteration-electrical-core.md](iteration-electrical-core.md).
- **Update (2026-10-13, V153):** ELECTRICAL now has material norms, and the laying positions buy
  **cable at 1,0 m per metre** («Кабель мідний» / «Кабель силовий»). While the measurements stay
  parked the norm is the only cable source. **Re-enabling them must reconcile the two**: the plan's
  `CABLE` lands as a MATERIAL line, which the calculator skips but does not subtract, so the same
  cable would be offered twice — either the plan fills the laying line's QUANTITY, or the norm
  steps aside when a CABLE line exists.
### Smart Sentry filter for client 4xx (mute external/bot, keep our own front-end)
- **Status:** OPEN
- **Since:** Multipart-415 fix (2026-07-19)
- **2026-11-02 (B-129):** the first rule landed: Spring's own client errors answer 4xx and reach Sentry only from a signed-in
  caller, as warnings. Unknown paths were already quiet.
- **Context:** Client 4xx look like noise, so the tempting move is to drop them from Sentry.
  This fix is the counter-example: a 415 (`HttpMediaTypeNotSupportedException`) was a REAL
  front-end bug — every file upload was sent as application/json and the new sketch feature
  was dead in production for real masters. A blanket 4xx filter would have hidden it.
- **Notes / options:** If a filter is ever added, mute only clearly external/bot traffic
  (unknown paths, scanner probes, missing/invalid origin) and always keep 4xx that arrive
  from our own PWA origin. Deliberately NOT done in the fix itself — the safer default is
  noisy-but-honest reporting.

### Integration tests with Testcontainers
- **Status:** RESOLVED (audit M12, 2026-07-26) — a `@SpringBootTest` + `PostgreSQLContainer`
  slice now runs the real Flyway chain, the native money queries, and the security URL matrix
  through the actual filter chain. It found two real bugs on its first run: the untested
  `AND e.status <> 'REJECTED'` income guard, and every unauthenticated request answering 403
  instead of 401 (no `AuthenticationEntryPoint` was ever wired), which had been silently
  breaking the PWA's refresh-on-401. See
  [iteration-integration-slice.md](iteration-integration-slice.md).
- **Since:** step 1
- **Context:** All current tests are pure-Mockito unit tests. Nothing covers Flyway migrations actually running, real Hibernate mapping, or the security filter chain end-to-end. **Concrete miss:** Fix J — a `LazyInitializationException` on `User.trades` (open-in-view off, detached entity) shipped to prod because no test exercises a real Hibernate session/lazy-loading; the Mockito test could only pin the load-method choice, not the actual lazy behaviour. **Second concrete miss:** Fix K — admin user search 500'd in prod (`function lower(bytea) does not exist`) because no test executes the `@Query` SQL against a real Postgres; the unit test can only check the Java-side pattern building, not the generated `lower()/LIKE`.
- **Notes / options:** Spring Boot 4 removed `@DataJpaTest` etc — see CLAUDE.md *Testing* section. Use `@SpringBootTest` + Testcontainers `PostgreSQLContainer`. A lazy-loading regression slice (load user, detach, map to DTO) would catch the Fix-J class of bug; a repository slice that runs `searchAdmin` against Postgres would catch the Fix-K class.

### "What changed" highlighting on re-sign
- **Status:** OPEN
- **Since:** Estimate-UX iteration (2026-06-13)
- **Context:** Reopen (owner) → edit → client signs again. Today the client
  re-approves the **actual current** estimate but isn't shown a diff of what
  changed since the version they previously signed. Important for trust — it
  guards against a contractor quietly altering items between signatures.
- **Notes / options:** Snapshot the item set at each SIGN; on the portal re-sign,
  show added/removed/changed lines vs the last signed snapshot. Depends on the
  versioning item below. Until then the portal shows the current estimate in full.

### Estimate versioning / history
- **Status:** DEFERRED
- **Since:** step 2
- **Context:** Edit a sent estimate — old version is gone. Clients may want to see what they originally signed if there's a dispute. **Reinforced by the Estimate-UX iteration:** reopen now intentionally clears the signature and returns to DRAFT, so the previously-signed item set is not retained anywhere — a dispute ("what did I originally sign?") has no record.
- **Notes / options:** Snapshot on `SIGN`, immutable thereafter (a `signed_estimate_versions` table or JSON snapshot). Lower priority until a customer hits it; pairs with the "what changed" highlighting above.

### Soft delete
- **Status:** DEFERRED
- **Since:** step 2
- **Context:** All deletes are hard. No "trash" / undo.
- **Notes / options:** Add `deleted_at` columns + repository scoping. Defer until someone deletes the wrong thing in anger.
  **2026-10-19 (objects-list), після мітапу:** the owner wants an object holding a signature or money
  gone from sight ENTIRELY — out of the archive too (today B-70 keeps it, and the PWA only explains
  the 409). Option: a soft delete that hides it everywhere, and does not count against the FREE cap
  when the object never had money.

### METAL trade default prices are orientative
- **Status:** OPEN
- **Since:** metal-trade iteration
- **Context:** V54 seeds 66 METAL catalog positions with market-hint prices from domain knowledge (WebSearch was rate-limited at authoring time). They're placeholders a fabricator refines, same as every other default catalog — but no real market pass was done.
- **Notes / options:** Do a proper price pass once a metalworker uses it, or tune via the admin catalog editor (`AdminCatalogTemplatePage`). Non-blocking — masters set their own prices.

### PRO trial: "ending soon" reminder
- **Status:** RESOLVED — stale entry, this shipped a while back and was never marked. `TrialReminderService`
  sends push + email daily over the trial's last `trial-reminder-days` (T-3, T-2, T-1), stamped via
  `users.trial_reminder_sent_at` (V86). Trial length itself is now 30 days (was 15, was 5 — V101).
- **Since:** pro-trial iteration
- **Context:** The self-serve trial reverts to FREE silently via `BillingExpiryService`; originally the
  master got no "trial ends tomorrow" nudge (a conversion moment).
- **Notes / options:** ~~Reuse the auto-renew T-N reminder machinery (`findAutoRenewReminderDue`
  pattern) for a trial-ending email.~~ Done.

### Multi-account abuse: AI-call daily quota + blocklist upkeep
- **Status:** OPEN
- **2026-11-02 (B-125):** the quota half shipped as hourly limits: per account on imports, per flow across everyone, and FREE
  needs a confirmed address for a model call. The blocklist upkeep is what is left.
- **Since:** anti-abuse-email iteration
- **Context:** The anti-abuse iteration closed the sharp edges — trial + client PDF now require a verified email, registration blocks disposable/no-MX domains and dedupes gmail aliases (`email_canonical`, V55). Not taken: option **E**, a hard per-user/day cap on LLM extraction calls (estimate/receipt import) — the strongest ceiling on live API cost if a determined abuser still verifies throwaway inboxes. Also: the disposable-domain blocklist is curated, not exhaustive; the SQL backfill only canonicalizes gmail (legacy non-gmail plus-aliases aren't retro-deduped).
- **Notes / options:** Add a daily AI-call quota keyed by user (even for PRO/trial) if trial abuse persists. Periodically refresh the blocklist from a maintained public list. Consider device/IP signals only if email-level guards prove insufficient.

### Seeders miss referral_code (NOT NULL since V41)
- **Status:** RESOLVED
- **Since:** anti-abuse-email iteration
- **Context:** `AdminSeeder` and `DevDataSeeder` built a `User` without `referralCode`, which is `NOT NULL UNIQUE` (V41) — a fresh seed (empty DB) failed on that column. Dormant today because existing DBs were backfilled by V41; only bit a brand-new deploy/dev DB.
- **Resolution:** Both seeders now inject `ReferralService` and set `.referralCode(referralService.generateUniqueCode())` (plus `.emailCanonical(...)` from V55). `AdminSeederTest` asserts the saved admin has non-null `referralCode`/`emailCanonical`. (DevDataSeeder is `@Profile("dev")`, untested.)


### Deleting a BOUGHT shopping-list row (review B-31b)

- **Status:** RESOLVED (2026-09-24) — the master ruled **hide, not refuse**: a delete on a settled
  row stamps `cleared_at`, which is option (c) without the new column the note expected.
- **Since:** 2026-09-23 (fix-N batch; item raised by the 2026-09-11 review)
- **Context:** `ShoppingListService.delete` lets a row that is ticked **bought** be deleted. The next
  recalculation then sees no row for that material, finds the demand uncovered, and **adds it
  again — unbought**. The master buys it twice. The row's own history is what stops that: this is
  exactly why `clearBought` HIDES (`cleared_at`) rather than deletes (V126), and why `edited` parks a
  suggestion rather than overwriting.
- **Notes / options:** (a) refuse it — 409 `SHOPPING_ROW_BOUGHT`, «куплений рядок можна лише
  прибрати зі списку»; the tick is a fact, and a fact is not deleted. (b) Accept it as his own
  action — he ticked it, he untied it, it is his list. (c) Delete it but remember the dedup key as
  settled, so a recalculation does not re-add it — the most forgiving, and the one that needs a new
  column. **The asymmetry that decides it:** a wrong «hide» costs him one line on a screen, a wrong
  «delete» costs him a second trip and a second purchase.
- **Resolution:** `delete` now branches on `settled()`: an OPEN row is really deleted (nothing is
  covered, so a recalculation re-adding the material is the honest answer), a SETTLED one gets
  `cleared_at` and disappears from the screen exactly like a deleted row — which is all a delete
  ever promised him — while its quantity stays inside `covered`. No new column: `cleared_at` is the
  settled marker V126 already keys `applyCalculated` off, so option (c) came for free. Deliberately
  **not** a 409 — this swipe replays from the offline outbox hours later, where a refusal is
  unactionable (the same argument that narrowed B-28). The honest «I did not buy it after all»
  gesture still removes the row for good: un-tick first (`applyBought(false)` clears BOTH `bought`
  and `cleared_at`), then delete. Three integration tests in `ShoppingListIntegrationTest` pin all
  three paths.

### Painting a baguette, a moulding or a door: the rate exists, the AREA does not

- **Status:** RESOLVED (2026-09-24, V139) — the master handed it back («числа можеш сам пошукати,
  бо я не знаю, і воно має едітатись»), so the area is DERIVED, written down, suggested visibly and
  editable — never applied silently.
- **Since:** 2026-09-23 (V138)
- **Context:** V138 shipped enamel at 0,22 л/м² over two coats, sourced from three manufacturers. It
  answers «Фарбування дерев'яної вагонки» (m²) and nothing else, because the ~12 remaining painting
  positions are sold by the **metre** («Фарбування молдинга/багета до 6 см», «6–10», «10+», the
  ceiling baguettes, the hidden skirting, the joint strip) or by the **piece** («Фарбування дверей»,
  «Фарбування дверей прихованого монтажу (з двох сторін)», «Фарбування гіпсових світильників»).
- **Notes / options:** What is missing is how many m² a metre of «багет до 6 см» actually presents —
  the developed surface of a profile, not its stated width — and how many m² a door leaf takes with
  its edges. No datasheet states either, and inventing a development factor would be our geometry
  wearing a manufacturer's authority (the §19 rule). **The master bills these by the metre and knows
  what they take**; his figures close this in one message, the same way the drywall norms arrived.
  Until then the coverage report NAMES them as gaps, which is the intended behaviour.
- **Resolution:** V139. The missing half was never a rate — it was the AREA, and the calculator
  already has the shape of that question: `NormBasis.SECTION` (V131) means «length × param ×
  qty_per_unit» and is asked per POSITION, which is a moulding exactly. So no Java changed. The
  suggestion comes from two manufacturers' full profile tables (NMC NOMASTYL, Orac Decor Purotouch)
  read off rather than guessed at: a cornice is painted across its outline, ≈1,15 × √(h²+w²), which
  reproduces both tables inside ~10 % and always lands slightly high — the right direction, since a
  high figure costs paint left in the tin and a low one costs a second drive. Bands: до 6 см →
  0,10 м, до 8 см → 0,13, 6–10 → 0,16, 10+ → 0,25, no size in the name → 0,12. **The method is the
  trade's own** (ДБН Д.2.4-12-2000 tabulates cornice painting against the developed width;
  Д.2.5-10-2001 applies 1,6 to a ribbed surface over its projection), so this is not our geometry
  wearing a manufacturer's authority — and every figure lands as a `default_param`: pre-filled,
  labelled («Підставили типову розгортку — змініть, якщо профіль інший»), overwritten by typing.
  **A door is not asked at all** — a leaf does not vary the way a profile does, so the m² is folded
  into a QUANTITY coefficient (0,8 × 2,0 + edges ≈ 2,0 м² a side, already this catalog's own figure:
  V137 buys 2,0 м² of masking cardboard for one door), where the ordinary V126 fork still corrects
  it once and permanently instead of on every estimate. Hidden-mount doors take `PAINT_INTERIOR`
  (they are finished flush and painted with the wall's own paint — the whole point of them), an
  ordinary door takes V138's `ENAMEL_WOOD` and carries no primer row, because a wood primer is not
  in this dictionary and the deep primer above it is for mineral surfaces. **Still refused:**
  «Фарбування плінтуса прихованого монтажу (перед монтажем)» — painted off the wall, so whether the
  back and return get a coat is the fitter's habit, and the profile is usually anodised aluminium,
  which wants an adhesion primer we do not carry.

### Cement-lime plaster: 1,4 or 1,6 kg/m² per mm?
- **Status:** RESOLVED (2026-10-23) — not an error: Kreisel's sheets give 1,1-1,4 kg/m² per mm for the
  machine-applied cement-lime plaster and 1,5-1,7 for the hand-applied one, so both figures stand
  (recorded in V175's header). The public plaster calculator applies by hand, so its CEMENT_LIME
  variant takes the 1,6 position («Штукатурка маякова цементна»).
- **Since:** 2026-10-23, the plaster/screed calculators' reconnaissance
  ([iteration-calc-packages.md](iteration-calc-packages.md))
- **Context:** one material, `PLASTER_CEMENT_LIME`, carries two coefficients: 1,4 under PAINTER's
  «Штукатурка стін цементно-вапняною сумішшю (санвузли, укоси, фасади)» and the facade position, 1,6
  under TILING's «Штукатурка маякова цементна» and «Штукатурка, стяжка басейну». The public plaster
  calculator uses the PAINTER position, so it answers 1,4.
- **Notes / options:** one figure off the datasheets, or a recorded reason why a beacon plaster under
  tile consumes more. Not touched in the calculators iteration (no new norms).

### «Наливна підлога — вирівнювальний шар 10–50 мм» suggests 5 mm
- **Status:** RESOLVED (2026-11-03, V186) — suggests 20 mm (flat practice 15–30 mm, checked against
  Ceresit/Knauf/Kreisel sheets); library row only, masters' forks left alone by the owner's ruling.
  [docs/iteration-norms-audit.md](iteration-norms-audit.md).
- **Since:** 2026-10-23, same reconnaissance
- **Context:** V161 renamed «Наливна підлога самовирівнююча» to the «10–50 мм» name, and the norm
  kept its `default_param` of 5 — below the range the position's own name states. The master is
  pre-filled a thickness his position rules out.
- **Notes / options:** a suggestion of 10 (or the range's typical value) in a correction migration,
  re-filing the forks with it. The public screed calculator does not use this position.

### Norms audit: priorities 2–5 not done yet
- **Status:** OPEN
- **Since:** 2026-11-03 (audit of 2026-11-02, `C:\Work\prompts\norms-audit-summary.md` — outside the repos)
- **Context:** priority 1 shipped (V186 + the counted-piece rule, [iteration-norms-audit](iteration-norms-audit.md)).
  Left: §2 right figure, wrong product (clinker grout in 2 kg packs, 2K waterproofing as 1K, glass
  fibre wallpaper roll, wood lacquer / radiator enamel / acoustic hanger, fibre semi-dry screed, XPS
  below ground, pool plaster); §3 missing packages and double allowances (profiles, tapes, XPS, corrugated
  tube; polycarbonate/profnastil/herringbone 1,10–1,12 on top of the master's 10 %; threshold bar);
  §4 inconsistent numbers (tile adhesive vs format, notch→kg scale, slab grout, corrugated tube
  fill, warm-floor pipe, LN on ceiling crabs, ETICS adhesive, airless overspray); §5 missing companion
  materials (tile for box/stair/stone positions, granite grout, fixings for OSB, etc.).
- **Notes / options:** each as its own batch with a before → after preview for the owner (the
  catalog-batch routine). The audit also asks to put `NORMS-SUMMARY.md` and the trade-review reports
  somewhere the migrations' citations can be checked.

### Public pages → sign-up: samples PDF, sticky CTA, calculator → object
- **Status:** RESOLVED 2026-12-16 ([iteration-public-pages.md](iteration-public-pages.md)) — static sample PDFs by the
  app's generators with a hash drift check, sticky button on all public pages, calculator → object after sign-up
  (`POST /api/projects/from-calculator`, existing services only), «Надіслати розрахунок», in-app browser hint,
  visit labels. Watch the admin «Відвідування» for a month before the next round.
- **Since:** 2026-12-15 (owner; admin «Відвідування», 30 days)
- **Context:** first visit → registrations: / 199→11 (median 12 s), /zrazok-akta 30→0 (CTA only at the bottom,
  9 % read to the end), /zrazok-koshtorysu 5→1, /kalkulyator-plytky 17→1, /kalkulyator-gipsokartonu 6→0 (median
  5 min 23 s, 8 calculations); 66 % phones. Screens of the current state (375 px) in
  `C:\Work\prompts\public-pages-2026-12-15\`.
- **Plan (approved):** (1) samples — «⬇ Завантажити зразок (PDF)» + «Скласти свій онлайн →» under the intro; a CTA
  right after the act's table; PDF footer «Зроблено в Majstr.pro — складіть свій за 5 хвилин»; no sign-up or
  email. (2) A sticky bottom button on the landing, 5 calculators, 2 samples — phones ≤ 640 px, after the first
  scroll, safe-area, never covering content (the sample estimate already has one — extend that pattern). (3) The
  calculator's «Зробити кошторис для клієнта» carries the calculation through sign-up (Google too) into the first
  object; «Надіслати розрахунок» (Web Share, else copy) — a link that reopens the result, no personal data.
  (4) In-app browsers: `isInAppBrowser` already hides Google — add «Відкрийте в Chrome/Safari» above where it
  would be. (5) Visit CLICK labels: `pdf`, `cta:top`, `sticky`, `calc:share`, `calc:carry`; attribution untouched.
- **Owner's answers (2026-12-15):**
  1. PDF by the REAL generator, but as STATIC files — a script renders both from the pages' data; a drift check
     (like `seo:check`) fails when page and PDF disagree; no public render endpoint (anonymous HeavyWork); not in
     the sitemap.
  2. «Чим займаєтесь?» pre-ticks the calculator's trade (changeable), the object is created right after that step.
     The calculation lives in the browser 24 h, is erased once used, survives the Google redirect. A master who
     ALREADY has an account and just signed in is ASKED «Створити об'єкт з цього розрахунку?». The sample and the
     FREE cap work as always — a calculator object takes a slot (`reserveProjectSlot`).
  3. Materials go to the object's shopping list through the app's OWN road (the material calculator over the
     estimate's works → the list), not a separate write — the app is the truth; a test for the case where the app
     and the static page disagree (that means formulas drifted).
  4. Static pages stay Ukrainian only; everything in the PWA through uk/en.

### КЕП / Дія.Підпис для актів
- **Status:** OPEN
- **Since:** 2026-12-16 ([iteration-act-kep-hint.md](iteration-act-kep-hint.md))
- **Context:** a master who works with companies asked for an act with legal force (КЕП). Diia offers the
  Дія.Підпис integration free of charge, but it needs a contract with the Ministry of Digital Transformation and
  both sides holding a КЕП.
- **Decision (owner):** for now a hint on the master's act screen — download the PDF, sign it in Diia
  (PostHog `act_kep_hint_click`). Come back to an integration if 5–10 masters ask for it, or the event shows the
  demand.

### The client portal's table is too narrow on a phone (backend `static/portal/index.html`)
- **Status:** RESOLVED — 2026-12-25 ([iteration-portal-phone-rows.md](iteration-portal-phone-rows.md))
- **Resolution:** at ≤ 480 px a line is two storeys (name across the width; «21 м² × 950,00» and the sum under it),
  the estimate (rooms included) and the act alike; a «%» line with no price reads «15 %»; quantities with a comma,
  a true minus. Computer and PDF untouched (`PortalTwoStoreyRowsTest`, screenshots 360 / 375 px).
- **Since:** 2026-12-17 (found re-shooting the landing's step 3; screen `C:\Work\prompts\landing-review-2026-12-17\portal-375-table.png`)
- **Context:** at 375–390 px the five columns (Назва · Од. · К-сть · Ціна · Сума) leave the name ~90 px: a work name
  wraps to 3–5 lines and words break mid-word («Ґрунтуванн / я», «гідроізоляці / ї», «Установка змішувача
  окремостоячого»). The client reads every line before signing — this is the page the signature hangs on.
- **Notes / options:** on narrow screens a two-line row (name full width; «21 м² × 250,00 = 5 250,00» under it, as the
  app's own estimate list does), or drop «Ціна» into the second line; `hyphens: auto` with `lang="uk"` at the very
  least. The act portal (`?a=`) and the PDF share the column set — check them together. Not fixed now (owner).

### Real masters' photos on the landing (with their consent)
- **Status:** OPEN
- **Since:** 2026-12-17 (design review: the «Для кого» stock photos read as a template)
- **Context:** the new landing's «Для кого» cards lost their photos (`Audience photos={false}`); the files
  (`card-master`, `card-brigadir`, `card-client`) stay for the old landing. Real masters at work — with written consent
  to show them — would bring photos back honestly.

### Remove the old landing (`LandingV1`) 30 days after LANDING_V2 shipped
- **Status:** OPEN
- **Since:** 2026-12-16 ([iteration-landing-v2.md](iteration-landing-v2.md))
- **Context:** the new landing ships behind `LANDING_V2` (on); the previous one stays in `LandingPage.tsx` so one line
  brings it back. Thirty days after the release: read admin «Відвідування» against the baseline in the iteration
  doc (median 12 s, 34 % past half, hero:register 19/199, registrations 11/199); if v2 stays, delete `LandingV1`,
  its sections, the `landing.*` keys only it reads (heroLine*, feat*, step*, control*, …), the flag, and the old
  `shot-*.webp` it alone shows.

### Public putty calculator (`/kalkulyator-shpaklivky`) — after the meetup
- **Status:** OPEN
- **Since:** 2026-10-25, stage 3 of the calculators iteration
  ([iteration-calc-packages.md](iteration-calc-packages.md))
- **Context:** stage 4 of the prompt: `PUTTY` = the starter coat (THICKNESS, «шпаклювання стін
  (старт, за потреби)») + the finish coat (QUANTITY, «шпаклівка стін під фарбування» / стелі), walls
  or ceiling, a page on the plaster page's template. Not started before the 4.11 freeze.
- **Notes / options:** same white-list shape as PLASTER; the page needs the same list sites (vite,
  `sw.ts`, sitemap, llms, five footers, OG card).

### Material norms deliberately refused after a second look (epoxy grout, decorative plasters)

- **Status:** OPEN — refused, with the evidence recorded so nobody repeats the search.
- **Since:** 2026-09-23 (V138; V137 §27.6 first listed them)
- **Context:** Both were looked up again for V138 and both stayed out. **Epoxy grout:** Ceresit
  CE 79's own table spans 0,08–12,40 кг/м² across formats, and Litokol Starlike is quoted at
  ~1,6 кг/м² for a 15×15 mosaic at a 2 mm joint where our CEMENT figure for the same geometry is
  0,6 — so epoxy is not cement × a constant; most of the difference is washing loss, which no sheet
  states. **Decorative plasters** beyond короїд/баранець: microcement 0,4–1,4 кг/м² per base coat and
  1,2–3,5 over the finish «depending on the desired effect»; venetian 0,5–1,0. A threefold spread
  inside one product name is a range, not a norm.
- **Notes / options:** Both are closed by the master's own practice, not by more searching — the
  same route V127's drywall figures took. Epoxy is the more valuable of the two: it is the most
  expensive grout on the market, so the position where a wrong figure costs the most is also the one
  we currently answer not at all.

### An estimate line does not remember the catalog position it came from (`catalog_item_id`)

- **Status:** OPEN — after the 11 November meetup
- **Since:** 2026-10-26, inline editing ([iteration-inline-editing.md](iteration-inline-editing.md))
- **Context:** `estimate_items` copies name / type / unit / price BY VALUE with no FK to `catalog_items`.
  The «Ціни відрізняються від каталогу» card therefore matches a line to the master's catalog by the
  exact key the template apply already prices by — `lower(trim(name))` + type + unit, unique per
  owner by `ux_catalog_items_owner_name_type_unit` — which is reliable (owner ruling: variant «а»).
  Since V220 the index is per trade (`ux_catalog_items_owner_trade_name_type_unit`): a master of two
  trades can hold the same name twice at two prices, and only the line's own trade tells them apart.
  What it cannot see is a RENAME: a line renamed in the estimate, or a catalog position renamed
  afterwards, falls into «Немає в каталозі», which is why that section's ticks are OFF by default.
- **Notes / options:** a nullable `estimate_items.catalog_item_id` (`ON DELETE SET NULL`) stamped by
  `addItemFromCatalog` / `addItemsFromCatalogBatch` / `applyTemplates`; old rows backfilled by the same
  name+type+unit key, unambiguous matches only. The card would then prefer the id and fall back to
  the key.

### `/api/catalog/import/*` has no caller in the current PWA (2026-11-20)

- **Status:** OPEN
- **Since:** 2026-11-20 (PWA 1.86.0 folded «Імпортувати прайс» into «Перенести в Majstr»)
- **Context:** the PWA no longer calls `/api/catalog/import/parse|commit`; `TransferService` reuses
  `CatalogImportParser` directly. The endpoints stay for installed apps that have not updated yet.
- **Notes / options:** delete `CatalogImportController` (and `PriceListReader` if nothing else reads it) once
  1.86.0 has been out a few weeks; the pasted-rows parse (`text/plain`) went with the page.

### Client pays from the portal (V217): what was left open

- **Status:** OPEN
- **Since:** 2026-11-19, V217 ([iteration-client-pay.md](iteration-client-pay.md))
- **Context:** «Оплатити» (card / IBAN + NBU QR / payment link) and «Я оплатив» with a receipt shipped.
  Left deliberately:
  1. **The QR was not scanned with a real bank app yet.** Format 002 was built from the published field
     rules and a 003 library's layout. The owner should scan it from Приват24 and monobank (screen and a
     saved photo) before masters are told — if a bank refuses it, try encoding 1 (UTF-8) or CRLF first.
  2. ~~A notice is not linked to the payment recorded from it~~ — RESOLVED before shipping: the notice
     carries `payment_receipt_id` and a `payment_status`, and «Кошти прийшли» is idempotent under a row lock.
  3. **No amount in the QR.** The act's «До сплати» or the economy «Залишок» could prefill it per page.
  4. **No bank-confirmed «оплачено»** — the receipt check proves the client SENT the money to the
     master's details, not that it ARRIVED; only the master's own acquiring (LiqPay / WayForPay / mono,
     keys stored encrypted) could. Wait until ФОП masters ask for exactly that.
  5. The card number is visible to anyone holding a portal link (it has to be, to pay); a revoke of the
     link is the only way to take it back. Worth one line in the settings hint if masters ask.
  6. **A forged receipt is recorded.** An edited screenshot with the right sum, the card's last four and
     a fresh date passes the check; the master's only defence is deleting the payment. Card matching is
     by the LAST FOUR digits (banks mask the rest), so a transfer to a different card ending the same
     also passes — with the same sum and date, an unlikely coincidence, accepted.
  7. **The receipt check is AI we pay for, FREE masters included** (owner ruling 2026-11-19), on the
     small model, behind the portal's write limiter and the flow's hourly budget (200/h, then every
     notice is PENDING «не вдалося прочитати»). Watch its spend; a per-master daily cap is the next
     lever. Real receipts from Приват24 / mono / Ощад / ПУМБ have not been run through it yet —
     collect a few and check what it reads before telling masters.
  8. **The client waits for the check** (a few seconds, «Перевіряємо квитанцію…») because it runs in
     the request, so the notice and the payment land together and the IT can see them; move it to a
     pool if it ever times out.
- **Notes / options:** each item is small and independent; take them as masters report.

### Every trade holds its own positions (V220): what was left open

- **Status:** OPEN
- **Since:** 2026-11-23, V220 ([iteration-trade-catalogs.md](iteration-trade-catalogs.md))
- **Context:** a shared library position is now a row per trade, each priced on its own. Left:
  1. **PRICE_DRIFT «Оновити мою ціну» updates every library row of that name** — the notice carries no
     trade, so a master of two trades gets both rows moved. Give the notice a trade when one complains.
  2. **The estimate's autocomplete can offer one name twice** to a master of two trades (one per trade,
     maybe at two prices); the row he picks decides the trade. A trade chip on the suggestion if it confuses.
  3. **A typed shared name with no estimate trade files under no group**, and dictation / the bot /
     «Перенести в Majstr» leave a name with two prices and no context unmatched (owner ruling: no guessing).
  4. Existing estimates, acts and signed documents keep the trade they were written with (snapshots).
- **Notes / options:** take each when a master reports it; none changes a figure the client reads.

### «New in the library» notice for pull-only additions

- **Status:** OPEN
- **Since:** 2026-10-26, V176 ([iteration-market-price-review-2026-10.md](iteration-market-price-review-2026-10.md))
- **Context:** V176 added 67 positions under a new catalog version without pushing them into
  masters' catalogs (owner ruling). The owner wanted one informational notice that leads to
  «Додати нові з довідника». Nothing can say that today: `COUNT` renders «Ваш каталог оновлено —
  Додано N позицій», which would be false, and the button only checks when it is tapped.
- **Notes / options:** a third `catalog_update_notices.kind` (e.g. `AVAILABLE`, N =
  `countNewFromCatalog` at read time rather than stored) plus PWA rendering that links to the button.
  Alternatively, a badge on the button driven by the existing count endpoint.

### V176's new positions have no material norms; the 34 deferred price rows

- **Status:** OPEN
- **Since:** 2026-10-26, V176
- **Context:** The 67 additions shipped priced but un-normed. V177 normed FLOORING's 11 (three left
  deliberately unanswered, named in the tests); the other 56 (TILING, PAINTER, DRYWALL, ELECTRICAL,
  PLUMBING, DEMOLITION, BUILDER) still answer nothing in the calculator. The decision file's 34 `deferred` rows (e.g. two-component waterproofing 273, herringbone
  laminate 500, PAINTER's 11 organizational zeros, BUILDER's «240 × N» fence/facade rows) are
  untouched and still to discuss.
- **Notes / options:** a norm pass trade by trade, with
  a before→after preview for the owner first.
- **Update (2026-11-19, V216 — status unchanged, still OPEN):** 19 more un-normed ELECTRICAL
  additions in V176's shape ([iteration-electrical-lviv-positions.md](iteration-electrical-lviv-positions.md)).
  The cable-by-section rows (16–35 / від 50 мм²), the earthing strip and the tray parts are the ones a
  norm would answer (a metre of cable, of strip, of lid); the rest are client-chosen devices or labour.
- **Update (2026-11-25, V224 — status unchanged, still OPEN):** 161 more un-normed additions from
  the Lviv price sheet, incl. the two new trades DOORS_WINDOWS and CLIMATE
  ([iteration-lviv-gap-positions.md](iteration-lviv-gap-positions.md)). FLOORING's two are named in
  the flooring norm tests. Owner: re-check the whole library's prices every 2–3 months — V176 was
  2026-10-25, so the next pass is due ≈ late January 2027.

---

### Calculator review 2026-11: what is queued

- **Status:** IN_PROGRESS — 2026-12-25 step 2 built (V254, [calc-norms-review-2.md](calc-norms-review-2.md)):
  mosaic grout 1,3 at 2 mm (the joint habit does not rescale mosaic), clinker floor 2,1, outdoor porcelain 0,33,
  mesh beside both plasters «по сітці». Kept, not confirmed by two sources: semi-dry screed (cement + sand + fibre —
  no cement recipe with two sources), paving on «гарцовка», OSB fixings, airless, 3D panels. Owner: «Цементно-піщана
  стяжка» stays bags of dry mix; NEXT step — the hint «площа обох сторін» for «перегородки 2 сторони»
- **Since:** 2026-11-27, V227 ([iteration-calculator-review-2026-11.md](iteration-calculator-review-2026-11.md))
- **Context:** step 1 (own allowance, sets/points, concrete, 3D fence by sides) shipped. Queued, one
  at a time, each with a before→after table for the owner first:
  1. Grout for mosaic 0,6 → ~1,1–1,4 kg/m² (6 positions + the public calculator); clinker floor
     0,8 → by format; «кабанчик» 0,5 → ~0,7 — these UNDER-buy.
  2. «Напівсуха стяжка механізована (з фіброю)» buys 80 kg/m² of bagged mix — should be cement +
     sand + fibre.
  3. Tile adhesive C1 for 300×300 / 300×600 (5,2 / 7,8) reads high — check against sheets.
  4. Parquet lacquer at sanding: 2 coats (0,22 l/m²), usually 3.
  5. Missing companions: paving on «гарцовка» (cement + sand), facade plaster «по сітці» (mesh), OSB
     on screed (fixings); airless and 3D-panel paint at the wall-paint 0,22.
  6. Owner to decide: «Цементно-піщана стяжка» — bagged mix (today) or cement + sand; «перегородки 2
     сторони» — the master types both faces (V127 ruling) while the public calculator doubles one
     face; a hint on the materials screen?
- **Notes:** the read-only (signed) estimate row still keeps the (i) as its own column — owner,
  2026-11-27: leave as is.

### Are object tasks and notes typed by hand at all?

- **Status:** OPEN
- **Since:** 2026-12-02, PWA 1.99.0 ([iteration-tasks-notes-one-sheet.md](iteration-tasks-notes-one-sheet.md))
- **Context:** the owner found «Швидкий запис», «Що треба зробити» and «Нотатки» confusing; they now
  share one ⋮ entry and one sheet, nothing removed. Before dropping either, count on prod how many
  masters write tasks / notes by hand vs through the bot and «Вхідні».

### The PWA's main chunk is past 2 MB

- **Status:** RESOLVED (2026-12-13, PWA 1.108.1 `69858ae`) — every screen but the landing is its own chunk;
  `main` 2.19 MB → 1.25 MB (391 KB gzip). Details: [iteration-lazy-screens.md](iteration-lazy-screens.md).
- **Since:** 2026-12-01, PWA `dff17f9`
- **Context:** `main-*.js` crossed Workbox's 2 MiB precache default on Cloudflare and 1.98.0 failed to
  deploy; the cap was raised to 4 MiB. Splitting the main chunk (lazy routes) is the real fix, before it
  grows into the new cap.

### Photo markup → «Траса»: metres and fittings
- **Status:** IN_PROGRESS (2026-12-07, PWA 1.101.0, shipped 2026-12-08 `8862385`) — METRES built: «Траса» (layer v2,
  `route` item) sums metres per route type, typed or ≈ from the photo's typed dimensions, and «В кошторис з
  фото» turns them into lines of his catalog. Still open: fittings (bends/tees at the vertices), materials
  / the shopping list, штроба metres from electric routes.
- **Since:** 2026-12-03, V233 ([iteration-photo-markup.md](iteration-photo-markup.md))
- **Context:** a plumber/electrician draws the run on the photo before the wall is closed. The layer's
  colours are already trades (cold/hot water, electrics) and every element keeps its own value, so a
  «Траса» tool (a polyline with a length per segment, bends/tees counted at the vertices) can sum metres
  per colour and count fittings. Not built in step 1. Decide: a new item kind in the layer (`v` bump), and
  whether its totals go to the shopping list.

### Photo markup → measurements («стіна мінус прорізи»)
- **Status:** RESOLVED (2026-12-07, PWA 1.101.0, shipped 2026-12-08 `8862385`) — «В обміри» (`toMeasurements.ts`) writes
  one SURFACE: a wall (width = Σ horizontals, height = the longest vertical, minus the ticked openings) or a
  floor/plan, into a new or existing room, through the offline-safe measurement actions; the copy is the
  master's to edit. See iteration-photo-markup.md «В обміри — step 3».
- **Since:** 2026-12-03, V233
- **Context:** a wall's two sizes and its openings (W × H × count) are on the photo already; turning them into
  a SURFACE measurement (Σ plane − openings) would save typing them twice. Needs a way to say which two
  sizes are the wall's width and height (a «стіна» item or a tick), and the measurement must stay the
  master's to edit after the copy (snapshot, like estimate lines).

### Photo markup: a grid over the photo (on demand)
- **Status:** IN_PROGRESS (2026-12-12, PWA 1.107.0). The perspective-correct grid ships with «Еталон стіни»:
  it is drawn on a wall reference while the reference is picked, or while «Рівно» lays a route on it. Still
  open is a free grid on a photo with no reference, which waits for the owner's word after he tries this.
- **Since:** 2026-12-12, the owner's own try on a phone ([iteration-photo-markup.md](iteration-photo-markup.md))
- **Context:** the owner asked for a grid to draw routes straight: off by default, switched on when needed,
  with a size the master sets (photos differ). Built first instead: «Рівно» (every route leg strictly
  horizontal / vertical) and guides from the points already placed — both work on any photo.
- **Notes / options:** a screen grid is only true on a photo taken square to the wall; perspective makes a
  wall's lines converge, so a route «straight by the grid» can be crooked against the wall. If built: off by
  default; step in cm (10 / 25 / 50) when the photo has a scale (`mmPerPx`), else «дрібна / середня /
  крупна»; snapping to it optional. A perspective-corrected grid (four corners of the wall → homography) is
  a step of its own. Decide after the owner has used «Рівно».

### Photo markup → Bluetooth laser meters
- **Status:** OPEN
- **Since:** 2026-12-03 (asked by a master after the 2026-12-01 meeting)
- **Context:** a dimension already carries `source: 'manual' | 'laser'`. Two paths: (1) the meter's
  **keyboard (HID) mode** types into the keypad's field today — works on iPhone and Android, needs only that
  the field accepts what it types (unit, a trailing «m», an Enter); (2) **Web Bluetooth** per brand (Leica,
  Bosch, Mileseey…), **Android Chrome only — iOS Safari has no Web Bluetooth**, and every brand speaks its
  own protocol. A store app (Capacitor) would open iOS but not the per-brand work. Ask the channel which
  meters masters own before choosing a brand.

### Photo markup: a photo shown under an ACT
- **Status:** RESOLVED (2026-12-04, V234, shipped 2026-12-08 `8862385`) — «Фото до акта»: the master picks object photos
  in the act editor («Приховані роботи» first), the client sees them on the act page and in its PDF, and the
  signature keeps its own copy. See iteration-photo-markup.md «Follow-ups».
- **Since:** 2026-12-03, V233
- **Context:** the owner's brief asked for «Приховані роботи» to appear under the relevant estimate OR act.
  The act's portal (`?a=`) shows no object photos at all today (only the act's own receipts), so step 1 keeps
  the existing rules (estimate-linked under the estimate, unlinked in «Фото обʼєкта», the photos link). An
  act link would be a photo → act relation and a block on the act page.

### Price review 2026-12: duplicates and wrong units
- **Status:** RESOLVED 2026-12-11 — V242 merged nine pairs, changed five units and removed two rows; see [iteration-market-price-review-2026-12.md](iteration-market-price-review-2026-12.md). Group 5 (sources disagree) still waits for a master.
- **Since:** 2026-12-11, V241 ([iteration-market-price-review-2026-12.md](iteration-market-price-review-2026-12.md))
- **Context:** `C:\Work\prompts\price-review-2026-12\SUMMARY.md` groups 2–3 were left out of V241 by
  the owner's ruling. **Duplicates with different prices** (a merge needs a rename migration and
  `CatalogRenames`): діммер 310/300; мауерлат/маурлат 170/200; OSB 240/170; плівкова гідроізоляція
  60/134/220; мастика 100/150; арки 1500/1300; другий рівень стелі vs перепад рівнів; ґрунт PAINTER vs
  DRYWALL; вивіз сміття 600 vs 0; тіньовий профіль 600 vs 100; the three FLOORING primings 43/40/90.
  **Wrong units** (a unit change is a new position, never an in-place edit): короб під інсталяцію
  PIECE→M2; підключення радіатора POINT→PIECE; «Монтаж вентиляції» LINEAR_METER→PIECE; армування
  кладки in both LM and M2; лиштва SET vs PIECE. Group 5 (sources disagree: ІЧ-плівка, розпашні ворота,
  металоконструкції за кг, гвинтові палі, балконний блок) waits for a master.
- **Notes / options:** prepare a before→after preview with one question per row before any migration.

### «Скасувати» in a leave-guard dialog still leaves the screen (Android «Назад»)
- **Status:** RESOLVED 2026-12-11 (PWA 1.104.1) — the dialog's own history entry was pushed before the
  router's restoring `go(+1)` landed and wrote over the editor's entry; the question a blocked Back raises
  now takes no entry (`Modal`/`ConfirmDialog` `history={false}`). See
  [iteration-sentry-2026-12.md](iteration-sentry-2026-12.md).
- **Since:** 2026-12-04 (found while looking at the photo-markup follow-ups in a real browser)
- **Context:** `useLeaveGuard` + a `ConfirmDialog`: system «Назад» on a screen with unsaved edits opens
  the dialog as intended, but «Скасувати» does NOT keep the master on the screen — he lands on the
  previous one anyway. Reproduced on the ACT editor (pre-existing, not new) and on the markup editor
  (Playwright, 375 px: edit → `goBack()` → «Скасувати» → URL is the previous screen). Likely a race
  between react-router's blocker restoring the POP and `modalHistory` pushing/popping the dialog's own
  history entry (`closeModalEntry` → `history.go(-1)` after `blocker.reset()`).
- **Notes / options:** the markup editor is covered meanwhile by its DRAFT (the work comes back on the
  next open); the act editor has no draft, so there the edits are lost. Fix in the shared pair
  (`useLeaveGuard` / `modalHistory`), with a test that drives a real POP, not a click on ✕.

### Receipt link: what v1 leaves out (iteration-receipt-link)
- **Status:** OPEN
- **Since:** 2026-12-04, V235
- **Context:** (1) **Offline take-from-object** — the photo is copied on the server, so the action is
  disabled without a connection; a queued take would need the outbox to carry only the id. (2) **The reverse
  direction** — an object receipt photographed AFTER the act was signed, no QR: nothing asks, the act is
  frozen. (3) **Old doubles** — no backfill (signed acts are frozen); the SQL that lists likely ones is in
  the iteration doc, for the owner to look at by hand.
- **Notes / options:** (1) is cheap once a master asks; (2) could reuse `PossibleTwins` from the object side
  as a warning only.

---

## Resolved

(nothing yet — when items close, move them here with a one-line resolution and the commit SHA)

### Market price review 2026-12: eight trades not yet checked
- **Status:** RESOLVED 2026-12-11. V241 repriced all nine remaining trades (451 library rows, one
  price per job). The duplicates and wrong units are a new item, «Price review 2026-12: duplicates
  and wrong units», a few items above. The three FLOORING primings are still open there.
- **Since:** 2026-12-10, V240 ([iteration-market-price-review-2026-12.md](iteration-market-price-review-2026-12.md))
- **Context:** V240 rechecked TILING and FLOORING only. BUILDER, DRYWALL, PAINTER, ELECTRICAL,
  PLUMBING, DEMOLITION, METAL and CLIMATE still carry their V176 (2026-10-26) prices, and masters
  report the market moving every 1–2 months. The CSVs are ready in
  `C:\Work\prompts\price-review-2026-12\`.
- **Notes / options:** Run one trade or two per research run, writing the report incrementally
  (two earlier runs lost everything to a session limit). The FLOORING report also flags three
  primings at three prices for one job (43 / 40 / 90). The owner was not asked about them.
