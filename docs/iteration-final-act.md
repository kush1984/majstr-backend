# Iteration: фінальний акт, акт з кошторису, «Закрити позиції» (final-act)

**Status:** SHIPPED 2026-12-09 — backend `d5c24ab`, PWA `a56a1c0` (gates: backend 2903 tests, PWA 2380 + e2e).
**Migrations:** V236 (`work_act.final_reverted_at`, `estimate_item_manual_close`), V237 (`object_expenses.client_repays`).
**PWA:** 1.101.0 → **1.102.0**.

Source: findings from lesson 3 (2026-12-08) — the owner's words, 2026-12-09.

## The incident

A master had four signed estimates. He made an interim act that closed part of one, then wanted another
act, picked «Фінальний» by mistake, ticked a few positions and the client signed. The object was
closed: every new act was refused with «Об'єкт уже має підсумковий акт», three estimates were never
touched by an act, and the object still said «В роботі». Nothing in the app could undo it.

Root causes found:
- `WorkActCreator` blocked a new act after ANY FINAL act — any status, a REJECTED one too — while
  `ActFinalGuard` (B-62) counted only a SIGNED one. A FINAL act the client declined blocked the object forever.
- Nothing asked whether a FINAL act left work open.
- A signed FINAL act never touched the object's status.

## What shipped

### 1. A FINAL act only when nothing is left open (backend + PWA)
- `ActFinalGuard.requireNothingLeftOpen` — at publish (`ProjectPortalService` act share) and at the
  paper signature (`WorkActService.signOffline`): every quantity-bearing line of every SIGNED ∧ counted
  non-ADDENDUM estimate, less SIGNED acts, less manual marks, less this act's own quantities, must be 0.
  Otherwise 409 `WORK_ACT_FINAL_OPEN`. `anythingOpen(projectId, extra)` is the shared computation. The
  portal's own sign is not guarded (B-62's reason: an error the client can't act on); publish already refused.
- PWA `ActEditorPage`: «Фінальний» is disabled while `openAfterAct > 0` (from the UNSCOPED progress feed —
  an act opened from one estimate still closes the object); a hint under the toggle says how much is
  open; an old draft already FINAL gets a red warning.

### 2. A signed FINAL act completes the object; a mistaken one is made interim
- `FinalActCompletion.onSigned` — both sign paths (portal + offline) → `ProjectService.updateStatus(COMPLETED)`
  (the one status door: `completedAt`, shopping-list archive).
- `POST /api/acts/{id}/make-interim` (`WorkActService.makeInterim`) — SIGNED ∧ FINAL only (else 409
  `WORK_ACT_NOT_FINAL`): `kind = INTERIM`, `final_reverted_at = now`, object COMPLETED → IN_PROGRESS.
  **The signed snapshot, `doc_hash`, the stamped PDF and `signed_document_id` are untouched** — a signed act
  renders FROM its snapshot, so the client's paper still says what he signed and nobody re-signs.
  Status-like: open on a read-only object.
- Taking a COMPLETED object back to work (`ProjectService.updateStatus` leaving COMPLETED, i.e. «Повернути в
  роботу») turns its SIGNED FINAL act interim the same way (`applyFinalActRevert`). The PWA's reopen
  confirmation says so. Owner flow for extra work: reopen → new estimate (signed) → interim acts or manual
  close → a new FINAL act once everything is closed.
- `WorkActCreator`: only a SIGNED FINAL act blocks a new act (same rule as `ActFinalGuard`); PWA
  `actCreateBlock` mirrors it. Messages mention «Зробити проміжним».
- PWA: «↩️ Зробити проміжним» in the signed FINAL act's ⋮ menu, with a confirmation.

### 3. Act from one estimate vs all estimates
- PWA `EstimateEditorPage`: «✅ Створити акт» in «Що далі?» now passes `scope=<estimateId>` (it opened the
  act on every estimate). Economy ⋮ «Згенерувати акт» already did; the Acts tab «Новий акт» stays unscoped.
  The scope is a query param of the NEW editor only — the act itself is object-level; a reopened draft
  shows every estimate (its saved lines are kept).
- Client act page (`static/portal/index.html` `renderAct`): lines grouped by estimate with a
  «Кошторис: …» header when the act spans more than one, off-estimate lines last under «Додаткові роботи
  (не передбачені кошторисом)» — the same shape as `WorkActPdfService.addItemsTable`. Numbering runs through.

### 4. «Закрити позиції» — closing work without acts (V236)
For masters who don't close work with acts: the economy kept calling the client's money «невідпрацьований аванс».
- Table `estimate_item_manual_close` (PK `estimate_item_id` → `estimate_items` ON DELETE CASCADE,
  `quantity > 0`). One row per line, the WHOLE mark (not an increment); 0 deletes it.
