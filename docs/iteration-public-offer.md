# The public offer (`/oferta`) — the terms a payment accepts (PWA 1.112.4, no migration)

- **Status:** ✅ PWA pushed 2026-12-18 (3a43ced). A draft written in-house — not vetted by a lawyer
  (open-questions «Privacy policy: lawyer review»).
- **Why now:** auto-renew charges saved cards on prod since 2026-12-17 (iteration-auto-renew-2); a recurring
  merchant-initiated charge needs its terms in a document the payer accepts (open-questions «Auto-renew:
  recurring-charge clause in the public offer», now resolved).

## Owner's answers (2026-12-18)

- Seller's details on the page (the e-commerce law asks for them): ФОП Кушка Андрій Юліанович, РНОКПП, the
  address, email and phone (`config.supportEmail` / `supportPhone`).
- An auto-renew charge is refunded in full on request within 14 days, PRO for that period removed.
- A one-off object (149 ₴) is not refunded once the object is opened; an unused payment within 14 days is.
- The auto-renew box stays PRE-TICKED; the offer says so (the box, the sum and cadence under the pay button,
  untick = one-time).
- «Максимально зняти з себе відповідальність»: the service «як є», documents/prices/AI results are the master's
  to check, we are not a party to his deals and never hold his clients' money, the portal confirmation is not a
  КЕП, liability capped at what was paid in the last 3 months (within the law), force majeure incl. war and
  blackouts. No legal service available to us — the owner reads it and shows a lawyer when he can.

## What shipped (PWA)

- `src/features/legal/OfferPage.tsx` at `routes.offer = '/oferta'` (lazy, public, `_redirects` entry), inline
  Ukrainian like PrivacyPage. Prices and limits from `planPrices.ts`; period lengths 30/180/360 days
  (`BillingProperties.days`); auto-renew timing — a day ahead, attempts day 0/1/3, the T-3 notice by letter +
  push + Telegram — from `AutoRenewService` (a comment there points back at the page).
- Linked from: the checkout modal under the pay button (PRO and the one-off object) — a plain `<a>` in a new tab,
  because the modal also opens from the offline banner's sync sheet, which `App.tsx` mounts ABOVE the router (a
  `<Link>` there throws); registration («…погоджуєтеся з Публічною офертою та Політикою конфіденційності…»); the
  Google sign-in line; the landing footer's bottom row (both landings); llms.txt.

## Promises the page makes that are manual today

- Refund of an auto-renew charge and removing that PRO period — the monobank cabinet + an admin plan edit.
- Deleting a saved card on request — no button; clear `users.card_token` / `card_mask` / `wallet_id` and turn
  `auto_renew` off by hand.
- A price change announced ≥ 7 days before the next auto-renew charge; ending the service with 30 days' notice and
  a pro-rata refund.

## Tests

`OfferPage.test.tsx` (prices from planPrices.ts, the auto-renew terms, the seller's details, the `_redirects`
line), `UpgradeIntentModal.test.tsx` (the offer link renders with no router, new tab), `RegisterPage.test.tsx`,
`LandingPage.test.tsx` (footer). Full PWA gate green; 375 px checked (page, registration, footer above the sticky
bar).
