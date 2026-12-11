# Market price review 2026-12 (TILING, FLOORING) — V240

**Source:** `C:\Work\prompts\price-review-2026-12\report-TILING.md` and `report-FLOORING.md` (outside
the repo). Each figure has its sources there: URL, figure and date. The main sources are rabotniki.ua
(recalculated 10.12.2026), rbk-alba.com (19.10.2026), plitochnik.kiev.ua, podkluch.com.ua (Lviv),
budver.com and kabanchik.ua. Work-only prices.

The owner's ruling, 2026-12-10, was «беремо все», plus four answers listed below. The other eight
trades (BUILDER, DRYWALL, PAINTER, ELECTRICAL, PLUMBING, DEMOLITION, METAL, CLIMATE) have **not**
been reviewed in this round.

## Summary

| | count |
|---|---|
| Library prices changed | 85 — TILING 52, FLOORING 32, BUILDER 1 (self-levelling, one price for one job) |
| Unit changes | 3 — damper tape M2 → м.п. (FLOORING, BUILDER), «Облицювання плиткою короба» M2 → м.п. (TILING) |
| Duplicate merged | 1 — «Наливна підлога — вирівнювальний шар 10–50 мм» → «Вирівнювання підлоги самовирівнюючим розчином» |
| Removed from the library | 3 TILING: «Гарантійний повторний виїзд», «…кріплення для раковини (зварювання, фарбування)», «Комплексне будівництво басейну» |

On the dev database the migration wrote 3 586 PRICE_DRIFT notices.

## Drift found

- **TILING:** basic laying is 8–15 % below the market. Large formats were already at the market.
  Specialty rows were 30–100 % too cheap (nosing, stairs, stone, mosaic, plank tile, 300х900,
  1000х1000), which looks like a library error rather than drift. The call-out visits were about
  twice the market (1185 / 1109 → 500).
- **FLOORING:** the median is +5 %, and the main rows are within ±10 %. There are point fixes only,
  the largest being concealed skirting 226 → 400.

## Owner answers

1. «Замір приміщення та схема розкладки плитки» 0 → 500. «Гарантійний повторний виїзд» and the sink
   bracket are removed («як треба то додадуть собі»).
2. The pool «під ключ» is removed.
3. Damper tape and the tiled box move to м.п. The box is priced at 1100 per м.п. (rabotniki
   1133–1145, rbk-alba 1000).
4. One job gets one price. Self-levelling is 320 everywhere (TILING, FLOORING, BUILDER), and the
   FLOORING duplicate is merged. Screed grinding is 230 in TILING and FLOORING.

## Shape

- **Prices:** V176's shape, matched by trade. The library row moves. A master's LIBRARY copy that
  still carries our old number (and is not `own_price`) gets a PRICE_DRIFT notice. There is **one
  notice per master and name**, because `acceptUpdateNotice` moves every LIBRARY row of that name
  in any trade. Self-levelling moves 300 → 320 in both FLOORING and BUILDER, so a master with both
  gets one notice.
- **Unit changes:** V176 part 3, with the trade added to every `catalog_items` match (V220).
  - Norms are exact, not guessed. Damper tape per м.п. is QUANTITY (the line is the perimeter), with
    the same 1,05 m per metre.
  - The box per м.п. is V131's SECTION basis: the tiled m² is the розгортка, which is asked per
    position. It keeps the same adhesive 5,2 kg/m² and grout 0,3 per m².
  - The old M2 norms stay for estimates already written in m².
- **Duplicate:** V167's shape. The survivor is the row the default bundles use. Its own 5 mm
  suggested thickness now answers in the «Наливна підлога» bundle (the loser suggested 20 mm). The
  thickness is asked anyway.
- **Removals:** the library row only. Masters' copies and estimate lines are untouched, and no
  default bundle carried any of them. PAINTER keeps its own «Гарантійний повторний виїзд».
