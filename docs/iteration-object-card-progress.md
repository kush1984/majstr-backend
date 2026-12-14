# Progress on the object card (2026-12-14)

- **Status:** ✅ shipped 2026-12-14 (backend + PWA in one push).
- **Migrations:** none. **PWA:** 1.109.0.
- **Source:** owner, 2026-12-14 — «у кожному айтемі обʼєкта в роботі показувати прогрес: закрито позицій
  60 % і по оплаті 50 %», on «Обʼєкти» and on the home card «Останні активні обʼєкти».

## What the master sees

An object «В роботі» shows one line under its name on BOTH lists (they share `ProjectCard`):
«Роботи 60 % · Оплата 50 %», each with the economy's own `ProgressStrip`. Nothing on any other stage
(«Очікує оплату» already shows the debt), nothing when no signed estimate counts in the economy.

## The figures are the economy's, not new ones

- «Роботи» = (Σ SIGNED acts + «Закрити позиції» by hand) / «За договором» — in money, exactly the economy's
  «Виконано» strip. Counting POSITIONS was rejected: ten small lines closed against one big screed left
  open would read differently on the card and in the economy.
- «Оплата» = «Отримано» for the WORK (the client's material money excluded, `MaterialRefundSplit`) /
  «За договором» — the economy's second strip. Uncapped like there: an overpayment reads 105 %.
- `WorksAxis` (new) is the one computation; `ObjectExpenseService.economy` and
  `ProjectService.listForOwner` both call it. Read per object «В роботі» only (≈10 small queries each);
  the prod DB answers in a few ms now (readiness ≈ liveness, measured 2026-12-14), so no batch twin of
  the queries — a twin would be a second formula to drift.
- FREE sees both shares (owner: «а»): a summary, not the economy itself.

## Decided with the owner

- Paid in full but positions still open ⇒ the object stays «В роботі». Payment is not work (advances,
  material money); an object closes only by the master — a SIGNED FINAL act, «Закрити позиції» closing
  the last line (the app then ASKS «Завершити?»), or «Завершити». The card's «Роботи 60 % · Оплата 100 %»
  is the hint.

## Tests

- `ProjectServiceTest`: progress = acts + manual / paid from the axis; null without a contract; the axis
  is never read off «В роботі».
- `ObjectExpenseServiceTest`: builds the real `WorksAxis` over its mocks (economy figures unchanged).
- PWA `ProjectCard.test.tsx`: both shares at 60 % / 100 %, nothing without progress or off-stage.
