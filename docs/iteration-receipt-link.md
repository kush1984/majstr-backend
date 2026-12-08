# «Взяти з чеків обʼєкта» — one paper on both sides, even without a QR

**Status:** shipped 2026-12-08 together with the photo-markup beta (backend `8862385`, PWA `d498aa2`). Migration **V235**. PWA 1.101.0. Closes open question «Це той самий чек?» for a paper with no QR
(B-85 photo half).

## The bug (confirmed before the fix)

The ONLY link between object receipts («Чеки обʼєкта», `project_receipt`) and act receipts («Чеки та
рахунки», `work_act_receipt`) was the printed fiscal identity (fn + id). The act editor had no way to take
a receipt the master had already filed on the object, so he photographed the same paper again — and a
market stall's slip has no QR. Three failing integration tests against the code as it stood
(`ReceiptLinkIntegrationTest`, the link written directly in SQL to pin what it must MEAN):

| Test | Expected | Was |
|---|---|---|
| A — «клієнт поверне» + same paper on a signed act: «Клієнт винен за матеріал» | 0 | **3 000** |
| B — «моя витрата», act posts receipts as expenses: «Витрачено» | 3 000 | **6 000** |
| B — «моя витрата», act does NOT post them: «Витрачено» | 3 000 | **6 000** |

All three pass after the fix, through the real sign path (`signOffline`).

## The fix

**One definition of «the same paper»: `ReceiptTwins`.** The same complete fiscal identity (V134) OR an
explicit link by id (`work_act_receipt.source_project_receipt_id`, V235). Every reader asks it:

- `ActReceiptReconciler.reconcile` — at the signature a LINKED object receipt is stamped `billed_on_act_id`
  like an identified one, and (only when the act posts its receipts as expenses and the paper is the
  master's own cost) its own expense is dropped — the existing rule, now for linked rows too. Linked rows
  are loaded `FOR UPDATE` by id (`findByProjectIdAndIdInForUpdate`). Nothing throws.
- `WorkActReceiptRepository.findOutOfPocketByOwnerAndPeriod` — the NOT EXISTS twin clause also matches
  `pr.id = r.sourceProjectReceiptId` (the same rule in JPQL; change both together).
- `ReceiptIdentityIndex` — a linked pair is a known twin, never a «duplicate» warning (a taken paper copies
  its fiscal code, so without this the pair warned about itself). It also loads the links
  (`findLinksByProjectId`, every act but REJECTED) for «В акті № N (ще не підписаний)» and «takeable».
- `ActReceiptDuplicateGuard` — one paper, one act, by link too: a receipt linked to an object receipt that
  is billed on another act, or taken by a receipt on another SIGNED act, is refused at the publish, at
  `signOffline` and at the portal signature (`WORK_ACT_RECEIPT_ALREADY_BILLED`).

**Part 1 — the real fix, «🧾 Взяти з чеків обʼєкта».** `POST /api/acts/{id}/receipts/from-object
{projectReceiptId}` (X-Entity-Uuid idempotent; owner + open act + writable object exactly as the upload's
`WorkActReceiptCreator.prepare`). The object receipt must be this object's (else 404), not billed, and not
taken into any act that still bills it (else 409 `WORK_ACT_RECEIPT_ALREADY_TAKEN`) — asked first, and again
under the act's lock in `WorkActReceiptCreator.attempt`. The act gets a copy BY VALUE (label, sum, date,
fiscal code) and its OWN copy of the photo under a new key, copied with no transaction open and deleted
if the row never lands. An unpriced object receipt is taken as is and priced in the act. **After the copy
the act's row is the billing truth: later edits on either side do not sync.** A REJECTED act's links free
the object receipt for the next act (tested). Deleting the object receipt nulls the link (ON DELETE SET
NULL) and leaves the act's photo; deleting the act receipt leaves the object's photo (tested).

