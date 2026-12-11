# Sentry triage 2026-12-11, and «Скасувати» that left the screen

- **Status:** ✅ built, gates green locally; not pushed yet.
- **Migrations:** none. **PWA:** 1.104.1 (patch).
- **Source:** a Sentry triage report the owner pasted (2026-12-11) + the open question
  «Скасувати» in a leave-guard dialog still leaves the screen (2026-12-04).

## 1. A БТІ passport read failed with a 500 (JAVA-SPRING-BOOT-17, prod, 2026-12-08)

`SketchImportService.floorArea` mapped «Підлога» to its `result` and called `findFirst()`; a floor that
could not be built (both widths unread) has a NULL result, and `findFirst` throws on a null element. The
report guessed «a room with no printed area» — the opposite: only a room WITH a printed area gets there.
Now the null is filtered out and `areaCheck` answers «у техпаспорті N м² — розміри прочитано не всі,
звірте», the room `low`, as it was always meant to. Test:
`aPrintedAreaOverAFloorThatCouldNotBeBuilt_asksForATape_insteadOfFailingTheRead` (NPE on the old code).

## 2. Deleting an act with a receipt (JAVA-SPRING-BOOT-14, dev) — already fixed

The dev event (2026-12-08 09:38 Kyiv) predates `37a3440` (11:04), which fixed it with its own test in
`ReceiptLinkIntegrationTest`. A fresh integration test passed on master and was dropped as a duplicate.
CI on master is green since 2026-12-09 — the build failure the report saw on `37a3440` is history.

## 3. A dropped upload reached Sentry as a 400 warning (JAVA-SPRING-BOOT-16, prod)

`MultipartException → ClientAbortException → SocketTimeoutException` on `receipt-items/parse`: the phone
went away mid-body. `handleMalformedRequest` answered it as a client mistake (Sentry WARNING for a
signed-in user). It now runs `isClientDisconnect` first and stays quiet, like `handleAny`. The report's
«compress the photo on the client» was already done (`ReceiptImportSheet` → `lib/image.ts`).

## 4. «Скасувати» in the leave-guard dialog left the screen (PWA)

react-router blocks a Back by `history.go(+1)` and sets the blocker to `blocked` in the same tick; the
`go` lands LATER. The dialog's `Modal` pushed its own history entry before that — while the browser still
stood on the previous screen — which wrote over the editor's entry: «Скасувати» (`go(-1)`) then left,
and Chromium even showed the editor under the previous screen's address. `Modal`/`ConfirmDialog` take
`history={false}`, and the question a blocked Back raises uses it (act editor always; markup editor while
`blocker.state === 'blocked'` — its ✕ path keeps the entry). Verified in Chromium at 375 px on a
throwaway harness: three Back → «Скасувати» rounds stay on the editor, «Вийти» is one step back.
`useLeaveGuard.test.tsx` pins the mechanism (jsdom lands the traversal too early to show the race).

## Not changed

- Cloudflare Web Analytics vs the landing CSP (JAVASCRIPT-REACT-B/F): the owner's switch in Cloudflare.
- Portal «Script error» (JAVASCRIPT-REACT-G): not investigated; look again once the beacon is off.
- PATCH `/api/projects/{id}` (JAVA-SPRING-BOOT-Y, dev): no current PWA code sends it; 405 is right.
- Resend domain on dev (JAVA-SPRING-BOOT-Q/10): configuration.