- **Preconditions** warn and skip; they never refuse (V176's production lesson).

## Tests moved

- `SeedCatalogInvariantsIntegrationTest`: TILING zero-priced rows 4 → 1 («Укладання плитки поверх
  теплої підлоги» remains).
- `FlooringNormsOnLiveDataIntegrationTest`: FLOORING row count −1; the damper tape norm is checked per
  unit.
- `FlooringCatalogReviewOnLiveDataIntegrationTest`: «Ґрунтування основи підлоги» is now 43.
- `BuilderNormsOnLiveDataIntegrationTest`: the tradeless screed norms are counted in M2, because the
  tape now has an м.п. twin.
- `SampleProjectIntegrationTest`: the FLOORING training sample («Приклад: ламінат у кімнаті 15 м²»)
  now bills the damper tape as 16 м.п. (`SampleObjects`). It is the room's perimeter, the same
  figure as the skirting demolition. Samples that already exist are not touched.

## Left open

- The public screed calculator (`PublicMaterialCalculatorService`) still names the tape as an M2 line
  and reads the M2 PERIMETER norm, which V240 keeps, so it works unchanged.
- Three primings still carry three prices for one job: «Ґрунтування основи підлоги» 43,
  «…під стяжку» 40, «…під епоксидну підлогу» 90. This is listed in the FLOORING report, but the
  owner was not asked about it.
- ~~The remaining eight trades have not been reviewed in this round.~~ Done in V241, below.

---

# V241 — the other nine trades (2026-12-11)

**Source:** `report-<TRADE>.md` for BUILDER, PAINTER, DRYWALL, ELECTRICAL, CLIMATE, PLUMBING,
DOORS_WINDOWS, DEMOLITION and METAL, collected in `v241-prices.csv` (440 rows) and `SUMMARY.md`.
Each row was checked against a library built by the migrations up to V240 (Flyway into an empty
database, the order prod applies them): all 440 were found, at the expected old price.

**Do not read the library off the dev database.** It is migrated `out-of-order` and differed from the
migrations' own result in two V240 FLOORING figures (терасна дошка 650 vs 680, плівкова ізоляція під
стяжку 60 vs 70). The first V241 draft was built from dev and failed its own one-price check on a
fresh database.

## Owner rulings, 2026-12-11

1. All 440 proposed prices.
2. «Прибирання приміщення після робіт» is the crew's rough cleanup, so 40 → **60**, not the reports'
   120, which is a cleaning company's price. It applies in every trade that carries the name. PAINTER's
   0 ₴ row stays at 0, because the zero-priced organizational positions are their own open question.
3. **One job, one price.** In 18 cases the file gave one name different prices in different trades
   (for example короїд 340 / 420, демонтаж ванни 700 / 630). In 19 more it repriced a name in one
   trade and left another trade's row at a different figure. «Оновити мою ціну» moves every LIBRARY
   row of a name in the master's catalog, whatever the trade (`acceptUpdateNotice`), so differing
   library prices would collapse into whichever one he was notified about. The rule: where TILING or
   FLOORING carries the name, its V240 figure stands (9 names, approved the day before); otherwise
   the mean of this review's figures, to 5 ₴ (10 ₴ from 200 ₴). 36 names in all. Part 0 of the
   migration then brings any other trade the LIVE library files such a name under to the same
   price, so a library that differs from the migrations' result cannot fail the one-price check.
4. Duplicates with different prices and wrong units (SUMMARY groups 2–3) are **not** in V241. They
   get a separate before→after review.

## Summary

| | count |
|---|---|
| Library prices changed | 451: BUILDER 99, PAINTER 91, PLUMBING 74, DEMOLITION 52, ELECTRICAL 43, DRYWALL 35, METAL 27, DOORS_WINDOWS 17, CLIMATE 11, TILING 1, FLOORING 1 (the last two are «Прибирання») |
| Up / down in the file | 330 / 110. 169 rows move by more than 15 % |
| Largest | PAINTER «Монтаж на стелю пластикової вагонки» 80 → 420, «Облицювання фасаду клінкерною плиткою» 250 → 1120 (one price), DEMOLITION «Демонтаж цегляної кладки» 400 → 1400 per m³ |

Dry runs (BEGIN … ROLLBACK) raised no warning. On a fresh database: 451 prices. On the dev database:
453 prices (part 0 aligned its two diverging FLOORING rows) and 4 603 PRICE_DRIFT notices.

## Shape

Part 0 (new): the list may not give one name two prices, then other trades carrying the name are
added at the same price. Then V240's parts 0 and 1, and one more self-check: every name V241 prices
carries one figure in all its trades.

## Tests moved (V241)

- `DoorsWindowsAndClimateTradesIntegrationTest`: V224's pinned figures now V241's — interior doors
  2200 → 2800, the 7–12 тис. BTU air conditioner 6800 → 7100, brick walls 1,5 / 2 цегли 270 → 400 and
  300 → 530 (they now grow with thickness).
- `PriceHintIntegrationTest`, `RegionalCatalogPriceIntegrationTest`: «Монтаж мауерлату» in the library
  is 190, not 170.

