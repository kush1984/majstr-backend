# Auto-renew that actually renews (V243, PWA 1.110.0)

- **Status:** ✅ shipped 2026-12-15 (f510c01, a6c3286). **Live on prod since 2026-12-17:**
  `BILLING_TOKENIZATION_ENABLED=true` on Railway; the owner's own 299 ₴ card payment (22:38) came back
  `card_save = PENDING` (the webhook carried no token yet), the hourly reconcile at 23:20 turned it `SAVED` and
  auto-renew on — the 24-hour PENDING path works as designed.
- **Migration:** `V243__auto_renew_card_save_and_cycle.sql`.
- **Builds on:** [iteration-auto-renew.md](iteration-auto-renew.md) (V40), [iteration-annual-tariff.md](iteration-annual-tariff.md).

## Goal (owner, 2026-12-15)

Admin showed «Автопродовження увімк.» = 0 and all 9 payments «оплатив сам»; 7 masters ever paid, 4 pay now —
they stop because they must remember to pay each month. A master who paid should stay PRO by default, honestly,
with zero risk of a double charge.

## Diagnosis (step 1)

- Everything was built (V40): the box «Продовжувати автоматично» (default ON) → `saveCardData` → on the success
  webhook `GET /merchant/wallet?walletId=<ours>` → token → `auto_renew = true`; a daily charge job.
- **Prod (read-only aggregate, owner ran it):** 7 payers · 4 ticked the box · 4 wallet ids · **0 cards saved** ·
  0 auto-renew.
- **monobank `invoice/status` of one of those payments:** `success`, 299 ₴, `paymentMethod: monobank`, **no
  `walletData` at all** — nothing was tokenized.
