# Iteration: every screen its own chunk (PWA-only)

**Status:** done 2026-12-13 — PWA 1.108.1 (`69858ae`). No backend change, no migration.

## Goal

The PWA's `main` chunk had reached 2.19 MB (662 KB gzip) — past Workbox's 2 MiB precache default, which
failed the 1.98.0 deploy and forced the cap to 4 MiB. A guest on the landing downloaded every screen.

## What shipped

- `src/routes/lazyPage.ts`: every screen except `LandingPage` is `React.lazy`. `main` → 1.25 MB
  (391 KB gzip); 30 screens, each its own chunk.
- ONE `<Suspense>` above `RouterProvider` (`App.tsx`). React Router 7 navigates in a transition, so the
  boundary already on screen keeps the current screen until the next chunk arrives; the spinner shows only on
  a cold start. Per-route boundaries (the parked October draft) would flash a full-page spinner over the
  tab shell on every switch.
- `src/lib/chunkReload.ts`: a chunk the new deploy no longer serves (Cloudflare 404s a missing `/assets/`
  file) reloads the page once — 30 s cooldown, never offline. Called from `lazyPage` only: a global
  `vite:preloadError` listener would also fire for pdf-lib, 7z, pdfjs and PostHog imported mid-work, and a
  reload there drops unsaved input. Offline or a second failure → the app's own error screen.
- Offline: the service worker precaches every chunk (`**/*.js`), so a never-opened screen opens offline.
  `e2e-offline/lazy-chunks.spec.ts`, in the CI gate (`test:e2e:offline:shell`), checks the cache holds every
  built script, opens `/privacy` offline for the first time, and proves exactly one reload on a 404'd chunk.

## The flaky test

`src/features/analytics/productEvents.test.tsx` › purchase used `useFakeTimers({ shouldAdvanceTime: true })`,
so the return page's 2 s re-read passed in REAL time — 2–3 s alone, past vitest's 5 s timeout in a loaded
full run. It now jumps the re-read with `vi.advanceTimersByTimeAsync(2000)`; the file runs in ~0.3 s.

## Left

The rest of `main`: react/react-dom/react-query/i18n/Sentry/PostHog, the landing and the app-level hosts
(`SenderSheetHost`, `TrialOfferHost`, `TelegramOfferHost`) — vendor `manualChunks` or lazy hosts would cut it
further. A client-side navigation keeps the previous page's scroll (no scroll reset in the app) — not new.
