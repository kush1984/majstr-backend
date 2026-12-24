# «Увійти через Telegram» (V244, PWA 1.116.0)

- **Status:** ✅ shipped 2026-12-22 and switched ON: the owner set `TELEGRAM_LOGIN_CLIENT_SECRET` (Railway) and
  `VITE_TELEGRAM_LOGIN=1` (Cloudflare Pages), and switched the Majstr bot (id 8645588674) to OpenID Connect in the
  BotFather mini app (Login Widget → «Switch to OpenID Connect Login» → Redirect URIs). The phone table below is
  filled on the live site. «Що нового» 1.116.0 carries the point.
- **Migration:** V244 — `users.telegram_id` (unique), `users.telegram_username`, `users.password_set`,
  `telegram_login_request`, `telegram_signup_pending`.

## Goal (owner, 2026-12-22)

Masters live in Telegram: «Увійти через Telegram» on /login and /register. Plan first (official docs, not
memory), then build way A — Telegram's own OpenID Connect sign-in.

## What Telegram offers (checked 2026-12-22)

- https://core.telegram.org/bots/telegram-login — OpenID Connect, Authorization Code + PKCE; the iframe widget is
  archived (https://core.telegram.org/widgets/login-legacy). Discovery:
  https://oauth.telegram.org/.well-known/openid-configuration.
- Token: `iss` https://oauth.telegram.org, `aud` = the bot id, RS256 by default (JWKS
  /.well-known/jwks.json). The numeric Telegram user id is the `id` claim (scope `profile`) — **`sub` is a
  separate identifier**. No email. `telegram:bot_access` lets the bot write to him; it returns no claim.
- The live page `oauth.telegram.org/auth` (read from its HTML/JS, no form sent): «Continue with Telegram» → a
  direct link `tg://resolve?domain=oauth&startapp=<token>` (https form `t.me/oauth?startapp=…`) opens the
  Telegram app; the page polls and returns to our redirect URI; `match_code` → an emoji to pick when needed;
  inside Telegram's own browser an `oauth_supported` WebView event confirms in place; «Or log in with a phone
  number» as a fallback. The docs say nothing about in-app browsers or an installed PWA → the phone table.

## How it works

1. The tab makes a 32-byte secret, keeps it in sessionStorage, sends its SHA-256 to
   `POST /api/auth/telegram/start` (profile: `/api/profile/telegram-login/start`). The server stores the state's
   hash, the browser hash, the PKCE verifier and a nonce (`telegram_login_request`, 10 min, mode LOGIN|LINK) and
   answers Telegram's address (`scope openid profile telegram:bot_access`, S256).
2. Telegram → the app → confirm → back to `/auth/telegram/callback?code&state` (a PWA route: `_redirects` lists
   it; the service worker serves the app there, not in `NAVIGATION_DENYLIST` — a test pins both).
3. `POST /api/auth/telegram/complete {code, state, browserSecret}`: the state is deleted first (one try), must be
   live, of this mode, and the secret's hash must match — else `TELEGRAM_LOGIN_EXPIRED` /
   `TELEGRAM_OTHER_BROWSER`. Then the code is exchanged server-side (Basic client id:secret + verifier) and the ID
   token checked (`TelegramOidc`: signature, iss, aud, exp, issued ≤ 10 min ago, the nonce when it comes back,
   a numeric id).
4. His account: `users.telegram_id`, else the bot chat he linked (`telegram_link.chat_id` = his Telegram id).
   New: `telegram_signup_pending` (15 min) → the PWA asks one email → `POST /api/auth/telegram/signup`: account
   with that email UNverified (the usual letter), `password_set = false`, the name from Telegram, consent stamped,
   first-touch UTM / ref / referrer / entry page as every registration; `newAccount` → GTM `sign_up` with
   `method: 'telegram'`. An email with an account → 409 `TELEGRAM_EMAIL_TAKEN`, never linked, the same token takes
   another email.
5. After any Telegram sign-in or link, `TelegramNotifier.welcomeAfterLogin` (async, fail-soft): if the bot can
   write to him (he allowed it), «✅ Ви увійшли в Majstr…» is delivered and his chat is linked with notifications
   on (`TelegramLinkService.bindAfterLogin`); a 403 changes nothing. A chat another account holds stays there.
6. Profile → «Вхід через Telegram»: link (LINK mode; `TELEGRAM_TAKEN` when that Telegram opens another account) /
   unlink — refused (`TELEGRAM_ONLY_SIGN_IN`) while it is the only way in (`password_set` false and no Google).
   `password_set` turns true on a password reset; Google- and Telegram-made accounts start false.

## Security

- A sign-in someone starts and sends him as a link: Telegram shows our bot's name (and an emoji to match), and the
  code comes back to HIS browser, which has no secret → refused; the attacker's browser never gets a code.
- State and signup token: random 32 bytes, only hashes stored, one-time, 10 / 15 min. PKCE S256, verifier
  server-side; the client secret only in env. Rate limit: the login per-IP bucket on all three public doors.
- Telegram data kept: id, name, username. The photo never (owner). Privacy policy updated (22.12.2026).

## Bug: ERR_FAILED on the return, Android Chrome (2026-12-22, PWA 1.116.3)

