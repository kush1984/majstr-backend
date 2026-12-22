# SEO package — analytics, home page, program page, trade pages (PWA 1.115.1)

- **Status:** ✅ part 1 shipped (items 1–4 + 4б of the owner's package, 2026-12-22). Articles (5) and the comparison
  page (6) wait for the owner's OK on the drafts; the regional-price pages (7б) and Google Play (9) are plans only —
  see open-questions.
- **Migrations:** none. Backend: one public read endpoint, `GET /api/public/trade-catalog/{trade}`.

## Goal (owner, 2026-12-22)

«Маємо бути перші в пошуку». Landing rule: every claim on a page is something the app visibly does today.

## 1. Analytics

**sign_up.** GA4 showed 24 `sign_up` in 28 days against 17 new accounts in the admin for 30 days. Checked in code:
the event is pushed from exactly three doors, each only after the server's answer — `useRegister` (POST
/register succeeded), `GoogleSignIn` (`newAccount === true` only) and, not yet switched on, the Telegram callback —
and each is latched once per account per device (`firstTime('sign_up.<userId>')`). Signing in on a second device,
opening the app, reading `/me` push nothing; Google returning an existing account (`newAccount` false) pushes nothing.
Tests: `productEvents.test.tsx` — «the same account on a second device → 0 events», the /register re-render, the
repeated Google answer, and a text check that no other file calls `signedUp`.

So the app is not the source of the extra 7. Still to check, in order: (a) the GTM container — a tag or trigger that
also fires a GA4 `sign_up` (on a URL / history change / form submit) would double-count; (b) the admin counts
`role = USER` only — the owner's and testers' ADMIN registrations are in GA4, not in the admin; (c) accounts deleted
since. (a) is done by Claude after the deploy, with GTM read access.

**Internal traffic.** `public/gtm-init.js` (before GTM loads): `/?internal=1` stores `majstr.internal=1`,
`/?internal=0` removes it; while set, a `{traffic_type: 'internal'}` push precedes `gtm.js`, so GA4's automatic
`page_view` carries it too, and `gtm.ts` adds it to every product event. Test runs `gtm-init.js` in a VM.

