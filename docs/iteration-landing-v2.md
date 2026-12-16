# The new landing (LANDING_V2) + the admin's two review averages (PWA 1.112.0, no migration)

- **Status:** ✅ code + tests, not pushed (owner's OK pending; screens at 375 px sent first).
- **Migration:** none. **New endpoint:** `GET /api/public/app-reviews/summary` → `{count, average}` over every
  PUBLISHED rating (average one decimal, null at zero; 5-minute public cache like the list).

## Baseline before the change (admin «Відвідування», 30 days, owner 2026-12-16)

`/` — median 12 s on the page, 34 % scroll past half, `hero:register` 19 of 199 first visits, 11 registrations
of 199. Read the same report a month after the release before the next landing round.

## Goal (owner, 2026-12-16)

One step: a landing that says what the app does in the master's words, in the order he decides — first screen →
how it works (each step a real screen) → reviews → what else → for whom → prices → FAQ → last offer. Every claim
checked against the app BEFORE the change (the rule «landing copy is a promise»); what did not hold was shown to
the owner first.

## What the check found (owner's answers, 2026-12-16)

1. «Підписаний кошторис ніхто не змінить» was false («Перевідкрити для змін» exists) → «…не зміниться без нового
   підпису клієнта» (landing, llms.txt, index.html's static copy).
2. PRO «розпізнавання фото, імпорт кошторисів» — estimate import and receipt reading are FREE while
   `TEMP_FREE_GETS_ESTIMATE_IMPORT` / `…_RECEIPT_IMPORT` are on → PRO card: «Без ліміту об'єктів і кошторисів,
   розпізнавання ескізу кімнати з фото, логотип у PDF, 50 фото на об'єкт». The extras follow the flags
   (`proExtras`): a flag switched off adds its line («Також: …») by itself.
3. FAQ A1 («місячна або річна», «імпорт кошторисів») rewritten — FAQ and JSON-LD word for word.
4. Both longer periods shown small under 299 ₴/міс (half a year 1494 ₴, a year 2748 ₴); the first screen keeps
   only «PRO — 299 ₴/міс.».
5. Prices and limits in `src/features/plan/planPrices.ts` — a mirrored pair with `application.yml` and `PlanConfig`
   (CLAUDE.md, both repos). The landing still makes no call before it paints.
6. «Порівняти» opens a search on other sites — the landing names no site (owner: not to send people to
   competitors from the first page).
7. Payment from the page: «на твою картку чи IBAN через QR — гроші йдуть тобі напряму».
8. The landing's average could not come from the list (≤ 12 cards) → the summary endpoint.
9. Admin «Відгуки»: the one average was over EVERY row (new, hidden, unconsented) → two figures, «Середня всіх
   відгуків» and «На сайті (опубліковані)»; the hint no longer promises trades and account figures.
10. Accent «за 5 хвилин»: amber is 2.3:1 on paper, amber-deep 2.96 → `--l-amber-ink` #c25e00, 3.8:1.

## What shipped

- `LANDING_V2` (featureFlags.ts, on). `LandingPage.tsx` = the switch + the old landing (`LandingV1`, one month,
  open-questions); `LandingV2.tsx` = the new sections; `parts.tsx` = what both share (nav with its links as a prop,
  footer, FAQ, «Для кого», the video loop, reviews, icons).
- `<title>`, meta, OG, SoftwareApplication/Organization JSON-LD untouched. index.html's static first-paint copy
  (crawlers, no-JS) follows the new page.
- Click labels kept (hero:register, hero:sample, nav:*, faq:N, final:register); new: `pricing:free|object|pro`,
  `more:1..6`, `reviews:more`, `how:register`.
- Reviews: the existing block moved and extended — summary line, words first, three cards + «Ще відгуки», nothing
  at zero.
- «Як це працює»: four real screens of one demo object (390 × 844 @2×, WebP ≤ 75 KB + JPEG ≤ 101 KB, lazy, alt via
  i18n). `npm run landing:shots -- --how` replays `scripts/landing-fixtures/how.json`; the fixtures are recorded once
  from a LOCAL backend (`scripts/landing-demo-seed.mjs` → `-- --record`). Step 2 shows the estimate as a draft,
  step 3 the client's page before the signature (both transformed at replay, not in the data).
- The sticky phone button from iteration-public-pages, not duplicated.
- llms.txt: signed-estimate wording, sketch recognition PRO, PRO prices incl. both periods.

## Not changed / confirmed

- «Для кого» as it was. The hero photo and its hand-drawn «Кошторис за 5 хвилин» as they were (the H1 now says
  the same — the owner may want the drawn line gone).
- No video added (later, when recorded).

## Tests

PWA: `LandingPage.test.tsx` (order and nav, prices only from planPrices.ts incl. index.html/llms.txt figures,
click labels, `proExtras` per flag, reviews summary/order/«Ще відгуки», nothing at zero, the old landing still
renders, FAQ = JSON-LD). Backend: `AppReviewIntegrationTest.theSummaryCountsOnlyPublishedRatings`.