- `GET/PUT /api/estimates/{id}/manual-close` (`EstimateManualCloseService`): only a SIGNED ∧ counted
  non-ADDENDUM estimate, no «%» line (400 `MANUAL_CLOSE_NOT_CLOSEABLE`), never more than acts left open
  (400 `MANUAL_CLOSE_OVER`). Response carries `objectAllClosed` / `objectCompleted`; FREE, open on a
  read-only object (records a fact, edits no document).
- Where a mark counts (owner-only): `ActLineBinder.closedDone` = SIGNED acts + marks — the act remainder
  cap (`bind`, `requireStillValid`), `WorkActService.progress` (`done`/`remaining`), the FINAL check;
  `EstimateItemResponse.closedManually` (board chip «✓ закрито · вручну»); `ObjectEconomyActsResponse.acceptedManually`
  (= Σ mark/quantity × line_total over SIGNED ∧ counted) → PWA «Виконано» + «з них закрито вручну» and the
  act's unearned-advance suggestion.
- Where it does NOT (client-facing): `cumulative_before` (frozen into the signed snapshot) stays acts-only
  (`Bound.done` = `signedDone`), «ДОВІДКОВО», the act portal, the economy portal, every PDF.
- Reopening an estimate clears its marks (`EstimateService.applyReopen` → `deleteByEstimate`): they were
  made against the signed quantities.
- Three doors to it (owner, 2026-12-09: «щоб майстер все мав під руками… цим будуть більше користуватись
  ніж актами»): the economy panel ⋮, the estimate's header ⋮, and a «Закрити позиції» button in the signed
  estimate's «Що далі?», side by side with «Створити акт», both filled orange, equal (owner: «зроби ті кнопки одинаковими»; «✅» dropped from «Створити акт»; one line each at 375 px, two at 320 px)
  (`EstimateNextStep.onClosePositions`). The estimate side offers it on SIGNED ∧ non-ADDENDUM only —
  `EstimateResponse` carries no `countInEconomy`; an uncounted estimate gets the server's refusal.
- PWA `ManualClosePage` (`/estimates/:id/close`, economy ⋮ «☑ Закрити позиції»): the act editor's line
  pattern — tick = what acts left open, typed figure = part, category tick; lines closed by acts are shown
  but not tickable; after a save that leaves nothing open on the object — «Усе закрито — завершити обʼєкт?».

### 5. The client's «на матеріал» money pays the estimate's own material lines (prod master, screen1.png)
The object: signed estimates 219 624 ₴ of work + 85 000 ₴ of MATERIAL lines (bought with the master's
money), payments 184 834 ₴ for the work + 85 000 ₴ «Отримав на матеріал». The economy said «Заборгованість
замовника 85 000» AND «Матеріал клієнта: лишилось з грошей клієнта 85 000» — one payment read as two debts.
- `MaterialRefundSplit.of(refunds, reimbursable, actMaterials, contractMaterials)`: after the till receipts,
  the material money covers the act receipts and THEN the MATERIAL lines of SIGNED ∧ counted non-ADDENDUM
  estimates (`EstimateRepository.sumContractMaterials` / `…ByOwner`; ADDENDUM left out — its material lines
  ARE the act receipts). `toActs` is now «paid towards the contract» (act receipts first); `workPaid` grows by
  it, so «Оплачено за договором» and the client portal's «Залишок» count it. The 3-arg `of` = no contract materials.
- «Мої гроші» / «Гроші обʼєкта» (`CashFlowService.clientShares`): what the act receipts did not take is spread
  over the object's own MATERIALS expenses outside any act, oldest first — they read as client-paid
  (`clientShare`), so the purchase does not eat the master's own money; the payment stays a client-material row.
