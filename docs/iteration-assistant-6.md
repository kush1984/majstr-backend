# «Помічник», stage 6 — it remembers the master, and its use shows in five seconds

**Status:** done, not committed (2026-12-24), waiting for the owner's review together with the rest of «Помічник»
(V247–V252, PWA 1.117.0). **Migration:** V252 `assistant_memory`. No model is trained and no new model call is made:
everything below is code over what the master did.

## Part 1 — «Помічник» remembers the master

### 1. The order of recognition
What HE taught (`catalog_item_synonym`, by his own words) → the model's pick → the matcher. `AssistantService.pointed`
used to replace his words with the model's pick before `DictationService.match`, so a taught synonym was never looked
up. Now a heard position whose words he taught keeps his words, and the matcher finds the synonym first. The sample
(«Спробувати на прикладі») reads no synonyms. Test (red before the fix, mutation run):
`AssistantServiceTest.aWordingHeTaught_beatsTheModelsOtherPick`.

### 2. «Це не та робота»
On «Ціна» the line's name, and «Вибрати з каталогу» under a question, open the existing `CatalogPicker` (single).
The row he taps replaces the line — name, unit, his price (`POST …/sessions/{id}/lines/{itemId}/replace`) — the quantity
stays when the unit is the same, otherwise the line becomes a quantity question; a question becomes the row and joins
the estimate once it lacks nothing (`…/questions/{key}/replace`). The pair «his words → this row» is saved through
`DictationService.teachSynonym` only when the line HAS heard words (a measured line or a hint's line is only replaced).
The toast «Запамʼятав: «…» — це «…»» (or «Замінено») carries «Скасувати» (`…/undo`): the line or question as it was AND
the pair as it was before (deleted, or pointed back at its old row). His words per line live in
`assistant_session.line_words` (keys: line id or question key; they move with the position) and are cleared when the
price is sent, when the run is put away («✕»), and after 30 days (`AssistantCleanupJob`). One undo slot
(`assistant_session.undo`). Tests: `AssistantMemoryIntegrationTest` (line / other unit / question / someone else's row).

### 3. «Запамʼятати ціну в каталозі»
A PRICE question for a work not in his catalog (`Question.offerRemember`: no matched row, no measured row) shows the
tick, on by default. The answer with `remember: true` goes through `CatalogService.sync` (the catalog's own upsert by
name + type + unit, so two runs never make two rows). Only his typed number is ever written: an «орієнтовно» price never
becomes a question, so it never reaches the catalog. Not on the sample. Test:
`…aPriceForAWorkOutsideHisCatalog_isRememberedThereOnce_neverTheApproximateOne`.

### 4. «Більше не раджу»
`assistant_hint_mute`: each «Лишити» on a FORGOT (by rule, `forgot:protect`) or CHEAP (by the work's normalized name)
hint counts once per estimate; the third in a row in different estimates sets `muted_at`, and `SecondEyeService.refresh`
no longer finds it for him. «Так» resets the count. MISMATCH is never muted (`ruleKey` = null). The sample counts
nothing. Test: `…threeLeftInARow_inDifferentEstimates_muteTheHint_yesResets_andReturnBringsItBack`.

### 5. «Я → Помічник запамʼятав»
`GET /api/assistant/memory` → «Ваші слова» (his synonyms and the row each one means, ✕ = `DELETE …/words/{id}`) and
«Більше не раджу» (`DELETE …/muted/{id}` = «Повернути»). Deletes are scoped to the caller (a foreign id is a no-op —
IDOR matrix with a witness). PWA `AssistantMemoryPage`, row in «Я».

### 6. Quality — counters only
`assistant_session.composed` holds the lines as «Помічник» made them (placed run, answered question, accepted hint —
an accepted MISMATCH quantity is its own figure, not his correction). On the first «надіслано» the estimate is compared
by line id (`AssistantMemoryService.compare`): unchanged / quantity changed / replaced (another name) / deleted / added,
plus skipped questions (answered «Не треба» + still open); one `assistant_quality` row per run, then `composed`,
`line_words` and `undo` are cleared. Admin «🤖 ШІ-виклики → Помічник»: «Рядків без виправлень, %» by week and the most
frequent pairs «слова → позиція» taught by at least 2 masters, no names (`AdminAssistantService.Funnel.quality/pairs`).
The sample keeps no counters and is out of the funnel and the hint table.

### 7. PrivacyPage
Corrections are kept in his account, visible and deletable in «Я → Помічник запамʼятав»; to improve «Помічник» we look
at aggregate counters and the pairs named by at least two masters, without names.

## Part 2 — its use in five seconds (no new model call)

- **A. Home card** (`AssistantHomeCard`) under the greeting, or right under «Продовжити» / a reminder: «🎤 Порахувати
  ціну» (→ `/projects/assistant`) and «🎤 Записати» (→ «Вхідні» with the microphone on, `?mic=1`; the number waiting
  there on the button), one example line under each. It replaces `InboxHomeStrip`; «Новий об'єкт» stays, secondary.
- **B. «Спробувати на прикладі»** on «Розкажіть» while «Помічник» never made him a price (`summary.triedAny`): the
  phrase is put in and priced by CODE (`AssistantService.exampleHeard`, library names, no model call, no email/rate
  gate) in his training sample (`projects.sample`, created through `SampleProjectService` if he has none) —
  outside the FREE object cap; `assistant_session.sample` keeps it out of «Продовжити», the funnel, quality, mutes and
  the month line; nudges already skip the sample object. `clientText` refuses it; «Клієнту» says it is an example and
  «надіслано» marks nothing. A second tap opens the same example.
- **C. «Готово»**: «Ви додали забуте: +N ₴» (`AssistantView.addedByCheck`) — accepted FORGOT lines as they are now
  (`assistant_hint.item_id`, set at «Так») + accepted CHEAP raises, only lines still in the estimate; zero = no line.
  The time stays on the second line.
- **D. Month line** on the card: «Грудень: N цін клієнтам, забутого додано на X ₴» (`GET …/sessions/summary`), only
  when N ≥ 1, without X when it is zero; the sample never counts.
- **E. «Що нового» 1.117.0**: the first point is «Розкажіть про роботу голосом — отримаєте ціну для клієнта».

## Not changed / confirmed
- The example's lines are the library's names: his own catalog prices them when he has them, else the market figure
  «орієнтовно»; a position nothing prices waits as a question, as in any run.
- The FREE estimate cap per object still applies to the sample (3); the example makes one estimate, once.

## Gotchas
- `AssistantService` grew four collaborators: every `new AssistantService(...)` in the ITs passes them (record/constructor
  fan-out).
- `Question.offerRemember` and `AssistantView.sample/addedByCheck/taught` are new nullable fields: old stored questions
  read `false`.

## Owner's review, round 1 (2026-12-24)

1. **A catalog row with no price** (null / 0) never keeps the old work's price: `replaceLine` / `replaceQuestion` turn
   the position into «ціна за …?» (quantity kept when the unit is the same; another unit asks it first). The question
   offers «Запамʼятати ціну в каталозі» (`Pending.unpricedRow`), and the answer fills THAT row
   (`CatalogSyncRequest.PriceUpdate`). Tests `review1_aRowWithNoPrice…`, `review1_aQuestionResolvedByARowWithNoPrice…`.
2. **Undo after the answer**: a correction's question answered records the line it became (`Undo.withAddedItem`);
   «Скасувати» deletes it and puts back only the old line, the pair as before. Test `review2_…` (the works total).
3. **«≈» and «Не сказали, яка»** in `view()` only for names still in the estimate or asked, and (approximate) still at
   the market figure (`stillApproximate`, `stillThere`): gone after a replacement by his own row, back after undo.
   Test `review3_…`.
4. **«🎤 Записати» without recognition**: the cursor in the field and «Можна диктувати: натисніть 🎤 на клавіатурі»;
   `?mic=1` goes only once the outcome is known (listening, or not available / refused). `InboxPage.test.tsx`.
5. **The example by his trade**: tiles, painting / plaster, electrics, plumbing, else tiles (`AssistantService.Example`,
   PWA `exampleKind.ts` — the same rule, change both); names only from our library (`AssistantExampleLibraryTest`);
   the home card's example follows the same trade. No model call.
6. **«Не та робота? Натисніть на назву — запамʼятаю»** under «Що входить», until «Ваші слова» has a pair
   (`ASSISTANT_MEMORY_KEY`, refreshed after a correction and its undo). `AssistantMemory.test.tsx`.
7. **Counters**: `Composed.replaced/key` — a question resolved from the catalog and a line replaced by another unit (or
   by a row with no price) are ONE «replaced»; «Скасувати» returns the line as made, so nothing is counted; «Не треба»
   on a waiting correction: a question is nothing, a former line is deleted. Tests `review7_…`.
8. **`dismiss()`** also drops `build.words` from a run waiting for «which object». Test `review8_…`.
9. **PrivacyPage**: a price saved to the catalog is seen, changed and deleted in «Каталог»; the Anthropic item says the
   words by the lines are kept until the estimate is sent, at most 30 days.
10. **A remembered new work** is filed under the trade most of this estimate's lines carry (else his only trade).
    Test `review10_…`.

Each backend fix (1, 2, 3, 7, 8, 10) was undone one at a time and its test went red (mutation run).

## Owner's review, round 2 (2026-12-24)

1. **A line from the measurements** (room / measured elements) replaced into a question keeps its room, its catalog row
   (`catalogItemId` = the picked row) and — same unit, not typed by hand (`quantityManual`) — its measured elements, so
   the answer goes in through `appendMeasured` into the same room. `Restore` keeps room, `measurementRefs`,
   `quantityManual`, note, `noteVisible` and `sortOrder`; «Скасувати» puts the line back exactly (an update after the
   re-append). A told line without a room behaves as before. Tests `SketchEstimateIntegrationTest.anotherUnit_…`,
   `…aRowWithNoPrice_sameUnit_…`, `…undo_beforeAndAfterTheAnswer_…` (both fixes undone one at a time: red).
2. **«🎤 Записати», the microphone refused**: `start()` says «listening» before the browser answers, so `?mic=1` is
   already gone when `onerror not-allowed` arrives. A ref remembers the start came from «Записати»; `speech.blocked`
   then shows the hint and puts the cursor in the field. `InboxMicDenied.test.tsx` uses the REAL hook with a fake
   `SpeechRecognition` (onstart → onerror 'not-allowed' → onend) — a mocked hook cannot show this.

## Owner's review, round 3 (2026-12-24)

1. **A MATERIAL row on a line from the measurements** stays a material: `EstimateService.MeasuredLine` carries the
   item type (null = WORK, as every line the sketch plans) and `appendMeasured` writes it, so a replaced line's answer —
   from `replaceLine` or `replaceQuestion` — is a MATERIAL in its room, outside «Роботи». Test
   `SketchEstimateIntegrationTest.aMaterialRow_staysAMaterialInItsRoom_outOfTheWorksTotal` (red with the fix undone).
2. **«Голос» помічника** — the table is `docs/assistant-voice-texts.md`; applied after the owner's OK (below).

## Live run with the owner (2026-12-24) — **Migration:** V253

1. **The typical tile size** when he named none and has no history (`AssistantService.typicalSize`): walls → 300×600,
   floor → 600×600, unknown surface → 300×600; his catalog has no such row → the middle one by price (never the
   cheapest — that was the 200×200 of the live run). His history still wins. Test
   `AssistantServiceTest.noSizeSaid_noHistory_theUsualSizeForTheSurface_neverTheCheapest` (the library's sizes and prices).
2. **V253** moves «Затирання швів від 3 мм цементною сумішшю» from «Облицювання сходів» to «Затирання швів» in the
   library and in the masters' catalog rows still in the old section; estimates untouched. `GroutSectionMigrationTest`.
3. **Toasts above the bottom button**: the assistant's sticky bar (`Bottom`) reports its height (`lib/bottomBar.ts`),
   `ToastViewport` puts the toasts 12 px above it on a phone (desktop: top-right as before). `ToastAboveBar.test.tsx`;
   seen at 375 px.
4. **`money()`**: no-break spaces between the thousands and before ₴ (the client's message and the hints' details).
   `AssistantServiceTest.sums_keepTheirThousandsAndTheirHryvniaTogether_noBreakSpaces`.
5. **FORGOT says why** (`SecondEyeService.WHY`, one reason per rule): protect «щоб не зіпсувати підлогу під час
   робіт», primer «щоб плитка добре трималась», waterproof «ванна — мокра зона», grout «плитку кладете, а затирки
   нема», debris «є демонтаж — буде сміття», cleanup «клієнт чекає чисту кімнату».
   `AssistantMemoryIntegrationTest.live_aForgotHintSaysWhy_andAToldRunIsTeachable`.
6. **«Готово»**: «Складено й надіслано за 1 хв 35 с».
7. **Texts** from `docs/assistant-voice-texts.md` applied (uk + en, server: CHEAP / MISMATCH details, push and Telegram,
   `error.feature.unavailable` = «Доступно в плані {2}.», `error.limit.projects` without the untrue «видаліть
   непотрібний обʼєкт») with the owner's exceptions: month line «… перевірка додала {{sum}}», «Перевірка додала вам
   +{{sum}}», «Запамʼятав: …» (no «Моя помилка»), «Ціну надіслано!» kept, «Клієнт погодився» and «Завтра» kept (the three
   actions stay in one row at 375 px), assumed / assumedLine «натисніть на назву», «Поставте Majstr на …», «Що нового»:
   «Перевірка» added to `assistantSend`.
8. **«Не та робота?»** only when a line of the run carries his words (`AssistantView.teachable`): a sketch run or an
   example has nothing to teach from. `SketchEstimateIntegrationTest.aSketchRun_hasNoHeardWords_soNothingToTeach`,
   `AssistantMemory.test.tsx`.

## Owner's review after the live run (2026-12-24)

1. **A tie at the top of his history** (`typicalSize`): the surface's usual size if it is one of the tied ones (walls
   300×600, floor 600×600), else as before. `AssistantServiceTest.noSizeSaid_noHistory_theUsualSizeForTheSurface_neverTheCheapest`
   (300×600 ×1 + 600×600 ×1 → walls 300×600, floor 600×600; 300×900 ×3 + 300×600 ×1 → walls 300×900).
2. **A screen that throws** no longer shows React Router's «Unexpected Application Error»: every route sits under one
   pathless root whose `errorElement` is `RouteErrorScreen` — Sentry once (`boundary: router`), the app's own «Щось пішло
   не так» + «Оновити сторінку». `lazyPage` never throws into render (it reloads a stale chunk or renders its fallback),
   so it is untouched. PWA `RouteErrorScreen.test.tsx` (red without the `errorElement`).
3. **`nudges.agreed` = «Погоджено» / «Agreed»**: the three actions stay on one row at 360 and 375 px (measured).
