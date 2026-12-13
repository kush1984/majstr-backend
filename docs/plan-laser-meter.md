# Plan: a Bluetooth laser meter types into the app (Bosch first)

**Status:** IN PROGRESS, 2026-12-13 — the test page is live (PWA 1.108.2); the rest waits for the
devices from Bosch (a few days).

## Decision the plan rests on

- **One integration per MAKER, not per model.** Each maker speaks its own Bluetooth protocol (its own service
  ids, commands, frame layout). Bosch's connected GLM line (GLM 50 C, 100 C, 120 C, 50-27 CG, …) is expected to
  share one protocol with per-model quirks (how a measurement is triggered, whether the meter pushes it). So:
  one `bosch` adapter with a per-model table where needed. A later Leica / Stabila / Hilti is a new adapter
  behind the same interface; nothing above it changes.
- **Android + Chrome, inside the PWA, via Web Bluetooth.** No native app. iPhone browsers expose no Web
  Bluetooth; the owner (2026-12-13): «айфонів трошки є, але то не основна маса — не зациклюємось, просто
  робимо». iPhone is out of scope; the query below stays for when it comes up again.
- **No backend change in step 1.** A reading becomes the same number the keypad types. Photo markup already
  stores `source: 'laser'` per length (`markupModel.ts`, owner 2026-12-07); measurements store the number only.

## The iOS share — for later

Our own database is more complete than PostHog (PostHog captures only masters who accepted the privacy
consent). `users.last_os` / `last_device_type` (V44) are stamped from the User-Agent on authenticated requests:

```sql
SELECT last_os, last_device_type, count(*) AS masters
FROM users
WHERE role = 'USER' AND last_active_at > now() - interval '30 days'
GROUP BY 1, 2
ORDER BY 3 DESC;
```

PostHog cross-check: Product analytics → new Trend → event `$pageview`, «Unique users», breakdown `$os`,
last 30 days.

## Shape in the PWA

All of it under `src/lib/laser/` plus small UI hooks; the connection lives OUTSIDE React (like the outbox) so
it survives moving between screens.

1. **`LaserMeter` interface** — `connect()`, `disconnect()`, `status` (`idle | connecting | connected | lost`),
   `onReading((mm: number) => void)`. Readings are always millimetres; the receiving field converts.
2. **`bosch.ts` adapter** — `navigator.bluetooth.requestDevice({ filters: [{ namePrefix: … }],
   optionalServices: [BOSCH_SERVICE] })`, subscribe to the measurement characteristic, parse frames into mm.
   The service/characteristic ids and the frame layout come from Bosch's documentation if they give it, or
   from the test page below — NOT from memory or forum posts. The parser is a pure function with unit tests on
   frames recorded from each real model.
3. **One connection for the app** — «Підключити рулетку» in «Профіль» (the browser's device picker needs a tap);
   a small status chip while connected. Reconnect after the page reloads without the picker if Chrome allows
   (`navigator.bluetooth.getDevices()` — verify on the device), else one tap again.
4. **Where a reading lands — the field that is waiting.** A length field that has focus registers itself as
   the target; a reading fills it (mm → the field's unit) exactly as typing would, and moves on nothing else.
   No target → a short toast «3,42 м — відкрийте поле, куди записати», nothing written.
   - **Photo markup:** the open dimension / route panel, through `setDim` / `setRoute` with `source: 'laser'` —
     already designed for this.
   - **Measurements («Обміри»):** the width / length / height inputs of `MeasurementItemForm`.
   - Electrical measurements stay parked (see memory note on V153) — not in step 1.
5. **No Web Bluetooth (iPhone, Firefox, desktop Safari):** the button is not shown; a one-line note in
   «Профіль» says the meter works in Chrome on Android for now.
6. **Analytics:** a PostHog `laser_connected` / `laser_reading` count (model name only, no values, no ids),
   same no-PII rule as the rest.

## Test page — first hour with a device

**Built:** `public/laser-test.html` + `laser-test.js` at majstr.pro/laser-test (a file outside the router and
`_redirects`; `src/sw.ts` denylists it; `noindex`; not linked). «Підключити рулетку» with an editable list of
service UUIDs (the browser reads only the named ones; the first is an UNVERIFIED Bosch GLM candidate from
community write-ups) → the device's services and characteristics, reads of readable ones, every notification
as hex + ASCII + each little-endian float32 that reads as 5 cm – 250 m, a hex command box for writable ones,
«Позначити в лозі» for what was just measured, and «Копіювати лог». Measure known distances (1,000 m, 2,500 m, the max) on each model and keep the logs
in `C:\Work\prompts\laser\` — they become the parser's test fixtures. Not linked from the app.

## Steps

0. Send Bosch the questions below.
1. ✅ Test page. With the devices: record frames from every model Bosch sends.
2. Adapter + parser with recorded-frame tests; the connection and «Профіль» button.
3. Readings into measurements.
4. Readings into photo markup (`source: 'laser'`).

## Questions for Bosch

1. Official protocol documentation / SDK for the connected GLM line, and whether it differs per model.
2. Which models they are sending, and which sell most to Ukrainian contractors.
3. Are web apps (Web Bluetooth in Chrome) allowed to connect, or native apps only?
4. May we say «працює з Bosch» in the app and in marketing? (Catalog positions stay brand-free regardless.)

## Risks

- **iPhone** — no Web Bluetooth; out of scope by the owner's call.
- **Firmware changes** the frame layout — the official spec and the per-model tests are the guard.
- **Chrome reconnect** after a reload may need a tap every time — acceptable for step 1.
- **Units** — the meter can be set to feet/inches; the parser must read the unit from the frame or refuse it.

## Log

- 2026-12-13 — test page pushed with PWA 1.108.2.