Android Chrome with the service worker installed showed Chrome's own «Немає звʼязку із сайтом … ERR_FAILED» on
`/auth/telegram/callback?code=…&state=…`; desktop fine, nothing in Sentry — the request never left the phone. The
worker answered the navigation with the app shell; Chrome refuses a navigation answer whose `redirected` flag is set,
and a shell Workbox fetches from the network when it is missing from its cache IS redirected (Cloudflare answers
`/index.html` with a 308 to `/`). Fixed three ways:
- `/^\/auth\//` in `NAVIGATION_DENYLIST` — the return always goes to the network (it needs it anyway); Cloudflare's
  `_redirects` serves the app document (test: the denylist matches the path with and without its query).
- Every app-shell answer goes through `withoutRedirectFlag` (`src/lib/swResponse.ts`).
- The pending secret moved from sessionStorage to localStorage (10 min, cleared on use or expiry): a return that
  opens in the installed app (WebAPK link capturing) or a new tab is another session of the same browser. The
  phishing guard holds — a link someone else started still lands in a browser without the secret.
Not reproduced with remote debugging (no phone attached); confirm on the phone after the deploy.

**1.116.4 — the first try after an update.** «з першого разу ERR_FAILED, з другого — ок»: with
`registerType: 'prompt'` the fixed worker waits for the «Оновити» banner while the OLD one (no `/auth/` in its
denylist) still controls the tab and meets the return. `beginTelegramLogin` now takes a waiting worker first
(`SKIP_WAITING`, as the banner does, ≤ 3 s for `controllerchange`); the switch reloads the page through main.tsx's
`registerSW`, and a one-minute `majstr.telegramLogin.resume` mark in sessionStorage makes the reloaded page carry on
to Telegram by itself (`resumeTelegramLoginAfterUpdate`, loaded only when marked). The mark is dropped right before
the tab leaves, and on a failed start, so the sign-in never runs twice.

## Bug: every sign-in refused — Telegram gzips its keys (2026-12-24)

Owner: «Не вдалося увійти через Telegram». The start was fine (prod answered Telegram's address), the return was
refused: `oauth.telegram.org/.well-known/jwks.json` now answers gzipped whether asked or not, and Java's
`HttpClient` never unpacks a body — `BodyHandlers.ofString()` read the gzip bytes as text, the key set never parsed
(only a WARN «Could not refresh Telegram signing keys»), no key matched the token's `kid` → 401 → the PWA's
`auth.telegramFailed`. Fix: both calls to Telegram (keys and token) read bytes and go through
`TelegramOidc.textOf` — gzip's magic bytes `1f 8b` mean unpack, anything else is UTF-8 as before.
`TelegramOidcTest.telegramsGzippedAnswerIsReadAsText_andAPlainOneAsIs` (red with the unpacking switched off).

## Real phones — to do before switching it on

| Where | Result | Note |
|---|---|---|
| Android Chrome | не перевірено | |
| iPhone Safari | не перевірено | |
| Installed PWA, Android | не перевірено | the tab must keep its sessionStorage across Telegram |
| Installed PWA, iPhone | не перевірено | external page may open in an overlay — the secret may not be there |
| Facebook in-app browser | не перевірено | |
| Instagram in-app browser | не перевірено | |
| TikTok in-app browser | не перевірено | |
| Telegram in-app browser | не перевірено | Telegram's page confirms in place (`oauth_supported`) |

Where it fails → `TelegramSignIn` hides there, as `GoogleSignIn` does (`isInAppBrowser`).

Also to confirm on the first real sign-in: whether the ID token carries `nonce` (we check it only when present —
the docs show it for the JS library only).

## Setup (owner)

- The @BotFather **mini app** (https://t.me/botfather?startapp, not a slash command) → the bot → **Login Widget** →
  «Switch to OpenID Connect Login» (the legacy widget's domain field goes; nothing of ours used it) → **Redirect
  URIs**: `https://majstr.pro/auth/telegram/callback` (exact match). Trusted Origins and Native Login stay empty —
  the code is exchanged on our server. The screen shows **Client ID** (= the bot id, must equal the digits of
  `TELEGRAM_BOT_TOKEN`) and **Client Secret** (Revoke makes a new one).
- A local test needs a bot whose token is in the local `.env` (the dev bot is NOT the Majstr bot — its id differs,
  so the Majstr bot's settings fail `aud` locally): switch that bot to OIDC with
  `http://localhost:5173/auth/telegram/callback`, and set `TELEGRAM_LOGIN_REDIRECT_URI` to it (the local `.env`
  has no `APP_URL`). Never run the Majstr bot's token locally while `TELEGRAM_MODE=polling` — it takes prod's
  updates.
- Railway (backend): `TELEGRAM_LOGIN_CLIENT_SECRET=<secret>`; `TELEGRAM_LOGIN_REDIRECT_URI` only if not
  `${APP_URL}/auth/telegram/callback`.
- Cloudflare Pages (PWA): `VITE_TELEGRAM_LOGIN=1` — after the phone table.
- The bot's name and avatar are what the confirm window shows: «Majstr».
- GTM: `sign_up` now also carries `method: telegram`.

## Tests

Backend: `TelegramOidcTest` (signature, iss, aud, freshness, nonce, missing id, exchange body, the address);
`TelegramLoginIntegrationTest` (new master + email, second sign-in same account, bot-linked master, email taken
then another, expired and replayed state, another browser's secret, a token Telegram did not sign, profile link /
taken / cross-master states, unlink refused while the only way in, bot chat after sign-in, public doors in
Ukrainian). PWA: `TelegramLogin.test.tsx` (secret + hash + redirect, button on/off, callback: account, email
form + `sign_up`, email taken inline, other tab, profile link, the only-way unlink, `_redirects` + SW).
UI 375 / 1536 px: login, the email field, email taken, another tab, profile rows.
