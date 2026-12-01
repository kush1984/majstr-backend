# The photos link — photos and receipts without the quote (2026-12-01, backend `c346839`, PWA `77d2606` 1.98.0)

**A master's request** (chat with the owner): «А після кошторису????? Просто окремо фото … просто окремо
ссылку на фото». Asked back «вам потрібно з клієнтом поділитись фотографіями об'єкту без кошторису чи будь
чого іншого, так?» — «Так». The owner then added: «давай дозволимо і чеки вибирати, щоб можна їх було
шарити як фото з клієнтом» — both the «Чеки» photos and «Чеки обʼєкта».

## Why a link of its own

Photos reached a client only through the portal, and the portal is not shareable without a ticked estimate
(the share sheet's «nothing to share» guard) — and when it is, it always shows that estimate. A master who
wants to send pictures after the quote, or with no quote at all, had no way to. The server could render a
portal with no sections, but that would still turn into the quote page the moment an estimate is ticked
for signing. So the photos get their own `ShareLinkKind`, like the message link: one link opens one thing.

## What was built

- **V231**: `PHOTOS` in `project_share_links_kind_check`; `project_receipt.visibility` (`PRIVATE`/`SHARED`,
  NOT NULL, default `PRIVATE`, CHECK) — every existing receipt starts private (self-check).
- **`PhotosLinkService` / `PhotosLinkController`** — `GET`/`DELETE /api/projects/{id}/photos-link` (mint on
  first ask, reuse, revoke = 404 for the old URL and a fresh one next time); public
  `GET /api/public/photos-link/{token}` → `PublicPhotosView` (object name, master's name, `photos`,
  `receipts`; each item `{id, caption, file}`), `…/photos/{photoId}/file`, `…/receipts/{receiptId}/file`.
  Every lookup names the kind, so a portal/message/act token never opens it and this one never opens them.
- **What it shows** is the switch that already exists — «Показати клієнту»:
  - «Фото»: SHARED project photos that are not receipts;
  - «Чеки»: SHARED photos with `source = RECEIPT` or in the «Чеки» folder (estimate-linked ones included)
    plus SHARED «Чеки обʼєкта» that have a photo; newest first.
  - A receipt whose estimate was deleted stays out, as on the portal (owner, 2026-11-26).
  - No client, no estimate, no amount — not even a receipt's sum; the label only.
- **`PATCH /api/projects/{id}/receipts/{receiptId}/visibility`** (`PhotoVisibilityRequest`) — the switch on
  a «Чеки обʼєкта» paper. Touches no money. Open on a view-only object, like every sharing step.
  `ProjectReceiptResponse.visibility` added.
- **Page `static/photos/index.html?f=`** — header card, «Фото» and «🧾 Чеки» grids, a full-screen viewer
  (←/→, swipe, Esc, «Відкрити оригінал»), an empty state, the offline/outage wording, the touch rules and
  the `utm_source=photos` footer; `/photos/**` is public in `SecurityConfig`, the API is under the existing
  `/api/public/**` rate limit.
- **PWA**: «📤 Поділитися фото з клієнтом» — a centred primary button (like «Створити кошторис») under the
  folders, and under the photos inside a folder (owner: the button was missing where the photos are marked)
  → `PhotosLinkSheet`: what the client will see, the count of marked photos (zero said out loud), then the
  estimate sheet's own buttons — «📤 Поділитися (Viber, Telegram, SMS)» on a phone, «🔗 Копіювати посилання» —
  plus **Telegram · Viber · WhatsApp** on every device (owner: «щоб можна було зразу скинути на месенджери»;
  each opens the messenger's own share with the link and «Фото з об’єкта» filled in — `t.me/share/url`,
  `viber://forward`, `wa.me`; Viber needs the app installed), and «Відкликати посилання».
  «👁 Показати клієнту» / «✓ Видно клієнту» on every «Чеки обʼєкта» card with a photo.

## Tests

`PhotosLinkIntegrationTest` (what shows where, private/orphaned/photo-less out, no money in the JSON, the
switch on and off, a private file 404, reuse, another kind's token 404, revoke, V231 default + CHECK);
`IdorMatrixIntegrationTest` (photos-link GET/DELETE, receipt visibility — direct and two-hop);
`ProjectReceiptControllerTest`; the static-page guards now include `photos`. PWA: `PhotosLinkSheet.test.tsx`,
`ProjectReceiptsPage.test.tsx` (the toggle), `useProjectReceipts.test.tsx` (cache).

Not changed: the portal and the act/economy pages read receipts exactly as before; `project_receipt.visibility`
is read by the photos link only.
