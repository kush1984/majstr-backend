# Public pages → sign-up (PWA 1.111.0, no migration)

- **Status:** ✅ code + tests; shipped together with «Що нового» ([iteration-whats-new.md](iteration-whats-new.md)).
- **Migration:** none. **New endpoint:** `POST /api/projects/from-calculator` (body = the existing
  `PublicMaterialCalcRequest`, so `request-dtos.json` is unchanged).

## Goal (owner, 2026-12-15)

Admin «Відвідування», 30 days, first visit → registrations: / 199→11 (median 12 s), /zrazok-akta 30→0 (CTA only
at the bottom, 9 % read to the end), /zrazok-koshtorysu 5→1, /kalkulyator-plytky 17→1, /kalkulyator-gipsokartonu
6→0 (median 5 min 23 s, 8 calculations). 66 % phones. Screens of the state before: `C:\Work\prompts\public-pages-2026-12-15\`.

## What shipped

### 1. Samples: PDF + offers under the intro
- Under each sample's intro (`.seo-cta-top`, `data-cta`): «⬇ Завантажити зразок (PDF)» (`download`, track `pdf`)
  and «Скласти свій онлайн →» (track `cta:top`). The act got its CTA right after the table (`act:after-table`).
- **The PDFs are the app's own generators, as static files** (owner: no public render endpoint — anonymous
  HeavyWork). `src/seo/sampleDocs.ts` is what the pages print (lines, totals, header facts) →
  `npm run samples:json` → `src/seo/sample-docs.json` → copied to the backend's
  `src/test/resources/sample-docs.json` → `SamplePdfsIntegrationTest -Dsamples.out=<pwa>/public/zrazok` renders
  both with `EstimatePdfService` / `WorkActPdfService` from in-memory entities (never saved), stamps every page
  «Зроблено в Majstr.pro — складіть свій за 5 хвилин» (a link to /register, `utm_source=sample_pdf`) and puts
  `sample-docs:<sha256 of the JSON, LF>` in the keywords. **Drift check** (`samplePdf.test.ts`): page data = JSON,
  JSON hash = each PDF's keywords, the pages' header facts = the JSON. Not in the sitemap.
- `build.gradle.kts` forwards `-Dsamples.out` to the test JVM (Gradle does not pass system properties down).

### 2. A sticky bottom button on every public page (phones ≤ 640 px)
- `src/seo/stickyCta.ts` (`stickyShown`): after the first scroll (64 px), hidden while any `[data-cta]` inline offer
  is on screen; padding only while shown (`.seo-with-sticky`), safe-area aware. All 7 static pages + the landing
  (`LandingStickyCta`, same rule). Text per page: «Скласти свій кошторис / акт», «Зробити кошторис для клієнта»
  (calculators — carries the calculation), «Скласти кошторис за цими площами», «Почати безкоштовно» (landing).
  Track `sticky` everywhere (the sample's old `sample:sticky` folded into it).
- `seo.css` now carries the app's touch block (`touch-action`, `-webkit-touch-callout`, `user-select` on tapped
  controls, back to `text` for fields) — `samplePdf.test.ts` reads it as text.

### 3. Calculators: the calculation is never lost
- «Зробити кошторис для клієнта» (track `calc:carry`) stores `{calculator, inputs, objectId}` in localStorage
  (`src/lib/calcCarry.ts`, 24 h, erased once used, survives the Google sign-in). Nothing reaches the server before
  sign-up.
- «Чим займаєтесь?» pre-ticks the calculator's trade (`carryTrade`; changeable). On the home screen
  (`CalcCarryHandler`): an account younger than 2 h gets the object at once; an older one is ASKED «Створити
  обʼєкт з цього розрахунку?». «Що нового» waits while a carry is pending.
- **Backend `CalculatorObjectService`** — no write path of its own: `PublicMaterialCalculatorService.plan` (the
  page's lines) → `ProjectService.create` (FREE slot, idempotent on X-Entity-Uuid) → `createForProject` → the
  catalog batch add (his rows by `CatalogFiling.key` + `rowFor`) → `saveParams` (thickness, perimeter) → the app's
  `calculate` → `toShoppingList`. A position his catalog lacks is never invented: «name — qty unit» goes into the
  object's description, with the page's own answers the app takes from his habits (diagonal, joint, box, own norm).
- **A test caught a drift on day one:** the screed's damper tape — the page names it by an m² line whose norm reads
  the perimeter; his catalog sells it by the м.п. Fix: a missing m² row falls back to the м.п. row with the
  perimeter as its quantity. `CalculatorObjectIntegrationTest` holds the shopping list = the page's materials for
  tile, drywall ceiling, gypsum plaster, cement screed with tape.
- «Надіслати розрахунок» (track `calc:share`): Web Share, else the link copied; the link is the same page with the
  form's own answers + `go=1` (`calcShare.ts` — numbers and enum words only, no personal data) and reopens on a
  fresh result.

### 4. In-app browsers
- `isInAppBrowser` (one place, tested) already hid the Google button; now `GoogleSignIn` says instead «…відкрийте
  її в Chrome або Safari… — або зареєструйтесь поштою нижче» (`auth.googleInAppHint`).

### 5. Visit labels
`pdf`, `cta:top`, `sticky`, `calc:share`, `calc:carry` (plus `act:after-table`). Attribution untouched (no change to
`captureFirstTouch` / UTM).

## Not changed / confirmed
- Static pages stay Ukrainian-only (owner); PWA texts through uk + en.
- The sample and the FREE cap work as always — a calculator object takes a slot.

## Tests
Backend: `CalculatorObjectIntegrationTest` (6), `SamplePdfsIntegrationTest`, `ProjectControllerTest` (+2).
PWA: `samplePdf.test.ts`, `stickyCta.test.ts`, `calcShare.test.ts`, `calcCarry.test.ts`, `CalcCarryHandler.test.tsx`,
GoogleSignIn in-app hint, onboarding pre-tick, updated sample/calc page tests.

## How to refresh the sample PDFs
1. Change `sampleEstimate.ts` / `sampleAct.ts` / `sampleDocs.ts` (and the HTML facts).
2. `npm run samples:json`; copy `src/seo/sample-docs.json` to `majstr-backend/src/test/resources/`.
3. `./gradlew test --tests '*SamplePdfsIntegrationTest' -Dsamples.out=C:/Work/majstr-pwa/public/zrazok`.
4. `npx vitest run src/seo/samplePdf.test.ts` — green means page, JSON and PDFs agree.