---

# V242 — duplicates and wrong units (2026-12-11)

**Source:** `SUMMARY.md` groups 2–3. The table was read off a fresh database migrated up to V241,
because V241 had already evened out most of the duplicate pairs' prices. The owner approved a
before → after table, with three answers:

1. The groups were approved as proposed.
2. Three film rows. «Гідроізоляція плівкова» (BUILDER) merges into «Плівкова ізоляція під стяжку»
   (70). TILING keeps its own «Гідроізоляція плівкова» row, so that wording is not recorded as renamed:
   `catalog_renamed_position` is not per trade. «Гідроізоляція плівкою» (foundation) stays a job of
   its own, at 220 → 120, because no source carried 220.
3. «Обв'язка радіатора» is billed per radiator, at 700 ₴ (the market's «Підключення батареї» is
   681–687).

## What changed

| | |
|---|---|
| Merged (V167's shape) | мауерлату → маурлата (190); Настил з фанери або ОСП по кроквах → Монтаж суцільного настилу з ОСБ на покрівлю (210); Обмазувальна … бітумною мастикою (1 шар) → Гідроізоляція фундаменту мастикою (155); Установка диммера → Установка діммера (світлорегулятора) (300); Влаштування арки з ГКЛ → Монтаж арки з гіпсокартону (1450); Монтаж другого рівня стелі з ГКЛ (прямі / криволінійні елементи) → Перепад рівня стелі з ГКЛ (прямий / радіусний) (575 / 690); Ґрунтування основи підлоги → Ґрунтування основи під стяжку (40 → 43); Гідроізоляція плівкова → Плівкова ізоляція під стяжку (BUILDER only) |
| Unit changes (V240's shape) | Обшивка інсталяції в т.ч. отвори PIECE → M2, 2000 → 2500; Встановлення лиштви (комплект) SET → PIECE, 250 → 240, now «Встановлення лиштви»; Монтаж дерев'яних віконних блоків M2 → PIECE, 700 → 1150; Монтаж гвинтових паль м.п. → PIECE, 240 → 1700; Обв'язка радіатора (за точку; радіатор = 2 точки) POINT → PIECE, 750 → 700, now «Обв'язка радіатора» |
| Reworded | The two rows whose names stated the old unit. The wording follows the unit, and the old → new name is recorded in `catalog_renamed_position` |
| Removed | «Армування кладки (сіткою, арматурою)» per м.п. (BUILDER; the M2 row stays and is the one the bundles use); «Монтаж вентиляції» per м.п. (CLIMATE, PLUMBING; too general, and the duct positions are separate rows) |
| Left alone | «Ґрунтування основи під епоксидну підлогу» (90, a different primer); the shadow profile (DRYWALL installs it, PAINTER finishes it); PAINTER's 0 ₴ «Винесення та вивезення будівельного сміття» (the zero-priced organizational positions question) |

None of the unit-changed rows has a material norm, and no default bundle line carries a quantity, so
the bundle lines only change unit and name. Dry runs raised no warning: on a fresh database, 7 prices,
5 unit changes, 9 merges and 3 removals; on the dev database the same, plus 15 notices.

## Tests moved (V242)

- `SeedCatalogInvariantsIntegrationTest`: `KNOWN_LEGACY_DUPLICATES` is empty. The BUILDER pair it
  listed is gone.
- `FlooringCatalogReviewOnLiveDataIntegrationTest`: the primer at 43 is «…під стяжку» now, and the
  old wording is no longer in the library.
- `BuilderNormsOnLiveDataIntegrationTest`: 103 → 102 normed BUILDER positions, and «гідроізоляція
  плівкова» is no longer shared with BUILDER.
- `FlooringNormsOnLiveDataIntegrationTest`: FLOORING row count −1.
- `DoorsWindowsAndClimateTradesIntegrationTest`: CLIMATE 23 → 22 rows («Монтаж вентиляції» out).
- `PriceHintIntegrationTest`, `RegionalCatalogPriceIntegrationTest`: they used «Монтаж мауерлату» as a
  real library row, and now use «Монтаж маурлата». One fixture had put an oblast median under the old
  key. After V242 the weekly run folds that wording into the new one, so such a row no longer occurs.

## Still open

`SUMMARY.md` group 5 (sources disagree): ІЧ-плівка, swing gates (per m² vs per gate), steel
structures by the kg, screw piles, the balcony block. Each one waits for a master.

