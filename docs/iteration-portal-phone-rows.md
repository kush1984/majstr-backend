# Iteration — the client's page on a phone: two-storey lines; sign-in breaks reach Sentry (2026-12-25)

**Status:** DONE 2026-12-25. **Migration:** none. **PWA:** none (backend only).

## 1. The portal's lines on a phone (`static/portal/index.html`)

The owner: at 360–390 px the five columns (Назва · Од. · К-сть · Ціна · Сума) left the name ~90 px — a work name
wrapped to 3–5 lines, broken into syllables, on the page a signature hangs on (open-questions, 2026-12-17).

- **≤ 480 px a line is two storeys:** the name across the whole width; under it «21 м² × 950,00» on the left and
  the sum on the right. The estimate (`table.items`, rooms of a consolidated estimate included) and the act
  (`table.act-lines`, its «№» beside the name, its group headers full width). CSS grid on the row; the header row
  is hidden; the block sits LAST in the stylesheet so it wins over the column widths.
- Kept: sections and their fold (a collapsed section hides its lines and total — the grid would show them
  again), «Разом по розділу», the (i) comment beside the name, «Разом по приміщенню», the totals.
- **A «%» line** with a computed base (price 0) shows «15 %» alone: its price cell is empty on every width, so the
  phone prints no «× 0,00». A frozen base (consolidation) keeps «15 % × 90 317,53». The act renders the same rule,
  though `ActLineBinder` refuses «%» lines in an act today.
- **Quantities** — the estimate's and the act's — read as `WorkActPdfService.formatQuantity` prints them: a
  decimal comma, up to three places, a whole number without «,00» («0,125», «118,75», «7,5», «21»); their own
  `quantityFormat`, `percentFormat` stays at two places for the markup / discount percents.
- **A minus is «−»** (U+2212), never Intl's hyphen, on every sum: `money()` / `amount()` apply it, and every line,
  «Разом по розділу», «Разом по приміщенню», the totals and the act go through them — the discount's «−10 %» and
  «−9 031,75», a section a discount outweighs.
- The computer (> 480 px) and the PDF are untouched: a 1280 px screenshot of the estimate is pixel-identical
  before and after the two-storey change.
- Gotcha: a helper named `signed()` was shadowed by `const signed` in `renderAct` / `renderSection` and blanked
  the act page («Не вдалося завантажити»); it is `withMinus()`, and the guard test forbids the old name.

Tests: `PortalTwoStoreyRowsTest` (text guard: both tables marked, the grid areas, after the widths, the fold, the
empty «%» price and its `:not(:empty)` «× », the comma quantity and the true minus). Screenshots at 360 / 375 px —
estimate, estimate by rooms, act (before / after), and the «%» lines.

## 2. A break on OUR side of Google / Telegram sign-in reaches Sentry

After the gzipped-keys outage (2026-12-24) was a WARN only: `SignInFailures` reports through
`BackgroundErrors.capture("sign-in:<cause>")`, at most once an hour per cause, with our fixed text and the
underlying error's TYPE only (its message may carry what the provider sent) — never a token, a code, a name.

- Google: `google:keys` (keys unread), `google:unknown-key` (no key fits — a forger's made-up key id can cause
  one an hour too).
- Telegram: `telegram:keys`, `telegram:unknown-key`, `telegram:token-endpoint` (unreachable, timeout, 5xx),
  `telegram:token-answer` (no ID token / unparseable), `telegram:token-refused` (OAuth error other than
  `invalid_grant`, e.g. our secret). The token call now reads a 400 like a 200, so `invalid_grant` — HIS expired or
  used code — is told apart and never reported; a stale, forged or another request's token neither.

Tests: `SignInFailuresTest` (once an hour per cause, the message never travels), `TelegramOidcTest` (+2: his
refusals silent, each of ours reported), `GoogleIdTokensTest` (+1). Each report was switched off once and the
tests went red.

## CI note — a flaky guard found on this push (fixed 2026-12-25, with V254)

`ac95831`'s first CI run failed `PhotosLinkIntegrationTest.nothingPrivate_orphaned_orPhotoless_andNoMoney` at
`doesNotContain("483")` — the receipt's sum 483,50 must not reach the photos page. The JSON did not carry it: «483»
stood inside a random photo id, `bc097952-0dea-4375-9edd-f7850**483**6ad8` (test report artifact of run
51809884774, attempt 1); the re-run passed. The guard now walks the page's VALUES (`valueToTree`): no `amount` key,
no number equal to 483,50, no text holding «483.5» / «483,5» or «Ванна» — a UUID has no «.» or «,», so it cannot
match by chance.

