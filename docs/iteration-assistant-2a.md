# «Помічник», етап 2a — «Розкажи → Ціна → Клієнту» (V247, PWA 1.117.0)

- **Status:** ✅ code + tests + live check, NOT committed (owner's OK pending, the stage stops here).
- **Migration:** V247 — `assistant_session`; `estimates.text_sent_at`.
- **Next:** 2b — «Перевірка» («Друге око», FREE teaser, `Feature.SECOND_EYE`), the admin funnel.

## Goal (owner, 2026-12-22)

A master tells the job (voice or text) and gets a priced estimate and a message for the client, without learning
anything: one main button per screen, nothing blocks, nothing is added without his «Так», the model only reads the
words — prices, quantities and sums are code's.

## What it does

1. **Entry.** «Новий об'єкт»: «🎤 Розкажи — я заповню» on top, «✍️ Написати» under it, the form «або заповни сам»
   below (its button is now secondary). Inside an object: «Що далі?» → «🎤 Розказати — складу кошторис» first.
2. **Розкажи.** One big microphone (`useSpeechDictation`); where the browser cannot listen (the installed iPhone app)
   straight to the field with «натисни 🎤 на клавіатурі» — never a silent microphone. The words stay editable.
3. **Reading** (`AssistantExtractor`, flow DICTATION, its own prompt — the shipped dictation prompt is untouched): the
   object's name / address / client, the positions, and for each position the NAME of the master's own catalog row it
   is (`catalogName`) — the catalog names go in the user turn (his rows, narrowed by word stems past 700). Code then
   replaces the spoken name with that row's name only if it IS one of his rows, matches through the usual
   `DictationService.match` (now shared), with the majority trade as the tie-breaker.
4. **Price.** His catalog price → else `PriceHintService` («орієнтовно», listed under the total) → else a one-number
   question; a quantity not said → a one-number question; «Не треба» leaves the position out. Never a 0 ₴ line.
   The object (if new) and the estimate are made through `ProjectService.create` / `createForProject` — every FREE
   limit as anywhere; the lines through `appendItems`.
5. **Клієнту.** Text (built by the server from the estimate: sections with sums, «Разом роботи», «Матеріали окремо»,
   his name — client figures only, `ClientSafeName` on every name) or PDF; «Додати посилання для підпису» off by
   default. `navigator.share`, else copy. Text/PDF without a link → the estimate stays DRAFT and gets
   `text_sent_at` (owner, 2026-12-22); with the link → the share flow's own mark-sent (SENT).
6. **Готово.** «Ціну надіслано! Від першого слова — N хв N с», the object and the estimate.
7. **«Продовжити — крок N з 3»** on the home screen: the latest unsent run (30 days), «✕» puts it away.
8. **Waits, never dead ends.** FREE + unconfirmed email → «Підтверди пошту — лист уже надіслано» + «Надіслати ще
   раз», the words kept, the price made by itself once the email is confirmed. A limit (`PROJECT_LIMIT_REACHED` →
   the purchase sheet) or nothing heard keeps the words; «ще раз» is one tap. His words are cleared as soon as they
   became an estimate.

## Live check (2026-12-22, dev, real model)

«Садова 14, ванна 2×2, висота 2,5 — зняти плитку, плитка на стіни й підлогу, інсталяція, прибирання»:
- **First version: 0 ₴, 5 questions** — colloquial phrases («зняти стару плитку») do not reach his rows («Демонтаж
  плитки») by word similarity. Hence step 3 (the model points at his row names).
- **After:** walls 20 m² + floor 4 m² → «Укладання плитки 300х600» at his 950 ₴ = 22 800 ₴; «Демонтаж плитки»,
  «Монтаж інсталяції для унітазу», «Прибирання…» matched, their quantities asked (not said) → 31 100 ₴; the text,
  the link (→ SENT), «Готово» 2 хв 54 с. Kitchen: «фартух 3 на 0,6» → 1,8 m² = 1 710 ₴; «розетки» asked for a price
  (no electrical trade in his catalog — no invented figure).
- **Cost:** one run with the catalog ≈ 6 650 input + 1 080 output tokens, Sonnet 5.5 = **$0.024 (≈ 1 ₴)**, 7.7 s
  (`ai_call`, stage 1 — the accounting works live).

## Analytics

The server records every run's steps and times (`assistant_session`); PostHog gets only what it does not:
`assistant_opened {entry}`, `assistant_input {mode}`, `assistant_shared {format, link, via}` — no words, sums or
names. The admin funnel (started → priced → sent, median time) comes in 2b from `assistant_session`.

## Not in 2a (said so, not hidden)

- «Перевірка» / «Друге око» — 2b (the step header has 3 steps until then).
- «Картинка» format — only Текст and PDF.
- The client's name heard («клієнт Іван») is not saved as a client yet — creating a client record from one word risks
  duplicates; the master adds the client on the object.
- No «typical» quantity is pre-filled for a position whose quantity was not said (e.g. tile removal) — it is asked.

## Tests

Backend: `AssistantIntegrationTest` (his price → market «орієнтовно» → question, never 0 ₴; answer / skip; text sent →
DRAFT + `text_sent_at` + home card gone; unconfirmed email waits with the words kept, then runs; the FREE object cap
keeps the words; nothing heard; a foreign run / object refused), `AssistantServiceTest` (the client message incl.
`[+15%]` stripped, only his rows can be pointed at, trade tie-breaker, catalog narrowing), the IDOR matrix (7 routes).
PWA: `Assistant.test.tsx` (10: field without a microphone, project id passed, email wait and auto-resume, a question
answered, «Далі», copy → TEXT, link → mark-sent + LINK, the home card and its «✕»).

## UI check

375 px: «Новий об'єкт», «Розкажи» (microphone, typing), «Ціна» (questions, sections), «Клієнту» (text, link + the
phone reminder sheet), «Готово», the home card, «Що далі?» in an object. 1536 px: «Ціна» (one centred column).
Fixed on the way: the bottom bar floated mid-screen on a short page (now pinned), a field that remounted on every
letter (the screen shell moved out of the step).

