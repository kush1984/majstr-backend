# From a PRO button to a payment: the diagnosis, and «Впирались у ліміт — напиши їм» (admin)

- **Status:** ✅ part 2 (admin block) pushed 2026-12-21, backend `1333e03`. Part 1 — diagnosis
  only; no change to the master's path until the owner says which of the proposals below to build.
- **Migration:** none. **PWA:** none (the admin is `static/admin/index.html` in this repo).

## Goal (owner, 2026-12-21)

Admin «Інтерес до PRO»: 55 unique, 159 clicks, «Подали заявку: 0»; by trigger PROFILE 56, OBJECT_LIMIT 47,
OBJECT_PROFIT 19, RECEIPT_IMPORT 15, SKETCH_IMPORT 9, MEASUREMENTS 7 — and only a few payments. (1) Diagnose
every PRO button's way to the payment, no changes; target: any PRO button → payment in ≤ 2 taps, no «заявок».
(2) A list of warm masters for the owner to write to personally.

## Part 1 — what a master sees after the tap (read from the code, 2026-12-21)

All of them open ONE sheet — `UpgradeIntentModal` — never the old form. Its «Оплатити» creates the monobank
invoice and leaves the app for monobank's page. Taps below = from the PRO button to monobank's page, for a
master whose email is verified.

| Trigger | Where | What opens | Taps |
|---|---|---|---|
| PROFILE | Профіль «⭐ Оновити до PRO» | «Оновити до PRO»: 1 / 6 / 12 міс (1 міс picked), auto-renew ticked | 2 |
| PROFILE_OBJECT | Профіль «Купити обʼєкт разово — 149 ₴» (every FREE master, not only at the cap) | «Купити обʼєкт разово» | 2 |
| OBJECT_LIMIT | banner «Ще обʼєкт →» (Головна, Обʼєкти, Новий обʼєкт) or «Новий обʼєкт» at the cap | «Обрати тариф», tab «Один обʼєкт · 149 ₴» picked, tab «PRO · підписка» beside it | 2 (149 ₴) / 3 (PRO) |
| OBJECT_PROFIT | economy: the 🔒 profit teaser AND any money write on FREE («Гроші обʼєкта» `onLocked`) | «Оновити до PRO» | 2 |
| RECEIPT_IMPORT | receipt import sheet | «Оновити до PRO» | 2 |
| SKETCH_IMPORT | measurements «Розпізнати ескіз» | «Оновити до PRO» | 2 |
| MEASUREMENTS | measurements banner «Дізнатися про PRO →» | «Оновити до PRO» | 2 |
| ESTIMATE_IMPORT | import page / «Перенести в Majstr» banner | «Оновити до PRO» | 2 |
| ESTIMATE_LIMIT | object card banner at the estimate cap | «Оновити до PRO» — **PRO only, no 149 ₴** | 2 |

Also counted: READ_ONLY_OBJECT (view-only banner → choice with «Розблокувати» 149 ₴), PHOTO_LIMIT, OFFLINE_LIMIT,
REGIONAL_PRICES (banners → PRO).

**Where people are lost (code, not data):**

1. **Unverified email.** `BillingService` refuses every checkout with 403 `EMAIL_NOT_VERIFIED` BEFORE an invoice
   exists. Every trigger but PROFILE lets him pick a tariff, tap «Оплатити», and only then shows «Спочатку
   підтвердіть email» — he leaves for the mailbox, and on return nothing brings him back to the sheet.
   PROFILE asks for the email first. How many clickers this is on prod — the «Email не підтв.» column below.
2. **The PRO sheet does not name what he tapped for.** Its body is one line for everyone: «Необмежено
   об'єктів і кошторисів, ваш логотип на PDF-кошторисах, голосові в Telegram-боті.» A master from
   «Розпізнати ескіз», «Чеки», «Прибуток» or «Імпорт» reads nothing about receipts, sketch, profit or import.
3. **ESTIMATE_LIMIT offers PRO only.** A paid object has unlimited estimates, but `ProjectService.unlock`
   refuses a writable object (`OBJECT_NOT_LOCKED`) — offering «Тільки цей обʼєкт — 149 ₴» there needs a
   backend change (unlock = stamp `paid_at` on a writable FREE object too).
4. PRO's pay button says «Оплатити» without the sum (the sum is in the picked row and in the note under it).

**«Подали заявку» is a dead stub.** It counts `upgrade_event.type = INTEREST`, written only by
`POST /api/upgrade/interest`. The PWA's last call to it went away in b12f96a (2026-07-02, «Real payment (PRO):
monobank checkout modal»); `upgradeApi.interest` is still in `src/api/upgrade.ts` with no caller. Nobody can
submit it — prod's 0 is by construction.

**Screens at 375 px** (mocked FREE master at 2 / 2): the banner reads clearly («Ще один — разово, без підписки,
або безліміт у PRO»); the choice sheet's «Оплатити 149 ₴» ends at y = 764 of 812, PRO's «Оплатити» at 720 —
both in the thumb zone; no horizontal overflow. The object tab keeps the PRO tab's height (the two panels
share one grid cell on purpose), so it shows a tall empty frame.

**Funnel from the database.** No prod DB access from here: the funnel is in the new admin block (below) and
as plain SQL the owner can run in Railway's Data tab (scratchpad `pro-funnel.sql`, same query as
`WarmMastersService.funnel`).

### Proposals (owner's OK first — none built)

- A. Ask for the email at the PRO tap, as PROFILE does, in every trigger (one door: `UpgradeIntentModal`
  opens the verify step itself); after verification the link brings him back to the sheet.
