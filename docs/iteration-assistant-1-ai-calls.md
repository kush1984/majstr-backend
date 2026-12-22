# «Помічник», етап 1 — what every model call costs (V245, admin «🤖 ШІ-виклики»)

- **Status:** ✅ shipped 2026-12-22 (owner's OK for stage 1: admin only, commit + push when green).
- **Migrations:** V245 — `ai_call`, `ai_model_price`, `ai_settings` (USD → UAH, default 42); V246 — the official
  list prices (Anthropic and OpenAI pricing pages, read 2026-12-22).
- **Next:** stage 2 — the assistant (voice/text → price → «Друге око» → client), docs/iteration-assistant-2-*.md.

## Goal (owner, 2026-12-22)

Before the assistant multiplies model calls: know what each call costs, whose bill it is, and which masters
cost more in AI than they pay. Counters only — never a text, photo or audio.

## Flows found (code defaults, `application.yml`; Railway may override with `AI_FLOW_*`)

| Flow | Job | provider:model |
|---|---|---|
| ESTIMATE | estimate import (Excel/photo) | anthropic: default (`ANTHROPIC_MODEL` = claude-sonnet-5-5) |
| RECEIPT | receipt → lines | anthropic:claude-sonnet-5-5 |
| ACT_RECEIPT | receipt → date + total | anthropic:claude-haiku-5-5 |
| PAYMENT_RECEIPT | the client's «Я оплатив» receipt | anthropic:claude-haiku-5-5 |
| SKETCH | sketch → measurements (2 reads) | anthropic:claude-opus-5-5 |
| ELECTRICAL | points off a plan | anthropic: default |
| PROJECT_DOCS | design documentation (up to 5 passes) | anthropic: default |
| TRIAGE | sheet titles | anthropic:claude-haiku-5-5 |
| DICTATION | text / dictation → positions | anthropic:claude-sonnet-5-5 |
| INBOX | bot message → record | anthropic:claude-sonnet-5-5 |
| VOICE | bot voice → text (`SpeechToText`) | openai:gpt-4o-mini-transcribe |

**No Gemini anywhere** — only Anthropic and OpenAI, URLs hard-coded; the owner keeps it so (2026-12-22). The «Flash
price ×2 from 1.01.2027» concern is MasterSmeta's (their pricing page lists Gemini models), not ours.
`service/album` (not exposed) is not counted.

## How it is recorded

- **One door:** `AiCallRecorder.record(Call)` — its own transaction (REQUIRES_NEW) AFTER the HTTP call returned,
  fail-soft (`BackgroundErrors.capture("ai-call-record", e)`): a failed write never fails the call.
- **Where:** `AiExtractors.forFlow(flow)` returns the `Budgeted` decorator every flow already went through; it
  now times the call and writes one row for every outcome — OK (usage from the response), ERROR, TIMEOUT
  (a timeout anywhere in the cause chain), REFUSED_BY_BUDGET (the hourly `AiFlowBudget` ceiling — a global
  safety valve, not a per-master limit). `SpeechToText` writes its own row (flow VOICE, audio seconds or tokens).
- **Usage:** `JsonExtractor.requestReply` (default: no usage); Anthropic and OpenAI return `AiUsage` read from
  `usage` — input tokens are the UNcached ones on both (OpenAI's `input_tokens` include `cached_tokens`, reduced),
  cache read and cache write separately. Retries: `AiHttp.retriesOfLastCall()` (per thread).
- **Whose bill:** `AiCallContext` — the signed-in master by default (SecurityContext); the client portal
  (`PaymentNoticeService.submit`, the owner of the object, actor CLIENT) and the bot (`InboxService.parse`, the
  chat's owner, actor BOT) open a context. A call with nobody is still recorded (SYSTEM, no user).
- **Cost:** `cost_usd` = tokens × the price row valid at that moment (`ai_model_price`, per 1M tokens; audio per
  minute), the row kept as `price_snapshot`. No price for the model → `cost_usd` NULL, and the screen says so.
  V246 seeds the official list prices (owner's ask, 2026-12-22), USD per 1M tokens: Sonnet 5.5 2 / 10, cache hit
  0.10, 5-min write 2.50; Opus 5.5 4 / 20 / 0.20 / 5; Haiku 5.5 (prompts ≤ 100K) 0.10 / 0.50 / 0.01 / 0.125;
  gpt-4o-mini-transcribe 3.00 audio in / 5.00 out (≈ $0.003/min). `gpt-5.6` gets no row — the OpenAI page lists only
  -sol / -terra / -luna; it runs only if a flow is switched to openai. Later prices: a new row in the admin.

## Admin «🤖 ШІ-виклики»

Period 7 / 30 / 90; totals (₴ at the admin rate, $, calls, errors, ceiling refusals, calls without a price + which
models); a bar per Kyiv day (₴ and calls); by flow; by model (a group whose model has no price reads «немає ціни»,
not 0); masters (`role = USER` only): plan now, calls, ₴ AI, paid in the period (`payments` SUCCESS by `paid_at`),
the difference, a red row when AI > paid; a click lists his calls (counters only); the price list + «Додати ціну»;
the rate. Endpoints `GET /api/admin/ai-calls/summary|masters|masters/{id}|prices`, `POST …/prices`,
`PUT …/settings` — ROLE_ADMIN by path.

## Tests

`AiCallAccountingTest` (one row per outcome, whose bill, images, usage parsing for both providers + voice, the cost
formula, provider/model split incl. an unconfigured flow); `AiCallIntegrationTest` (price of the day vs a future
price, no price → NULL, a real flow call on the context's bill, masters only + paid vs cost + red flag, a price is
a new row / duplicate refused, the table's columns are counters only, 401 / 403 / 200). Contract snapshot:
`AiModelPriceRequest`, `AiSettingsRequest` (copied to the PWA).

## UI check

1536 px: totals, chart, by flow, by model, masters (red rows), a master's calls, price list + form — on sample rows
in the dev database (removed afterwards). 375 px: the admin scrolls sideways like every other admin panel (the
dashboard too, 563 px) — the admin is a desktop screen; not changed here.

## Data checked with the owner (prod, 2026-12-22)

- New masters in 30 days with an unconfirmed email: **3 of 17** → the verified-email rule stays; stage 2 shows
  «Підтверди пошту — лист уже надіслано» and runs the kept text after confirmation.
- «Додаткові роботи» in acts: **12 lines, 5 masters, 9 distinct names** → too few for «Схоже, забув» statistics;
  stage 2 v1 uses our bundles and rules only (open-questions).

## Gotchas

- A provider name of an unconfigured flow is «unconfigured (…'anthropic:x'…)» — split it as `unconfigured / none`,
  or the provider column (20) overflows and the row is lost.
- `AiExtractors` and `SpeechToText` keep their old constructors for unit tests (no recording); Spring uses the
  `@Autowired` one with the recorder.
