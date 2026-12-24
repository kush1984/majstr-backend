# Deep review, block B — fixes for what is already in production

**Status:** done, not committed (2026-12-23). **Migrations:** none — on purpose: V247–V251 are taken by the
uncommitted «Помічник» work, and a V252 shipped first would leave them out of order on production.
**PWA:** 1.116.6 (`technical: true`).

Built in a clean worktree at `origin/master` (`majstr-backend-prodfix`, `majstr-pwa-prodfix`), apart from the
«Помічник» changes, so it can ship on its own.

## B1 — an unproven mailbox no longer keeps someone else's Telegram

`AuthService.link` (Google on an unverified account) and `PasswordResetService.reset` on an unverified account
dropped the password and the sessions, but kept `users.telegram_id` / `telegram_username` and the bot's
`telegram_links` row — and `TelegramLoginService.signIn` finds an account by either. Now both go
(`AuthService.dropUnprovenTelegram`). A successful reset proves the mailbox: `emailVerified = true`.
A verified account's own Telegram is untouched.

Tests: `TelegramLoginIntegrationTest.aPasswordResetOfAnUnverifiedAccount_dropsTheTelegramSomeoneElseAttached_…`
(the squatter's Telegram signs into nothing afterwards), `…aPasswordResetOfAVerifiedAccount_keepsHisOwnTelegram`,
`GoogleSignInIntegrationTest.anUnverifiedAccountWithTheSameEmail_losesTheTelegramSomeoneElseAttachedToo`.

## B2 — unlinked Telegram stays unlinked

`unlink` cleared `telegram_id` only; the bot's chat id IS the Telegram id, so `signIn` found the account again via
`telegram_links`. Chosen without a schema change (owner confirmed 2026-12-23): **unlinking Telegram unlinks the bot too** (the other option, a
«no sign-in through the bot» flag, needs a column). The profile's warning now says so (uk + en), and the bot row
refreshes. `signIn` uses the bot chat only for an account with no `telegram_id` — it never overwrites another one.

Tests: `TelegramLoginIntegrationTest.unlinkedTelegram_doesNotSignInThroughTheBotChatEither`,
`…theBotChat_neverOverwritesAnotherTelegramHeSignsInWith`.

## B3 — a profile save no longer writes an old plan back over a payment

`User` is `@DynamicUpdate`: an UPDATE writes only the columns the transaction changed. `BillingService.onSuccess`
and the referral bonus take the user with `findByIdForUpdate`. The nightly downgrade reads expired ids only
(`findExpiredSubscriptionIds` — an entity loaded there would be the stale copy the lock hands back), then locks each
row and checks again (`stillExpired`).

Tests: `UserConcurrentWritesIntegrationTest` — a profile save loaded before the payment (plan, expiry, credits kept);
the nightly downgrade while a payment holds the row (PRO kept). Both red before the fix. `BillingServiceTest` stubs
moved from `findById` to `findByIdForUpdate` in the webhook tests (the call changed, not what is asserted).

## B4 — «Я оплатив» sent twice is one notice

`PaymentNoticeRequest.id` (optional): the portal makes it once per dialog and sends it again on a retry; it becomes
the notice's own id, so a repeat answers with the first notice — nothing stored, read by AI or recorded twice (a race
of two copies lands on the primary key and answers with the other). The same receipt file in a NEW notice (SHA-256
against this object's earlier notice files of the same size, read from storage — no hash column needed) is not read
by AI and waits `PENDING` with «Цю квитанцію вже надсилали з порталу раніше — перевірте, чи оплата не записана двічі.»

Tests: `ClientPaymentHttpIntegrationTest.theSameSubmissionTwice_isOneNoticeAndOnePayment_andTheReceiptIsReadOnce`,
`…theSameReceiptFileInANewNotice_waitsForTheMaster_nothingRecordedTwice`, `…thePortalSendsOneIdPerSubmission_…`
(reads `static/portal/index.html`).

## B5 — `/api/transfer/commit` is replayed

Added to `IdempotentWriteFilter.PATHS`. The paths are now a contract: `IdempotentPathsContractTest` freezes them into
`contract/idempotent-paths.json` (`-Dcontract.update=true`), copied to `majstr-pwa/src/api/contract/`, where
`sendOncePaths.test.ts` holds every `sendOnce` call's POST path to it (it caught exactly `transfer/commit`).

## B6 — CSP: switched on in its own PWA release (decided 2026-12-23)

Sentry's CSP reports (30 days) are not clean, and not only the Cloudflare beacon (300 reports): the Google tags
GTM loads on majstr.pro are refused too — `connect` www.google.com (166), analytics.google.com (86),
ad.doubleclick.net, stats.g.doubleclick.net; `script` googleads.g.doubleclick.net (71); `img` www.google.com and
the per-country Google domains (.com.ua, .de, .pl, …). The owner's ruling: enforce before 31.12 in a separate PWA release after this one; the Cloudflare beacon stays
and is allowed (`script-src https://static.cloudflareinsights.com`, `connect-src https://cloudflareinsights.com`);
the Google origins are in the policy since 12.12, plus `img-src https://stats.g.doubleclick.net`; images from
www.google.<country> stay blocked on purpose. Before that release: `e2e-offline/csp.spec.ts` and by hand — Google
sign-in, Telegram sign-in, a payment, GTM.

**Shipped:** PWA 1.116.7 (2026-12-23) enforces it. PWA 1.116.8 (2026-12-24) lets the Meta Pixel through (GTM tag for
the Instagram / Facebook ads: `connect.facebook.net`, `www.facebook.com`; clientParamBuilder from jsdelivr / unpkg
blocked on purpose) and names Meta in the privacy policy, section 5.

## B7 — PDFs that inflate past the heap: measured before anything parses them

The first version of `PdfBombTest` used 1.1 GB of whitespace, which PDFBox skips — it passed, and the conclusion
«no limit needed» was **wrong**. The owner reproduced two that kill `PDFTextStripper.getText` at `-Xmx768m` on
pdfbox 3.0.3: (а) 70 KB = 20 MB of `(62 letters)Tj 0 -1 Td` (millions of glyphs, each a kept `TextPosition`);
(б) 597 KB = one 600 MB string (built whole by the content parser before any glyph). With (а), (б) and (б) inside a
Form XObject, 11 of 20 bomb × entry runs died before the fix.

**A client's receipt is never opened by us** (the owner's ruling after a second review): `PaymentReceiptReader`
sends a receipt PDF to the model whole, as a document (as it already did for scans) — no PDFBox, no text layer; a
PDF over 3 MB is not read at all (`TooLarge`) and the notice waits `PENDING`. The client is not signed in, and
the second review found more bombs no measuring catches (below). Checked on a real payment receipt (a payment
centre's PDF): amount (the transfer, not the total with the fee), currency, recipient IBAN, status and date all read
right — the check got as far as «older than a week».

**The master's imports** (`DocumentReader`, `ProjectImportService.pdfText` / `pageGuard`, `SheetTiler`) open
through `pdf/SafePdf`:

1. **Before parsing**, the inflated size of everything each page draws — content streams, every Form XObject it can
   reach (nested, each once), annotation appearances — is counted, streaming, and given up at the limit. PDFBox's
   own `createInputStream()` / `createView()` decode a stream WHOLE into a heap buffer (found by the whitespace bomb
   dying in the first try of the counter), so the counter runs each filter itself into a counting sink; a stage
   between two filters is held only up to the page limit.
2. **During text extraction** a glyph limit (`processTextPosition`).

Limits (inflated bytes): imported document 16 MB a page / 64 MB a file, 200 000 glyphs; album sheets 64 MB / 256 MB,
200 000 glyphs. Calibrated on 47 real design-album sheets on hand («Креслення друк», a 10-page landscape album, two
others): the heaviest page inflates to ≤ 4 MB. Over a limit: `error.import.pdf-too-heavy` («Цей PDF надто важкий для
обробки — збережіть його ще раз («Друк» → PDF) або розділіть на частини»), never sent to a model; `SheetTiler` gives
no fragments (its caller's `pageGuard` refused such a file already).

**Known remainder** (open-questions; these doors need a signed-in master): a gigabyte in a font program
(`FontFile2`), in a `ToUnicode` map, or in an object stream (`ObjStm` — inflated by `Loader.loadPDF` itself, before
any measuring) still takes the heap; so may a huge image inside a page.

Tests: `PdfBombTest` (4 bombs × 4 import entries in a child JVM at `-Xmx768m`, plus the control that inflates the
whitespace whole and dies), `DocumentReaderTest.anInflatingPdf_isRefused_notSentAsADocument`,
`PaymentReceiptReaderTest.aReceiptPdf_goesToTheModelUnopened` (every bomb reaches the model as the very bytes sent),
`…theReaderNeverTouchesPdfBox`, `…aReceiptPdfOverThreeMegabytes_isNotRead_norSentToTheModel`.

## Also in this change

- `BillingExpiryService.downgradeExpired`: each master in a transaction of his own — one transaction holding every
  expired master's row could deadlock with a payment that locks a payer and his referrer, and one failure rolled the
  whole night back.
