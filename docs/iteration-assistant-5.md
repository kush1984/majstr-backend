# «Помічник», етап 5 — PRO+ як заглушка «Готуємо» (PWA 1.117.0)

- **Status:** ✅ code + tests + UI check, NOT committed (owner's OK pending, the stage stops here).
- **Migration:** none. No new `Plan` value, no payment.

## Goal (owner, 2026-12-22)

Show what PRO+ will be and count who wants it — nothing to buy, no price. «Хочу першим спробувати» = the existing
upgrade click (trigger `PRO_PLUS`), then an optional «Що б ти хотів у PRO+?» (`/api/upgrade/interest`).
«Нічого не списуємо. Напишемо, коли відкриємо.» PRO+ is named nowhere outside the app until it exists (the landing,
llms.txt, index.html, JSON-LD — «копія — це обіцянка»).

## What it does

- **«Новий об'єкт»:** under «Розкажи — я заповню» two tiles — «✍️ Написати» and «📐 Є проєкт PRO+» (as in the macro);
  the tile opens the sheet.
- **The tariffs** (`UpgradeIntentModal`, the PRO tab): a dashed «PRO+ · Готуємо» card under the periods; it opens the
  same sheet. While the sheet is open the tariffs sheet is hidden, not stacked (two sheets shared one «назад» —
  Escape closed the one underneath); closing PRO+ returns to the tariffs.
- **`ProPlusSheet`:** «PRO+ — готуємо», four points (дизайн-проєкт → кошториси, план робіт до здачі, сильніший ШІ,
  розбір після об'єкта), «Хочу першим спробувати» → `upgradeApi.click('PRO_PLUS')` → «Записали!» + an optional
  textarea → `upgradeApi.interest(text, 'PRO_PLUS')` only when he wrote something.
- **Backend:** `UpgradeInterestRequest.trigger` (optional, ≤ 40; null = the PRO form as before) is stored as the
  INTEREST event's `trigger_source`; `UpgradeLead.trigger`.
- **Admin «Інтерес до PRO»:** «PRO+ — хочуть першими · натискань N, написали M» with each master and his words;
  the triggers table names `PRO_PLUS`, `SECOND_EYE` and `SKETCH_ESTIMATE` (each its own row, as every trigger).

## Not in 5

- No price, no plan, no payment, no PRO+ copy outside the app (checked: nothing added to the landing, llms.txt,
  index.html or JSON-LD).
- What PRO+ will hold — open-questions («Помічник» item: design-project reading, a work plan, an after-object review,
  its price after a month of `ai_call`).

## Tests

Backend: `UpgradeEventServiceTest` (+1: the PRO+ door keeps its trigger, the plain form has none),
`UpgradeControllerTest` (the trigger passed through), the contract snapshot. PWA: `ProPlusSheet.test.tsx` (2: what is
coming with no price, the PRO_PLUS click; the wish with its trigger, no wish → nothing sent).

## UI check

375 px and 1536 px: «Новий об'єкт» with the two tiles, the sheet, «Записали!» with the field, the tariffs with the PRO+
card, PRO+ over the tariffs and back. Fixed because of it: Escape closed the tariffs under the PRO+ sheet.