- B. The PRO sheet names what he came for: a per-trigger first line («Розпізнавання ескізу, чеки й
  прибуток — у PRO») + the price on the button («Оплатити 299 ₴»).
- C. ESTIMATE_LIMIT: «Тільки цей обʼєкт — 149 ₴» beside PRO (backend: `unlock` accepts a writable FREE object).
- D. Drop «Подали заявку» from the admin and the dead `interest` client call (endpoint kept or removed — owner).

## Part 2 — «Впирались у ліміт — напиши їм» (shipped in code)

- `GET /api/admin/metrics/warm-masters` (`/api/admin/**` = ROLE_ADMIN, as the rest of the admin) →
  `WarmMastersResponse { funnel, masters }`, `WarmMastersService`, two SQL queries, `role = USER` only.
- **Funnel per trigger, all time:** clicks, masters, of them email unverified today, opened an invoice, paid.
  A payment (`CHECKOUT` / `OBJECT`, auto-renewals out) is credited to the master's LAST click within the 2 hours
  before its invoice; a payment with no such click is «без кнопки» (`NONE`).
- **Who is warm:** a click on a limit button — `OBJECT_LIMIT`, `ESTIMATE_LIMIT`, `READ_ONLY_OBJECT`,
  `PHOTO_LIMIT`, `OFFLINE_LIMIT` — or any PRO button 3+ times. **Deviation from the prompt:** `PROFILE_OBJECT`
  is NOT a limit — the profile shows «Купити обʼєкт разово» to every FREE master; `READ_ONLY_OBJECT`,
  `PHOTO_LIMIT`, `OFFLINE_LIMIT` are limits the prompt did not list. One constant (`LIMIT_TRIGGERS`).
- **Columns:** name, email, `users.phone` (never `contact_phone`, owner + V226), plan, source, objects /
  estimates / signed (sample and ADDENDUM out), clicks at a limit of all clicks, per trigger, last seen,
  ever paid. Order: never paid first, then last seen, newest first. Max 500 rows. «Скопіювати список» = CSV
  to the clipboard. The name opens the existing user card.
- No PostHog / GTM — nothing new leaves the admin API.

## Tests

`WarmMastersIntegrationTest` (Testcontainers): who is warm and the order (a limit tap, 3 taps, not 2 taps,
not PROFILE_OBJECT, not an admin; never-paid-recent → never-paid-old → paid); the 2-hour credit (paid,
abandoned, too late, unverified); 401 anonymous / 403 USER / 200 ADMIN, and the bot's number never in the body.

## Gotchas

- A trigger is the client's free text (`/api/upgrade/click`): the SQL blanks a comma in it before packing,
  the admin escapes it.
- `/admin/` locally is a 404 — the page is `/admin/index.html`.

## Round 2 (owner, 2026-12-21): A–D built, the PRO blocks get their own panel (backend + PWA 1.115.0)

- **Admin:** «Інтерес до PRO» and «Впирались у ліміт — напиши їм» left the dashboard for their own menu item
  «💳 PRO і оплати» (loaded when opened). Button codes in words (`TRIGGER_LABEL`: «Ліміт обʼєктів…», «Заміри →
  Розпізнати ескіз (ШІ)»…); the column «Ліміт / усього» = taps on limit buttons of all his PRO taps. The dashboard's
  «За джерелом» lost «UTM-мітки» and «Звідки прийшли» — «Відвідування» shows both. **D:** «Подали заявку», the
  leads table and the user card's «Подав заявку на PRO» are gone; `upgradeApi.interest` deleted from the PWA. The
  endpoint and the old rows stay (nothing calls it).
- **«Відвідування»:** the day's tooltip lists where that day's visitors came from (`VisitStatsResponse.Day.sources`:
  UTM, else the site, else the page typed in; each visitor-day once by its first row; they add up to visitors),
  above the day's sign-ups.
- **A:** `UpgradeIntentModal` asks the server about the email when it opens (`useEmailGate`); unverified → «Спершу
  підтвердіть email» + «Надіслати лист» instead of the tariffs. The purchase is kept 3 days
  (`pendingPurchase.ts`: mode, trigger, object, path); `PendingPurchaseHost` (App) reopens the same sheet once the
  server says verified — on returning to the app; `VerifyEmailPage` sends a signed-in master back to the path.
  The profile no longer checks the email itself.
- **B:** `trigger` prop: the PRO tab opens with the line of the button he tapped (`purchase.why.<TRIGGER>`, uk + en;
  PROFILE has none); the pay button says the sum of the picked period («Оплатити 299 ₴ / 1494 ₴ / 2748 ₴»).
- **C:** at the estimate cap `ReadOnlyObjectBanner reason="estimates"` — «…Без обмежень — цей обʼєкт разово за
  149 ₴ або PRO», «Зняти ліміт →» opens the choice on «Один обʼєкт» for THIS object (a bought credit unlocks at
  once). Backend: `requireUnlockable` / `unlock` now refuse only what 149 ₴ would change nothing for — already paid,
  the sample, or a plan without per-object caps (PRO); a writable FREE object is accepted (was: view-only only).
- Tests: `ReadOnlyObjectsIntegrationTest` (estimate cap bought out, never twice, never on PRO),
  `SiteVisitIntegrationTest` (day sources add up), `pendingPurchase.test.tsx`, `UpgradeIntentModal.test.tsx`.
  375 / 1536 px: the letter step, the banner, the choice with the line and the price, the admin panel, the tooltip.
