# «Калькулятор бетону» and «Калькулятор газоблоку» (public pages, PWA 1.114.0)

- **Status:** ✅ pushed 2026-12-21 — backend `1333e03`, PWA `303c848`.
- **Migration:** none. **Backend:** `PublicMaterialCalculatorService` (+ `CONCRETE`, `GAS_BLOCK`),
  `PublicMaterialCalcRequest` (`concrete`, `masonry`; `area` no longer `@NotNull` — required per calculator in the
  service), `PublicMaterialCalcResponse.geometry`, `CalculatorObjectService` (names, SECTION carried).
  **PWA:** `kalkulyator-betonu.html`, `kalkulyator-gazobloku.html`, `calcPage.ts`, `calcShare.ts`, `calcCarry.ts`,
  snapshot cases, plugin, sitemap, `sw.ts`, llms.txt, footers, OG cards.
- **Deploy order:** backend first — the pages ask the new calculators, and `npm run seo:check` against prod fails
  until it is there.

## Goal (owner, 2026-12-21)

Keyword Planner: «калькулятор бетону» and «калькулятор газоблоку» — 100–1 000 searches/month each. Two pages
like the existing ones, through the white list, no figure by hand; first: does `MaterialCalculatorService`
count these already, and what is missing.

## Point 1 — what the norms already had (read before coding)

- **Concrete:** «Бетонування фундаменту з міксера (приймання, вібрування)», «Влаштування фундаментної плити»,
  «Облаштування фундаменту» — m³ of ready-mix + the norm's own 1,5 % (V227). On site: «Приготування бетонного
  розчину для фундаменту» — cement, sand, crushed stone per m³. «Монолітний стрічковий фундамент» and «Монолітний
  фундамент під колони» (V224) carry NO norm.
- **Blocks:** walls 200 / 300 mm per m³ (0,99 m³ of blocks + 25 kg glue per m³); partitions per m² × mm (≤ 150 mm,
  the THICKNESS bound); the first course on mortar per м.п. × the wall's thickness (SECTION). No block size
  anywhere (m³ only); masonry reinforcement deliberately UNNORMED (ruling 2026-10-13).

## Owner's decisions (2026-12-21)

1. Rebar is NOT counted and NOT asked; under the result: «Арматура — за проєктом фундаменту, цей калькулятор її
   не рахує».
2. Masonry reinforcement — same: «Армування кладки — за проєктом або інструкцією виробника блоків; тут не
   рахується». No norm without a checked source.
3. Thicknesses 75 / 100 / 150 (partitions), 200, 250, 300, 375, 400 + «Інша»; block 600×200, 625×200, 600×250,
   625×250 + «Інший». Blocks from the walls' area minus openings and the block's size, plus the allowance.

## What shipped

- **Concrete** (one position for every shape — it says what it is: receiving, placing, vibrating; rebar and
  formwork separate): STRIP = L × W × H, SLAB = L × W × thickness, POSTS = count × (π/4·d² or a²) × depth.
  Ready-mix → «Бетонування фундаменту з міксера…», on site → «Приготування бетонного розчину для фундаменту»
  (+ 10 %, the page's allowance).
- **Blocks:** area = length × height − openings (400 when the openings exceed it). ≤ 150 mm → the partition
  position by area (до / від 50 м²) with the THICKNESS; thicker → the wall position per m³; 200 and 300 are the
  library's, any other thickness is counted by the same per-m³ norm and carried to an object under its own name
  («…375 мм»), which lands in the description. First course (ticked by default) → its position, SECTION = the
  thickness in metres. **Pieces** = ⌈ block m³ from the norm × (1 + allowance) ÷ one block's m³ ⌉ — never from the
  m³ rounded up for buying.
- `geometry` in the response: `area`, `volume`, `blocks`. The pages show it first, then the purchase lines and
  the honest «не рахуємо» line.
- Share link: the nested sizes are spelled flat (`calcShare.ts`); a thickness / block size not in the list
  opens as «Інша» with its figure. Carry: CONCRETE / GAS_BLOCK tick BUILDER.
- SEO: titles/H1 for «калькулятор бетону» / «калькулятор газоблоку», four FAQ each, FAQPage JSON-LD word for
  word as on the page (`seoPages.test.ts` now checks every page's FAQ claim against its visible FAQ); 5 + 4
  typical cases in `calc-snapshot.json` (geometry stored too); footers of all public pages, the landing footer,
  sitemap, `NAVIGATION_DENYLIST`, llms.txt, two OG cards. `_redirects` needs nothing: a static page is served
  before the rules (no calculator is listed there).

## Divergences found in the norms (told to the owner, not changed)

- **Partition blocks are 1,00 m³ per m³, walls 0,99.** V151 wrote 0,00099 per mm into `qty_per_unit
  numeric(15,4)`, which kept 0,0010.
- **Ready-mix and blocks are bought in whole m³** (no package → `setScale(0, CEILING)`): 14,29 m³ of concrete
  reads «15 м³». The pages say so; the pieces come from the exact m³.
- **No library position for a 250 / 375 / 400 mm wall** — the figure is right, the object gets the line in its
  description, not in the estimate or the shopping list.
- The blocks' allowance is the general 10 % (the norm has none of its own, V227).

## Tests

Backend: `ConcreteAndBlockCalculatorIntegrationTest` (volumes, 1,5 %, no rebar, site mix per m³, posts round /
square, pieces from the allowance-grown m³, partition per m² × mm, 375 mm carried by name, first course SECTION,
positions still shipped, 400s in Ukrainian, the old pages still need an area); `CalculatorObjectIntegrationTest`
(concrete and a block wall + first course: list = page; 375 mm → description). PWA: `seoPages.test.ts`,
`redirects.test.ts`, `calcShare.test.ts`, `calcCarry.test.ts`. UI: 375 / 1536 px — form, «Інший» block size,
posts, result, bottom with the sticky bar; a shared link with 120 mm / 590×240 reopens on the result.

## Next (open-questions)

Rebar by geometry; masonry reinforcement from the master's own «every N-th course, M bars»; wall positions for
250 / 375 / 400 mm (data migration — preview first).
