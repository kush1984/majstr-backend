# «Помічник», етап 4 — підказки майстру (V250, PWA 1.117.0)

- **Status:** ✅ code + tests + UI check, NOT committed (owner's OK pending, the stage stops here).
- **Migration:** V250 — `estimates.sent_at`, `estimates.client_viewed_at`, `estimates.agreed_offline`; `nudge_state`,
  `nudge_pref`, `nudge_event`.
- **Plan:** FREE (every kind), push / Telegram only about the client.

## Goal (owner, 2026-12-22)

A few, well-timed nudges so nothing sent goes quiet: ESTIMATE_NOT_SENT (ready, not sent, 24 h), CLIENT_SILENT (sent
2+ days, no signature or reply; «відкрив <коли>, але не підписав»), ACT_NOT_SIGNED (3 days), CLIENT_OWES (off by
default). The rules live in one place (`NudgePolicy`).

## Owner's decisions (2026-12-23)

1. **«Він погодився» = «Погоджено усно» → SIGNED** (`estimates.agreed_offline`, the V150 snapshot's `Signer.offline`),
   like a paper signature on an act. One confirm line first: «Клієнт погодив цю ціну? Кошторис стане незмінним;
   змінити можна через «Перевідкрити для змін».». The client's page and the PDF read «Погоджено усно (позначив
   майстер, <дата>)», never «Підписано клієнтом». No push / Telegram «клієнт підписав»; not an online signature in
   GTM / PostHog (its own `estimate_agreed_offline`); the admin counts «онлайн» and «усно» apart. Economy, acts,
   «В роботі», ReopenGuard — as for any SIGNED.
2. **Only what was sent in the last 14 days.** Sent BEFORE the release (3–14 days ago): at most ONE reminder, never
   both; «one nudge on the home screen at a time» and «≤ 1 push a day» hold on the first day too.

## Data

- `estimates.sent_at` — stamped where DRAFT → SENT happens (`ShareLinkService.flipToSentIfDraft`,
  `ProjectPortalService.flipVisibleDraftsToSent`); backfilled from `updated_at` for SENT rows (they are older than 14
  days in practice — no nudge). The silence clock = the earlier of `sent_at` and `text_sent_at`.
- `estimates.client_viewed_at` — the last time a client page showing it was opened (the public estimate / project
  portal reads; never the master's preview). A link preview bot does not run the page's JS, so it never stamps.
- `nudge_state` (owner, kind, entity, reminders delivered, last day shown, snoozed until, muted, …) — one row per thing;
  `nudge_pref` (owner, kind, enabled) — absent = the kind's default; `nudge_event` — shown / pushed / snoozed / muted /
  acted, the admin's figures.

## Rules (`NudgePolicy`)

- One nudge at a time on the home screen (the most urgent: client-facing first, then the oldest).
- Max 2 reminders per thing (CLIENT_SILENT day 2 and 5, ACT_NOT_SIGNED day 3 and 6, CLIENT_OWES day 3 and 7,
  ESTIMATE_NOT_SENT day 1 and 3); a reminder is a DAY it was shown or pushed; then silence.
- Push + Telegram through `MasterNotifier`, about the client only (not ESTIMATE_NOT_SENT), ≤ 1 a day, sent by the
  9:05 Kyiv run (inside 9:00–20:00), no names and no sums.
- Gone by itself once acted on (sent, signed, rejected, paid, a client message after the send); never on «Приклад»,
  a cancelled or a completed object.
- «Завтра» (snoozed to tomorrow 9:00), «Не нагадувати про цей кошторис» (the thing, for good), «Не нагадувати про
  такі» (the kind), «Нагадати клієнту» (a sheet with a ready text + share; we send the client nothing).
- «Я → Підказки»: a switch per kind, the muted things with «Повернути».

## Where it lives

- Backend: `service/nudge/NudgePolicy` (pure rules), `NudgeService` (candidates by SQL, state, actions, the push),
  `NudgePushJob` (9:05 Kyiv), `NudgeController` (`/api/nudges/current`, `…/{kind}/{entityId}/snooze|mute|unmute|acted`,
  `/prefs`, `PUT /prefs/{kind}`); `ClientViews` (the client page stamps `client_viewed_at`, its own transaction,
  fail-soft); «Погоджено усно» — `PublicEstimateService.agreeOffline` → the shared `applySignature`, `EstimateAgreementService`,
  `POST /api/estimates/{id}/agree-offline`; `EstimateResponse.agreedOffline`, `EstimateSummary.agreedOffline`,
  `PublicEstimateView.Signature.agreedOffline`; the estimate PDF's «Погоджено усно (позначив майстер, дата)»; the portal
  banner; the admin: funnel «Мають підписаний онлайн» + «Погоджено усно», «Помічник» → «Підказки» table.
- PWA: `features/nudges` — `NudgeCard` (home, after «Продовжити»), `RemindClientSheet` (text + share / copy, the link
  fetched before the tap), `NudgeSettingsPage` (`/profile/nudges`, «Я → Підказки»), `reminderText`; the estimate's badge
  and the object's list say «Погоджено усно»; `ConfirmDialog` got `tone="primary"` for a confirmation that deletes nothing.

## Not in 4 (said so, not hidden)

- «Що нового» 1.117.0 keeps its three points (rule ≤ 3) — nudges are not named there; the owner chooses.
- A rejected estimate is not nudged; CLIENT_OWES ships off.
- The second reminder of a thing he already reminded the client about still comes on its day (day 5) — by the rule
  «максимум 2».

## Tests

Backend: `NudgePolicyTest` (4: day 2 / 5, the window, one reminder when both are due, order, push texts without names or
sums, Ukrainian «дні / днів»), `NudgeIntegrationTest` (9: day 2 → not 3 → 5 → silence; sent before the release = one;
a client message / the sample / a cancelled object = none; «Завтра», mute + «Повернути», a kind off; his draft after
the client and never pushed; one push a day; a foreign thing 404 with nothing written; «Погоджено усно» = SIGNED,
snapshot offline, online / offline counted apart, the nudge gone, twice refused, a foreign estimate refused; the
client's page stamps `client_viewed_at` and says «Погоджено усно»), IDOR matrix (+5 routes; `PUT /prefs/{kind}`
exempt — a kind, not an id). PWA: `Nudges.test.tsx` (7).

## UI check

375 px and 1536 px, backend mocked: the home card (title, the object on its own line, «Ціну надіслано 2 дні тому ·
відкрив учора, не підписав», «Нагадати клієнту» · «Він погодився» · «Завтра» in one row), «⋯» (the two mutes), the
reminder sheet with the link, the «Він погодився» confirm, «Я → Підказки». Fixed because of it: the line cut at
«цін…» (split in two), two orange main buttons on the home screen (the card's is now a small dark pill), «Так, погодив»
painted red like a delete, «Завтра» wrapping at 375 px, the «⋯» label colliding with «Сповіщення» («Інші дії»).

## Deep review, block A (2026-12-23, no migration, not committed)

- **A1 — a portal signature waited 30 s on itself.** `signPortal` answered with `viewPortal`, which stamped «відкрив»
  (`ClientViews.opened`, a REQUIRES_NEW transaction) on the very estimate row the signature held: the stamp waited for
  the signature, the signature for the stamp, until the 30 s statement timeout. Now the answer to a signature is the
  portal page WITHOUT the stamp — signing is not opening. `PortalSignWhileViewedIntegrationTest` (viewed 15 min ago /
  never: 35 s and 30 s before, under 4 s after; the stamp stays old after signing — on the signed sheet and on
  another sheet of the same portal, which is what tells this fix from A2's).
- **A2 — the stamp never inside the page.** `ClientViews.opened` hands the ids to `ClientViewStamp` after the page's
  transaction commits (`AfterCommit`; at once outside one), on its own pool (`@Async("metricsExecutor")`), each
  statement its own; anything that goes wrong is reported and forgotten (`BackgroundErrors`). `ClientViewsTest`
  (inside a transaction the stamp waits for the commit; a failing stamp never reaches the page);
  `NudgeIntegrationTest` waits for the now-asynchronous stamp.
- **A3 — two nudges that nagged for nothing.** `CLIENT_SILENT` is not shown when another version of the same deal is
  signed: its parent, a duplicate of it, or another duplicate of the same parent (`duplicated_from_id`).
  `ESTIMATE_NOT_SENT` is not shown when the master made the estimate's PDF after its last change — `pdf_render` knows
  the object, not the estimate, so an object's estimate PDF made since counts (enough per the owner). Two tests in
  `NudgeIntegrationTest`.

## Owner's corrections after block A (2026-12-24, not committed)

- **CLIENT_SILENT** — another version silences the reminder only if it was signed AFTER this one was sent
  (`v.signed_at >= least(e.sent_at, e.text_sent_at)`): a signed original no longer silences a new copy waiting for its
  own signature. A signed consolidated estimate this one went into (`estimate_consolidation_sources`) silences it too.
- **ESTIMATE_NOT_SENT** — not shown when a copy of it (`duplicated_from_id`) or a consolidated estimate it went into
  was sent (SENT or `text_sent_at`) or signed.
- **C4 (deep review)** — «Він погодився» on an estimate with no position is refused, 409 `ESTIMATE_EMPTY`; positions
  at 0 ₴ are agreed as before (owner, 2026-12-24) (`EstimateRepository.hasNoLines`, the same lines as the production half in `iteration-deep-review-c.md`, so the
  merge meets itself).

Tests: `NudgeIntegrationTest` (+4: signed before the send, a signed consolidated one, a copy / a consolidated one that
went out, «погоджено усно»: no position refused, a 0 ₴ position agreed); the earlier version test now sets `signed_at`. Each undone → red.

## Owner's review, round 3 (2026-12-24, not committed)

- **«Нагадати клієнту» for an act** — the reminder IS the act's link: when it could not be made, «Надіслати» and
  «Скопіювати текст» stay disabled and «Спробувати ще раз» mints it again. `Nudges.test.tsx`.
