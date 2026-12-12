# Iteration: product events for Google Tag Manager

**Status:** done 2026-12-13 — PWA 1.108.0. No migration.

## Goal

GA4 and Google Ads read product events from the GTM container (GTM-WHB7792G, loaded by
`public/gtm-init.js` on majstr.pro only). Before this, GTM guessed «registration» from the `/welcome` page
view — wrong twice: `/welcome` is shown to any master without a trade on every visit, and it fired twice per
load. Now the app pushes real events, and only after the SERVER confirmed the action.

## The contract with GTM (names fixed in the GTM workspace — do not rename)

`window.dataLayer.push({ event, ...params })`; GTM reads `value`, `currency`, `transaction_id` as Data Layer
Variables, anything else is ignored.

| Event | Params | Fires | Guard |
|---|---|---|---|
| `sign_up` | `method: 'email' \| 'google'` | email: `useRegister` onSuccess, after `startSession`; Google: `GoogleSignIn` only when `AuthResponse.newAccount === true` | per-account latch on the device |
| `first_estimate` | — | `useCreateEstimate` (online: `onOnlineSuccess`; offline: `optimistic`, the moment he acts) and `useApplyTemplate` (online and offline compose) | `PlanLimits.estimatesCreated` read 0 (cache bumped at once) + per-account latch; the outbox replay pushes nothing |
| `estimate_sent` | — | `SharePortalSheet` — exactly where PostHog's `estimate_shared` fires (link / share / email) | none: every send counts |
| `purchase` | `value` (UAH, the server's amount), `currency: 'UAH'`, `transaction_id` (the server's payment id) | `BillingReturnPage`: reads `GET /api/billing/payments/{p}` every 2 s (≤ 15) until `paid` | per-payment-id latch: a reload or a second return pushes nothing |

`src/lib/gtm.ts` is HOW (`pushEvent`, no-op without `window.dataLayer`, never throws; `firstTime` latch =
localStorage + an in-memory set); `src/features/analytics/productEvents.ts` is WHEN.

## The no-PII rule

Same boundary as PostHog (CLAUDE.md): no email, name, phone, user id, object/estimate name or id, no price
but a purchase's own amount. The latch keys hold the account id in the DEVICE's localStorage only; it never
reaches the dataLayer. `/privacy` names Google Analytics + Google Ads and the four events.

## Backend

- `AuthResponse.newAccount` (nullable `Boolean`): set by `AuthService.signInWithGoogle` only — true from
  `createGoogleAccount`, false for an existing or linked account; null on register/login/refresh. A RESPONSE
  field, so the request contract snapshot is unchanged.
- `PlanLimitsResponse.estimatesCreated` = `ProjectRepository.sumEstimatesCreated` — Σ `estimates_created`
  over his objects, the training sample out. Deleting an object takes its count with it, so a master who
  deleted every object reads 0 again; accepted for an analytics event (owner, 2026-12-13) — no migration, no
  lifetime column. Counts nothing for a limit.
- Return URL carries `p=<payment id>` (`BillingService.withPayment`) for the PRO checkout and the one-off
  object (dev simulation too). `GET /api/billing/payments/{id}` → `PaymentStatusResponse` (`id`, `status`,
  `paid` = SUCCESS, `amount` in UAH — the row stores hryvnias, not kopecks — `currency`, `kind` PRO/OBJECT);
  another master's id is 404. The route is in `IdorMatrixIntegrationTest` (the `/api/billing/**` exclusion
  now stops short of `/api/billing/payments/`).

## gtm-init.js

The stray GA4 `gtag('js', new Date())` is replaced by the standard container bootstrap
`dataLayer.push({ 'gtm.start': Date.now(), event: 'gtm.js' })`; the production-only host check stays; still no
inline script (the CSP hash test).

## Not covered / by design

- **Auto-renewals** charge with no return page, so they push no `purchase` — a renewal is not an ad
  conversion. A server-side conversion import is an open question.
- `first_estimate` without loaded limits (cold offline start) is not known, so nothing is pushed.
- Duplicate / consolidate / import create estimates too, but never a first one (they need one already).
- Found on the way, left as is (the task said not to touch PostHog calls): PostHog's `estimate_created` for
  a plain create sits in `optimistic`, so it fires only OFFLINE — an online plain create is not counted there.

## Tests

PWA `src/features/analytics/productEvents.test.tsx` (pushEvent shape/no-op/never throws; email sign_up once,
nothing personal; first_estimate online first-not-second, offline once with the replay silent; purchase once
per id from the server, none on reload), `GoogleSignIn.test.tsx` (new vs existing), `SharePortalSheet.test.tsx`
(estimate_sent). Backend: `GoogleSignInIntegrationTest` (newAccount true/false), `BillingServiceTest`
(return URL `p=`, `paymentOf` own/pending/foreign), `LimitServiceTest`, `SampleProjectIntegrationTest`
(the sample out of the sum), `OneOffObjectCheckoutIntegrationTest`, `IdorMatrixIntegrationTest`.

## After deploy

Publish the GTM workspace (Submit) — the trigger and tag for these four events wait there.