**Part 2 — the safety net.** An act receipt with no complete fiscal identity, no link, not dismissed and
priced gets `possibleTwins`: this object's receipts that are not billed, not taken, have no fiscal identity,
the same sum to the kopeck and a date within ±3 days (the paper's date, else the day filed, Kyiv) —
`PossibleTwins`, on the act response AND the receipts list. The PWA asks «Схоже, цей чек уже є в чеках
обʼєкта: 3 000 ₴, 02.12 — це він?». Never linked automatically.
`PUT /api/acts/{id}/receipts/{receiptId}/twin {projectReceiptId}` — an id = «Так, це він» (the same checks
as taking; the act keeps its own photo), `null` = «Ні, інший» (`twin_dismissed`, V235; never asked again).
**Deviation from the prompt:** a separate route, not the receipt's PATCH — that PATCH carries the row's
whole state and is replayed by the offline queue; a twin answer is a different fact.

**Responses.** `WorkActReceiptResponse` + `sourceProjectReceiptId`, `possibleTwins`;
`ProjectReceiptResponse` + `inOpenActId`, `inOpenActNumber` («В акті № N (ще не підписаний)»; after the
signature `billedOnActNumber` speaks). Request contract snapshot refreshed and copied to the PWA.

## PWA

«Чеки та рахунки» in the act editor: one line above the camera when takeable object receipts exist («На
обʼєкті вже є N чеків — якщо цей чек серед них, візьміть його звідти, а не фотографуйте вдруге.»), a
full-width «🧾 Взяти з чеків обʼєкта» → a bottom sheet (photo, label, sum or «без суми», date, «клієнт
поверне» / «моя витрата»; multi-select; «Додати N чеків»; empty state «На обʼєкті немає чеків, які ще не в
акті»). **Online only in v1** — disabled offline with «Потрібен інтернет: фото копіюється на сервері». A
taken receipt says «Взято з чеків обʼєкта»; the twin question sits under its receipt. The object's list
says «В акті № N (ще не підписаний)». PostHog `act_receipt_from_object {count}`.

## Readers checked, nothing needed

- `sumReimbursable` / `countReimbursable` / `MaterialRefundSplit` inputs / `CashFlowService.clientShares` /
  `PublicEstimateService` payments card — all read `billed_on_act_id IS NULL` on the object side; the stamp
  at the signature is what moves them, and the reconciler now writes it for linked rows. No query change.
- `ActReceiptReconciler.settleAgainstSignedActs` — runs when an OBJECT receipt learns its fiscal code; a
  link is only ever made while the act is open, so the signature's `reconcile` covers it.
- `sumSignedActReceipts` (the act side of «Прийнято актами» / ADDENDUM) — the act row IS the bill.
- Project delete — act receipts' keys are already collected (`findStorageKeysByProjectId`); the copy has its
  own key under `act-receipts/`.

## Not done (on purpose) — in docs/open-questions.md

- **No backfill.** Already-signed acts are frozen (the reconciler's rule). Likely existing doubles, for the
  owner to look at by hand:

  ```sql
  SELECT p.name, wa.number, war.label, war.amount, war.issued_at, pr.label AS object_label, pr.issued_at AS object_date
    FROM work_act_receipt war
    JOIN work_act wa ON wa.id = war.work_act_id AND wa.status = 'SIGNED'
    JOIN projects p ON p.id = wa.project_id
    JOIN project_receipt pr ON pr.project_id = wa.project_id
   WHERE pr.billed_on_act_id IS NULL
     AND war.source_project_receipt_id IS NULL
     AND (war.fiscal_fn IS NULL OR war.fiscal_id IS NULL)
     AND (pr.fiscal_fn IS NULL OR pr.fiscal_id IS NULL)
     AND pr.amount = war.amount AND pr.amount > 0
     AND abs(COALESCE(pr.issued_at, pr.created_at::date) - COALESCE(war.issued_at, war.created_at::date)) <= 3
   ORDER BY p.name, wa.number;
  ```
- The reverse direction (an object receipt photographed AFTER the act was signed, no QR).
- Taking from the object offline.

## Tests

Backend: `ReceiptLinkIntegrationTest` (A; B with the flag ON and OFF; the real take — copy by value, own
photo key, «В акті № N», no duplicate warning, settled at the signature; taken twice → 409, a REJECTED act
frees it; another object's receipt → 404; a link billed on a signed act refused at publish, `signOffline`
and the portal signature; deleting either row leaves the other's photo; the twin question — asked, «Ні»
sticks, «Так» links; a different sum or a paper with a code is never asked), IDOR matrix (+2 direct,
+3 two-hop incl. A's object receipt in B's body), request-contract snapshot, existing receipt tests green.
PWA: `ActReceiptLink.test.tsx` (takeable filter, the hint line, the sheet takes the ticked in order,
offline-disabled, «Так» / «Ні», a taken receipt asks nothing).

## Follow-up 2026-12-08: deleting a draft act with a receipt was a 500

Found while checking lesson 3 against this change: `WorkActService.delete` loaded the act's receipt rows to
collect their photo keys, and the flush then refused a managed row pointing at the removed act
(`TransientPropertyValueException`). Older than V235 — any act with a receipt, taken or photographed. The keys
now come from `findStorageKeysByWorkActId` (a projection, nothing loaded);
`ReceiptLinkIntegrationTest.deletingADraftActWithReceipts_freesTheObjectReceipt_andKeepsItsPhoto`.
