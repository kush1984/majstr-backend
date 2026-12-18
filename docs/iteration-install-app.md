# «Встановити застосунок» — one tap where the browser can, a few steps where it cannot (PWA 1.113.0, PWA-only)

- **Status:** ✅ pushed 2026-12-18 (PWA 9db413a). No backend change, no migration.
- **Why (owner, 2026-12-18):** his son opened Majstr on a MacBook Air and asked how to put it on the computer —
  together they could not find how. Masters and foremen should not spend their time on that: help on every device,
  and say nothing once it is installed. «Якщо можна кнопкою зразу — без інструкцій; максимально просто».

## What shipped

- `src/features/install/installState.ts` — the one store: `captureInstallPrompt()` (main.tsx, before React)
  keeps the browser's `beforeinstallprompt` (Chrome / Edge / Samsung on Android, Windows, macOS) and listens for
  `appinstalled`; a start from the icon (display-mode standalone / iOS `navigator.standalone`) marks the device
  installed. `majstr.appInstalled` in localStorage — per device on purpose, so the hint stays away from his
  browser tab too. `detectPlatform()`: ios, ios-inapp (Instagram / Facebook — no way to add from there),
  mac-safari («Файл» → «Додати в Dock», macOS Sonoma+), android, desktop (Chromium), desktop-firefox.
- `InstallApp.tsx` — `useInstallApp(from)`: with the browser's dialog a tap IS the install (no sheet, toast
  «Готово!»); without it, a sheet with 2–3 steps for THIS device only, «Інший пристрій?» for the rest, and a
  copy-the-link button where the answer is «open it in Safari / Chrome».
- **Profile** — «Встановити застосунок» is the FIRST row of the menu until the device has the app.
- **Home** — «Постав Majstr на телефон / на комп'ютер» after the first estimate (`PlanLimits.estimatesCreated`
  ≥ 1 — he knows he wants the app by then), «Не зараз» = 30 days, gone once installed. One card at a time: it
  takes the place of the app-review card (region asked first, then the install, then the rating).
- PostHog: `app_install_tap {from, way: prompt|guide, platform}`, `app_installed {how: prompt|browser|icon,
  platform}` once per device. The icon case (iOS has no `appinstalled`) is told from the home screen, where
  consent has been read — at start-up PostHog is still opted out and would drop it.
- «Що нового» 1.113.0: one point, → /profile.

## Not done / limits

- A device that installed the app BEFORE this release and is opened in the browser shows the hint until it is
  started once from the icon (nothing else tells us). Chrome's `getInstalledRelatedApps` could — not worth it now.
- No public «як встановити» page yet (a link to send a master in Telegram) — later if asked.
- The steps name the browsers' menus as of 2026-12; browsers move them — the «Інший пристрій?» texts are the
  first thing to re-check when a master says «не знайшов».

## Tests

`installState.test.ts` (platform per user agent incl. iPadOS-as-Mac; the dialog accepted / dismissed; the icon
start and `appinstalled` remembered), `InstallApp.test.tsx` (not before the first estimate, not once installed,
«Не зараз», one tap with the dialog, the iPhone steps and «Інший пристрій?»). Full PWA gate green. 375 px and
1536 px checked: the card, the profile row, the sheet for a computer and an iPhone, the one-tap card.