- **Why:** monobank's docs — «Токенізація недоступна за замовчуванням. Для підключення функції зверніться в
  службу турботи». Our code also (a) ignored `walletData` in the webhook, (b) asked the wallet by OUR wallet id
  (monobank may return the first token's canonical id and ignore ours — card dedup), (c) logged an empty wallet
  nowhere, so the failure was silent. Backend logs do not reach Sentry, so nobody could see it.
- **Owner:** wrote to monobank support to enable tokenization (2026-12-15). **Their answer (18:18):** enabled
  for our terminal, live in 48 hours; check by creating an invoice with `saveCardData` (`invoiceId` + `pageUrl`,
  no error). **A payment made in the monobank app never saves a card**; a card and Apple Pay / Google Pay do.
  The invoice API has no field to hide the app option.

## What changed

### Backend
- **`app.billing.tokenization-enabled`** (`BILLING_TOKENIZATION_ENABLED`, default **false**; dev true). Off: a
  checkout never asks to save the card (a stale client's tick is a no-op) and `GET /api/plan/limits` sends
  `autoRenewAvailable: false`, so the PWA offers no box.
- **The card comes from the payload, not a wallet lookup.** `payments.card_save` (V243): NULL = did not ask,
  `PENDING` → `SAVED` / `FAILED`. On success, `walletData.status = created` + `cardToken` saves token, the mask
  from `paymentInfo.maskedPan`, monobank's canonical `walletId` (sent again on the next checkout, as monobank
  asks), the period, and turns auto-renew on. `new` / absent → stays PENDING; **`BillingReconcileJob`** (hourly)
  asks `invoice/status` again (HTTP outside any transaction, applied under the master's row lock); after
  **24 h** with nothing, or `failed` at once → `FAILED`, Sentry warning, and the master is told
  «Автопродовження не ввімкнулося». **Paid in the monobank app** (`paymentInfo.paymentMethod = monobank`, no
  walletData) → `FAILED` at once, no Sentry (expected), and the notice says to pay by card, Apple Pay or Google
  Pay next time. The old `firstWalletCard` (HTTP inside the webhook transaction) is gone.
- **One charge per cycle.** `payments.renews_until` = the `plan_expires_at` an AUTO_RENEW charge renews; unique
  partial index `ux_payments_auto_renew_cycle (user_id, renews_until) WHERE kind = 'AUTO_RENEW' AND status IN
  (PENDING, PROCESSING, SUCCESS)`; `prepareAutoRenew` takes `findByIdForUpdate`, re-checks auto-renew + card and
  that nothing is in flight or paid for the cycle. The webhook stays the only source of truth for success
  (`claimForGrant`), so a success delivered twice renews once.
- **Charged a day ahead** (`CHARGE_AHEAD = 1 day`): the job takes subscriptions ending within the next day, so PRO
  never lapses on the way; stacking from `planExpiresAt` loses no days.
- **Retries: day 0, 1, 3** (`MAX_ATTEMPTS = 3`, `RETRY_GAPS` 1 d, 2 d, an hour of cron slack). **Grace 5 days**
  (owner; `BILLING_GRACE_DAYS` default 3 → 5): PRO holds, the downgrade job ends it after grace and clears
  auto-renew.
- **Notices** — `AutoRenewNotices`, the letter as before + `MasterNotifier` (push + Telegram), all → `/profile`:
  T-3 «Автопродовження PRO <дата>» (date = the charge day, sum, card mask, how to switch off);
  «PRO продовжено до <дата>»; «Не вдалося списати 299 ₴» on the FIRST failure (we'll retry) and the LAST (we
  stopped, PRO until the grace end, pay in the profile) — a repeated failure webhook is told nothing new.
- **Switch off** unchanged: `PATCH /api/profile/auto-renew`, instant, PRO to the end of the paid period; the
  charge path re-checks under the lock, so a tap during the job wins.
- **Admin «Підписки та гроші»:** «З автопродовженням» (on AND a saved card — it counted the flag alone) and
  «Автосписання за 30 днів» ok / failed; the overview tile moved there.

### PWA (1.110.0)
- Purchase sheet: the box only when `autoRenewAvailable`; while ticked, «Оплатіть карткою, Apple Pay або Google
  Pay — при оплаті через застосунок monobank картка не зберігається.» (`billing.autoRenewPayHow`); under «Оплатити» one line says what the tap commits to —
  «Автоматично продовжується щомісяця, 299 ₴. Вимкнути можна будь-коли в Профілі.» (6 months / year variants),
  or «Разова оплата, без автосписань.».
- Profile «Підписка»: the auto-renew block shows only with a saved card or while auto-renew is available.
- New keys `billing.payRenewNote{Month,HalfYear,Year}`, `billing.payOneTimeNote`, `billing.autoRenewPayHow` in
  uk + en.

## Not changed / confirmed
- Masters paying by hand are never charged by themselves: a charge needs a saved card, which only a payment with
  the box ticked saves. The 4 who ticked it earlier have no card — nothing is switched on for them.
- No card number stored or logged (token + mask only, as before); nothing new reaches PostHog / GTM.
- `CheckoutRequest` unchanged → `request-dtos.json` unchanged.
- The public offer still has no recurring-charge clause (open-questions) — owner deferred.

## Tests
- `AutoRenewIntegrationTest` (Testcontainers): two job runs at once + a third → one charge; not due → only one
  reminder; failure → retry day 1 and 3 → told first and last, no 4th; switched off mid-period → no charge, PRO
  to the end; success webhook twice → renewed once, told once; checkout with the box → card from walletData;
  `walletData.status = new` → saved by the reconcile; no walletData for 24 h → FAILED + told. Unit: paid in the
  monobank app → FAILED at once, told why, no alarm.
- `AutoRenewServiceTest` (schedule, a day ahead, grace 5, quiet on a lost race), `BillingServiceTest`
  (walletData created / absent / failed, tokenization off → no `saveCardData`, canonical wallet id reused, a
  repeated failure told once, the refusal path told).
- PWA `UpgradeIntentModal.test` — the box hidden while unavailable and the payment one-time; the line under the
  pay button per period.

## Gotchas
- **Tokenization is a monobank switch, not code.** Until support enables it, `BILLING_TOKENIZATION_ENABLED` must
  stay false — otherwise the box is back and saves nothing (now loudly: FAILED + Sentry + a notice).
- After enabling (live from ~2026-12-17 18:30): monobank's check — an invoice with `saveCardData` answers
  `invoiceId` + `pageUrl`; then `BILLING_TOKENIZATION_ENABLED=true`, ONE real 299 ₴ payment **by card** with the
  box, `payments.card_save = 'SAVED'`; refund it in the monobank cabinet if wanted. **Done 2026-12-17:** the
  first token arrived through the reconcile, not the webhook — expect PENDING for up to an hour, not an error.
- Prod may set `BILLING_GRACE_DAYS` explicitly — check Railway; the code default is 5 now.
- **A new `@SpringBootTest` configuration is a new connection pool.** `AutoRenewIntegrationTest` first had
  properties/mocks of its own; the extra cached context pushed the shared Testcontainers Postgres past
  `max_connections` and 8 unrelated migration ITs failed with «too many clients». It now shares exactly the
  properties and `@MockitoBean`s of `BillingChargeIntegrationTest` — one context for both. Full build: 2934 tests
  green.

