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
- The remaining eight trades have not been reviewed in this round.
