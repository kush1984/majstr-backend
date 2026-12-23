# Deep review, block C — the small ones (production code)

**Status:** done, not committed (2026-12-24) — waiting for the owner's review. **Migrations:** none (V247–V251 are
taken by the uncommitted «Помічник»; a V252 shipped first would leave them out of order). Built in the clean
`majstr-backend-prodfix` worktree at `origin/master`; the «Погоджено усно» half of C4 is in the «Помічник» checkout.

## C1 — a payment taken back re-opens the debt

`ProjectService.settleIfPaid` only ever moved AWAITING_PAYMENT → COMPLETED, and `PaymentService.deleteReceipt` did not
call it at all. Now it settles both ways after every add / edit / delete: a COMPLETED object whose payment was
deleted or made smaller, so that money is owed again, goes back to AWAITING_PAYMENT (`completed_at` cleared). Test:
`FinalActIntegrationTest.aPaymentDeletedOrReduced_afterCompletion_putsTheObjectBackToAwaitingPayment`.

## C2 — «reversed» after «success» is recorded

`applyStatus` returned early for a SUCCESS row, so monobank's later `reversed` (a refund, a chargeback) was lost and
the money stayed in the revenue. Now the row becomes REVERSED — out of the revenue, which counts SUCCESS only — and
the admin is alerted through Sentry (`BackgroundErrors.capture("billing-reversed", …)`, as for every billing case that
needs a person; there is no other admin channel). PRO or an object credit is NOT taken away: the admin decides. Test:
`BillingServiceTest.webhook_reversedAfterSuccess_isRecorded_leavesRevenue_andKeepsPro`.

## C3 — TEAM stays TEAM

`extendPro` set PRO on every payment, so a TEAM master who paid — or whose invitee paid — was moved down. Now TEAM keeps
its plan and its days stack; a dateless TEAM referrer has nothing to extend (0 days, like a dateless PRO). Tests:
`BillingServiceTest.team_staysTeam_whenHePays_andWhenHisInviteePays`, `…team_datelessReferrer_getsZeroDays_andStaysTeam`.

## C4 — an empty estimate is not an offer

«Empty» = no position at all (`EstimateRepository.hasNoLines`); an estimate whose positions are at 0 ₴ is sent and
signed as before (owner, 2026-12-24). Refused with 409 `ESTIMATE_EMPTY` («У кошторисі немає жодної позиції — додайте
хоча б одну, перш ніж надсилати чи підписувати.»): its link, «надіслано», the letter (`ShareLinkService.requireSharable` → `EstimateService.requireNotEmpty`),
publishing it on the object's portal (`ProjectPortalService.update`), the client's signature (`doSign`); «Погоджено
усно» in the «Помічник» checkout. Test: `EmptyEstimateIntegrationTest` (no position: refused at every door; one position at 0 ₴: shared, published, signed).

## C5 — a ceiling per master for reading receipts

`AiFlowBudget` is one ceiling for everyone, and a portal link — anyone can open it — could spend a master's share. Now
`PaymentReceiptQuota` allows 30 readings a day on one master's bill (`app.ai.payment-receipt-per-master-per-day`),
counted from `ai_call` (V245) — no state of its own; past it the receipt is not read and the notice waits `PENDING`
(«Квитанцію не прочитано автоматично — перевірте надходження самі.»). Test:
`ClientPaymentHttpIntegrationTest.pastTheMastersDailyReceiptReadings_theReceiptIsNotRead_andWaits`.

Each fix was undone one at a time and its test went red (mutation run).