## Owner's fixes, part 1 (2026-12-23, V251, not committed)

- **An object he did not ask for.** `run` made a new object whenever the run had none. Now a heard address / name that
  is one of his live objects (not the sample, not cancelled or completed — `ProjectMatch`, code's match: every house
  number said and a street word; without a number two place words; room words count for nothing) stops the run at
  «Куди додати кошторис?» — «Додати в «…»» / «Ні, новий обʼєкт» (`POST …/{id}/project`), with nothing made and no FREE
  slot used until he answers; the words are not read again (what was priced waits in `questions.build`). A view-only
  object is offered marked «Лише перегляд — сюди кошторис не додати» (choosing it ends in the object's own
  «Розблокувати» line). A fresh start offers «Новий обʼєкт / У наявний» (his live objects → `?project=`).
- **The run of another attempt.** `failed()` opened the newest TELL run of any object. Now the phone makes the run's
  id (`AssistantStartRequest.id`), the start is idempotent under it (someone else's id → 404), and after an error
  exactly that run is read back; none on the server → the words stay in the field.
- **Two objects from one tap.** A run is claimed atomically before the model is called (`assistant_session
  .claimed_until`, V251, 3 min); a second request only shows it (`busy`, the page looks again every 2 s). A retry after
  a partial failure goes on with the object and the estimate already made, and an estimate that already has lines is
  not filled twice.
- **`?project=`** never shows «Новий обʼєкт» — also while the object loads or fails («Обʼєкт»).
- **Positions without a number** fell out of the price silently on «Далі — перевірити»; now a sheet «Без числа: …
  Ці роботи не ввійдуть у ціну» — «Повернутись» / «Далі без них».

Tests: `AssistantProjectChoiceIntegrationTest` (6), `ProjectMatchTest` (2), the IDOR matrix (+1), PWA
`AssistantFixes.test.tsx` (9); every one shown to fail with its fix undone (backend: 4 mutations, PWA: 5).

## Owner's corrections after block A (2026-12-24, not committed)

- **The attempt after a dropped connection** — `AssistantPage.failed()` reads back THIS attempt's run and opens it at
  any step (a run past «Розкажіть» is simply opened, with no error: nothing failed on the server). The attempt id is
  kept while the words and the object are the same, so a retry after a dropped connection goes with the same id; other
  words — a new id; a run opened (or kept at «Розкажіть») — the next submit is a new attempt. Tests:
  `AssistantFixes.test.tsx` (start failed but the server priced it → the run opens, no error; start and its read-back
  failed → the same words go with the same id, other words with a new one).
- **«ви»** — `assistant.*`, `nudges.*`, `proPlus.*` speak to the master as «ви», like the rest of the app (44 texts;
  «я» of the assistant stays; texts for the client untouched). The server's own «Помічник» texts were already
  impersonal; «у тебе» in «Дешевше за ринок» became «у вас» in block A.

## Owner's review, round 3 (2026-12-24, not committed)

- **«Клієнту» → PDF under the CSP** — `SendStep.choosePdf` made the share sheet's File by `fetch(blob:…)`, which the
  enforced policy's connect-src refuses (blob: is deliberately not in it): the PDF tab fell back to text. Now
  `estimatesApi.fetchPdf` also returns the Blob itself and the File is made from it. Test: `e2e-offline/csp.spec.ts`
  (the production build under the policy from `_headers`, API mocked: «Клієнту» → PDF → the share button enabled, no
  violation; red with the old code); `AssistantReview.test.tsx` fails if `fetch` is called.
- **«Продовжити» only for a run with something left** — `AssistantService.open()` skips a run whose estimate is no longer
  an unsent DRAFT (SENT / SIGNED / `text_sent_at`) or whose object is completed or cancelled: an estimate sent from the
  editor leaves no card. `AssistantReviewFixesIntegrationTest.sentFromTheEditor_orTheObjectClosed_noResumeCard`.
- **The privacy policy** names «Помічник»: the words and the catalog's position names go to Anthropic; the words are kept
  until the estimate is made and no longer than 30 days (`AssistantCleanupJob`).
- **«Новий об'єкт»** — no PRO+ tile or sheet here (the tariffs' card stays); «Написати» across the whole width.
  `NewObjectPage.test.tsx`. «Що нового» 1.117.0 (assistantTell, assistantSketch) on «ви», the button named as in the
  app — «Розкажіть — я заповню».