- PWA: the block's «в акти N» → «в рахунок договору N»; the portal note «зараховано в оплату за договором».
- Expense «Матеріали» (owner's second question, then «думаю що так роби»): «Хто платить» under «Матеріали» —
  «Матеріал з кошторису» (default: the contract bills it, the client's material money covers the expense) or
  «Клієнт поверне» (V237 `object_expenses.client_repays`, CHECK: MATERIALS ∧ MANUAL ∧ no act): bought outside
  the estimate, the client's debt — out of «Витрачено» (feed row `clientMaterial`), added to the material
  receivable beside the till receipts (`ObjectExpenseRepository.sumClientRepays[ByOwner]` in
  `MaterialRefundCalculator` and `CashFlowService`), covered by his «на матеріал» money. Default is the
  estimate side: flagging material that IS in the estimate would bill the client twice. `ExpenseRequest.clientRepays`
  (null keeps on update; a category moved off MATERIALS drops it); contract snapshot updated + copied to the PWA.
- Tests: `MaterialRefundSplitTest` (+2), `CashFlowIntegrationTest.materialMoneyPaysTheSignedEstimatesOwnMaterialLines`
  (the screenshot's figures: outstanding 0, expense 0, received 269 834 against 304 624),
  `CashFlowIntegrationTest.anExpenseTheClientRepaysIsHisDebt_notTheMastersSpending` (+ the CHECK); PWA
  `ObjectEconomySection.test` (the expense is sent with `clientRepays: true`).

### 6. «Очікує оплату» — completed work, money still owed (V238, PWA 1.103.0)
A prod master: the FINAL act closed the object while the client still owed money, so he had to open every
completed object to find who still owes. Owner's rules (2026-12-09): the object is not completed while money
is owed; it completes by itself when it is paid; overpayment completes it too.
- `ProjectStatus.AWAITING_PAYMENT` (V238 widens `projects_status_check`), `ObjectStage.AWAITING_PAYMENT`.
- `ClientDebtCalculator.owes` = «За договором» − work paid (`MaterialRefundSplit.workPaid`) + material still
  owed — the economy's own figures. Negative = an overpayment.
- `ProjectService.updateStatus(COMPLETED)` with `owes > 0` stores AWAITING_PAYMENT instead (no `completedAt`,
  shopping list archived) — every door: FINAL act signed (both paths), «Завершити», «Усе закрито — завершити?».
  `settleIfPaid` (after `PaymentService.addReceipt` / `editReceipt`) completes it once `owes <= 0`. Leaving it
  («Повернути в роботу») reverts a signed FINAL act like leaving COMPLETED does.
- `ProjectResponse.clientOwes` — read only for an AWAITING_PAYMENT object (a few per master, not every card).
  Dashboard «В роботі» / «Очікує» counts leave these objects out.
- PWA: stage «Очікує оплату» (badge, `OBJECT_STAGE_VARIANT` pending), a live filter chip shown while any object
  is in it, the card line «Клієнт винен N ₴»; `notifyAwaitingPayment` toasts «Роботи закрито, але клієнт ще
  винен N ₴. Обʼєкт закриється сам, щойно запишете оплату.» after «Завершити» and a FINAL act signed on paper;
  «Повернути в роботу» offered on it. Economy: «Переплата клієнта N ₴» (+ info) when paid > contract.
- Not built (owner agreed): moving an overpayment to another object.
- Tests: `FinalActIntegrationTest` +2 (FINAL with money owed waits → partial payment still waits → overpayment
  completes; back to work from awaiting), two older ones now pay in full first; `ProjectServiceTest` +1;
  PWA `ProjectCard.test` +2, `notifyAwaitingPayment.test` (2).

## Not changed / confirmed
- «%» lines are never closed (by acts or by hand), so an object whose estimates carry «%» lines never
  reaches «Виконано» 100 % through manual marks alone — the act path has its adjustments; manual close has none.
- The FINAL check runs at publish and the paper signature, not at save: a FINAL draft can be saved.
- A downgraded act shows as «Проміжний» in the app while its signed PDF/snapshot keep the FINAL kind (no
  visible difference on paper when the act has a title; an untitled one prints no «(проміжний)» either way —
  the snapshot is what renders).

## Tests
- `FinalActIntegrationTest` (10): FINAL refused while another estimate is open; FINAL closing all completes
  the object; make-interim keeps `doc_hash` + snapshot, reopens the object and allows new acts; make-interim
  on a draft refused; reopening a completed object turns FINAL interim; a REJECTED FINAL no longer blocks;
  manual close counts in progress/estimate/economy but not `cumulative_before`, caps the act; over-mark
  refused, 0 removes, `objectAllClosed`; FINAL passes when marks close the rest; not-signed estimate refused.
- `WorkActIntegrationTest.rejectedAct_cannotComeBackOnceTheFinalActIsSigned` — the FINAL act now closes all
  100 (the new rule); the rejected act's paper signature is refused by the remainder cap or the final guard.
- `ProjectServiceTest.updateStatus_leavingCompleted_turnsSignedFinalActInterim`.
- `IdorMatrixIntegrationTest`: `/api/acts/{id}/make-interim`, `GET/PUT /api/estimates/{id}/manual-close`.
- `RequestContractSnapshotTest`: `EstimateManualCloseRequest` added (copied to the PWA).
- PWA: `ActEditorPage.test` (FINAL disabled + amount, enabled once all ticked, «Зробити проміжним»),
  `ActsSection.test` (rejected FINAL doesn't block), `ManualClosePage.test` (tick fills the open remainder,
  over-open refused, offer to complete).

## Gotchas
- `FinalActCompletion.onReverted` → `updateStatus(IN_PROGRESS)` → `applyFinalActRevert` queries SIGNED FINAL
  acts: the act was already set INTERIM in memory and Hibernate's AUTO flush runs before the query, so it's a no-op.
- `ActLineBinder.Bound.done` must stay acts-only — it is what `cumulative_before` freezes and the client reads.