How the owner turns it on: open `https://majstr.pro/?internal=1` once on every phone and computer he uses (each
browser separately; an installed app shares the browser's storage). To undo: `https://majstr.pro/?internal=0`.
Clearing site data removes it as well.

GTM / GA4 setup (Claude, after the deploy):
1. GTM → Variables → New → Data Layer Variable, name `traffic_type`, key `traffic_type`.
2. The GA4 configuration (Google tag) → Configuration parameter `traffic_type` = `{{traffic_type}}`. Publish.
3. GA4 → Admin → Data filters → «Internal traffic» → check in Test mode for a day, then **Active**.

## 2. /privacy and /oferta out of the index

Both are routes of the app: the same `index.html`, the home page's title and `canonical = /`, so Google showed them
as a duplicate of the home page. `public/_headers` answers both with `X-Robots-Tag: noindex` (owner agreed).
Separate static pages would mean the legal text in two places; nobody searches for them. Neither is in the sitemap.
Test: `redirects.test.ts`.

## 3. Home page

- Title: «Програма для кошторису ремонту з телефона — кошторис онлайн | Majstr (Майстер Про)».
- Description (≤ 160): «Програма для кошторису ремонту: кошторис онлайн з телефона — роботи з цінами, підпис клієнта за
  посиланням, акт і оплата. 2 об'єкти безкоштовно.»
- H1 (hero B kept): «Кошторис онлайн для клієнта за 5 хвилин — просто на об'єкті»; the badge «Програма для кошторису
  ремонту — з телефона» (was «…на ремонт…»).
- og/twitter title and description, the SoftwareApplication JSON-LD description and llms.txt follow the wording.
  The FAQ and its FAQPage JSON-LD are unchanged (they change only together).
- Checked true today: FREE = 2 objects (`PlanConfig` `MAX_PROJECTS` 2 ↔ `planPrices.ts`); «оплата» = the client pays
  the master from his page (card / IBAN + QR / link, V217).
- Footer: a «Кошторис за ремеслом» column — the program page and every trade page.
- Test: `LandingPage.test.tsx` pins the three phrases, the H1 and the description length.

## 4. /programa-dlya-koshtorysu

Static page «Програма для кошторису ремонту — онлайн, з телефона»: the steps object → estimate → client in Viber →
signature → act with four REAL app screens (`public/landing/how-*`, `shot-share`, made by `scripts/landing-shots.ts`
from the running app), what is in the app, links to every trade page, both samples and all calculators, FAQ = JSON-LD,
CTA. Prices on it are `PLAN_PRICES` / `FREE_LIMITS` values.

## 4б. /koshtorys/<trade> — 11 pages

plytka, elektryka, santekhnika, malyarni-roboty, gipsokarton, pidlogy, demontazh, budivelni-roboty, dveri-vikna,
klimat, metalokonstruktsii. Title «Кошторис <…> робіт з телефона — Majstr».

- **Nothing listed is typed by hand.** `GET /api/public/trade-catalog/{trade}` (`PublicTradeCatalogService`, anonymous,
  `requireAnonymous` rate limit) answers the system library's WORK positions (category, name, unit — never a price)
  and the default bundles' work steps in `sort_order`. `npm run seo:trade-snapshot` writes `src/seo/trade-snapshot.json`
  (20 rows per trade, round-robin across categories, without the shared rows — debris, clean-up, a day/hour of work,
  «%» surcharges, «Обсяг замовлення…»; `pickPositions`), `npm run seo:trades` writes the pages
  (`src/seo/tradePageHtml.ts`); `tradePages.test.ts` fails when a stored page differs from what the generator writes,
  and `npm run seo:check` now also compares the snapshot with the live endpoint.
- The first snapshot was taken from a database built by the migrations alone (`majstr_fresh`, V1–V244), not the dev
  database — the dev library drifts. After the deploy, `SEO_API_BASE=https://<prod api> npm run seo:check` must pass.
- «Послідовність робіт» = one named default bundle per trade; doors/windows and climate ship none (V224), so their
  pages show none.
- Blocks: the works table, the sequence, the calculator link where one exists, «Як скласти кошторис», «Що отримує
  клієнт» (link, online signature, the act, the master's payment details), FAQ = JSON-LD, BreadcrumbList (Majstr ›
  Програма для кошторису › trade), CTA, chips to every other trade.
- Wiring: vite inputs (from `TRADE_PAGES`), the SW `NAVIGATION_DENYLIST` (`/programa-dlya-koshtorysu`, `/koshtorys/`),
  sitemap, llms.txt; no `_redirects` line is needed — Cloudflare Pages serves `koshtorys/plytka.html` at
  `/koshtorys/plytka` like the calculator pages.

## UI check

375 and 1536 px: home (top, footer), /koshtorys/plytka, /koshtorys/elektryka, /programa-dlya-koshtorysu. No
horizontal scroll. Fixed on the way: the category column read as a separate row on a phone (removed), the samples line
inside the orange CTA was unreadable (moved below), chips were link-blue.

## Follow-ups found on prod (2026-12-22, PWA 1.116.0)

- Counts read in Ukrainian: `worksCount` (`Intl.PluralRules('uk')`, the CLDR rules i18next uses) — «241 робота»,
  «182 роботи», «30 робіт»; tested on 1/2/5/11/21/22/182/241 and on every page's printed counts.
- The home page's STATIC copy in `index.html` (what a crawler and a no-JS client read before React mounts) still
  had the old badge and H1 — now «Кошторис онлайн для клієнта за 5 хвилин — просто на об'єкті», and it links
  `/programa-dlya-koshtorysu` and all eleven trade pages (the rendered landing already had them as plain `<a>` in
  the footer). `tradePages.test.ts` reads the static copy.
- /koshtorys/dveri-vikna and /koshtorys/klimat had no bundle and were thin (~400 words): a `TradePage.example`
  («Приклад: …», library names resolved by `seo:trade-snapshot`, which fails on a name the library lacks) and 2–3
  trade questions each (FAQ = JSON-LD) — now ~560 / ~610 words, like the rest.
- `redirects.test.ts` read `_headers` without folding CRLF — red on a Windows checkout only.

## Follow-ups №2 (2026-12-22, PWA 1.116.1)

- `/auth/` (the Telegram sign-in return) answered 200 with the landing's canonical: `Disallow: /auth/` in
  robots.txt and `X-Robots-Tag: noindex` for `/auth/*` in `_headers` (`redirects.test.ts`).
- Meta descriptions ≤ 155 characters on every public page, the key phrase first (calculators, samples, the program
  page, the trade pages — whose template also dropped «шаблони», untrue for doors/windows and climate);
  `tradePages.test.ts` holds all of them to the limit.

- PWA 1.116.2: permanent redirects for the addresses bots ask for — `/about` → `/`, `/sitemaps.xml` and
  `/sitemap.txt` → `/sitemap.xml` (`_redirects`, `redirects.test.ts`).

## Gotchas

- `scripts/*.ts` run under plain node: no `@/` alias in anything they import (`tradePageHtml.ts` imports
  `../features/plan/planPrices.ts`).
- The library has a long tail of odd rows; the selection filter is a rule in `isTradeWork`, not a hand list.
