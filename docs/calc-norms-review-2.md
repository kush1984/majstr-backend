# Calculator norms review, step 2 — stage 1 table (2026-12-25)

**Status:** stage 1 agreed by the owner 2026-12-25 with corrections (below); stage 2 built and reviewed — V254.
Queue: open-questions «Calculator review 2026-11: what is queued» (step 1 = V227,
[iteration-calculator-review-2026-11.md](iteration-calculator-review-2026-11.md)).

**The rule (owner):** a figure changes only with **two independent sources** (manufacturers' technical sheets or
ДСТУ/ДБН). Fewer than two — «не підтверджено», the figure stays. Library norms only (`material_norm.owner_id IS
NULL`); masters' own norms are never touched.

**Grout formula** (manufacturers' own): kg/m² = (A + B) / (A × B) × tile thickness × joint width × density, A and B
the tile's sides in mm, thickness and joint in mm. Mapei prints the density factor 1.6, Atlas 1.65.

**The joint a norm assumes** (`MaterialCalculatorService.coefficient`): `baseline_param` when set, else the shipped
2.5 mm (`DEFAULT_TILE_JOINT_MM`); a master's `TILE_JOINT_MM` habit rescales it linearly, except a norm written for a
joint ≥ 5 mm (`WIDE_JOINT_MM`), which is never rescaled.

**«Catalogs» column:** distinct masters whose catalog holds a row of that name — counted on the LOCAL dev database
(249 test users), not prod; prod has no access from here. Query for prod at the end.

---

## 1. Proposed changes (migration V254, library norms only)

| Work | Material | Now | Should be | Calculation | Sources | 20 m²: before → after | Catalogs (local) |
|---|---|---|---|---|---|---|---|
| Mosaic, 5 positions: «укладання мозаїки», «облицювання мозаїкою обсягів», «облицювання мозаїкою (великі обсяги)», «облицювання радіусних поверхонь мозаїкою», «ремонт облицювання з мозаїки» | Затирка для швів цементна | 0.6 kg/m² (joint 2.5 mm, `baseline_param` NULL) | **1.3 kg/m², `baseline_param` = 2 mm; the master's joint habit does not rescale it** | 20×20×4, joint 2: 0.1 × 4 × 2 × 1.6 = 1.28; 25×25×4, joint 2: 0.08 × 4 × 2 × 1.6 = 1.02 | [1] Mapei, printed table: 20×20×4 at joint 2 = 1.3; [19] Sika CleanGrout (05.2021): glass mosaic 2×2×0.4 cm, joint 2 mm = 1300 g/m². **Against:** [7] Ceresit CE 40 prints ≈ 0.6 for 2×2 / 2 mm, and [2] Atlas's own example 2×2 cm / joint 2 / depth 2 mm = 0.65 — both a SHALLOW joint. 1.3 is the full joint depth; the error, if any, is on the high side | 12 → 26 kg | 108–110 per position (one key has 0) |
| «Укладання клінкерної підлогової плитки» | Затирка для швів цементна, joint 10 mm (`baseline_param` 10) | 0.8 | **2.1** — one figure, erring high | 240×115×10, joint 10: 355 / 27 600 × 10 × 10 × 1.6 = 2.06; 300×300×10, joint 10: 600 / 90 000 × 100 × 1.6 = 1.07 | [1] Mapei: formula 2.06 (computed); printed row 120×240×12 at 10 = 2.4; [2] Atlas: formula 2.12 (computed). For 300×300×10 both give 1.1 (Mapei printed 1.1) | 16 → 42 kg | 108 |
| «Укладання керамограніту на вулиці» (20 mm slab) | Затирка для швів цементна, joint 3 mm (`baseline_param` 3) | 0.2 | **0.33** | 600×600×20, joint 3: 1 200 / 360 000 × 20 × 3 × 1.6 = 0.32; Atlas (× 1.65) 0.33 | [1] Mapei, formula (computed); [2] Atlas, formula (computed) | 4 → 6.6 kg | 108 |
| «Штукатурка фасаду цементно-вапняна по сітці» | **+ Сітка скловолоконна штукатурна** (new companion row; the material exists) | — | **1.1 m²/m²** | 10 cm overlap on a 110 cm roll | [3] Ceresit CT 325 (UA sheet, read in full): «приблизно 1,1 м/м²», overlap ≥ 10 cm; [4] Baumit Armierungsgewebe: ca. 1.1 m²/m² (+ ~10 % practical losses); [5] akurit GM: ca. 1.1 m²/m²; [6] MALFA AW-10: 1.1 m²/m² | 0 → 22 m² of mesh | 5 |
| «Штукатурка стін ручна понад 5 см (у кілька шарів, по сітці)» | **+ Сітка скловолоконна штукатурна** (new companion row) | — | **1.1 m²/m²** | as the facade plaster | [3]–[6] | 0 → 22 m² of mesh | — |

**Clinker floor — one figure or ask the format.** Proposed: one figure, 2.1. 240×115 is the classic floor format,
and erring high costs grout left in the bag, while erring low costs a second drive to the merchant. A square
300×300 then over-buys by ~1 kg/m²: the master sees it on the arithmetic line and his fork fixes it for good. Asking
the format would add a field to the materials screen — not proposed.

**Mosaic.** The figure is written for a 2 mm joint (`baseline_param` 2). The sheet's grid sets a mosaic's joint, so
the master's `TILE_JOINT_MM` habit (what he leaves between ordinary tiles) does NOT rescale these five rows; a joint
typed for one calculation (the public calculator's field) still does. For 25×25 mosaic 1.3 carries ~25 % extra.
«Затирання швів у декоративній плитці, мозаїці» stays at 0.6 — it names no format (owner's correction).

The public plaster calculator takes this position for gypsum over 50 mm: it now lists the mesh too (its snapshot has
no such case, so no published figure moves). No system bundle holds this position; the facade bundle «Штукатурка
фасаду» has no separate mesh line, so the mesh is never counted twice in a bundle. (A master who adds «Армування
фасадною сіткою» beside a plaster «по сітці» in one estimate would buy mesh twice — his own composition.)

---

## 2. Checked — leave as is

| Work | Material | Now | Verdict | Components / calculation | Sources |
|---|---|---|---|---|---|
| «Укладання плитки кабанчик, «цегла»» | Затирка | 0.5 (joint 2.5) | **Right** | 0.5 fits 100×200 at a 2.6–3.5 mm joint and 75×150 at 2–2.5 mm; formula: 100×200×8 at 2.5 → 0.48, 75×150×6 at 2.5 → 0.5 | [1] Mapei, printed: 75×150×6 at 3 = 0.6, 100×200×6 at 3 = 0.4, at 5 = 0.7; [7] Ceresit CE 40: 10×20 at 3 = 0.4 |
| Large formats: «укладання плитки 600х1200», «800х800», «800х1600», «1000х1000» and larger (1000×3000, 1200×1200, 1200×2400, 1500×3000, 1600×1600, 1600×3200, «більше 3200 мм») | Затирка | 0.15 / 0.1 | Differs 40–78 %, but **erring high** — proposed to leave | Formula at 2.5 mm: 600×1200×9 → 0.09; 800×800×9 → 0.09; 800×1600×10 → 0.08; 1000×1000×9 → 0.07 (×6 → 0.05); 1200×1200×6 → 0.04; 1000×3000×6 → 0.03; 1600×3200×6 → 0.02. Mapei printed 600×600×12 at 5 = 0.3 → at 2.5 = 0.15, our figure | [1] Mapei. Over 20 m² the gap is 1–2 kg — less than one bag |
| «Укладання плитки 100х100», «200х200», «300х300», «300х600», «300х900», «600х600», «дошка до 900 / 1200 / 1800 мм» | Затирка | 0.5 / 0.4 / 0.25 / 0.2 / 0.2 / 0.15 / 0.3 / 0.25 / 0.22 | Within 25 % | 100×100×7 → 0.56; 200×200×8 → 0.32; 300×300×8 → 0.21; 300×600×9 → 0.18; 300×900×9 → 0.16; 600×600×9 → 0.12; 150×900×9 → 0.28; 200×1200×9 → 0.21; 200×1800×9 → 0.20 | [1], [2] |
| «Укладання керамограніту 20 мм» | Затирка, joint 3 | 0.4 | Within 25 % (high side) | 600×600×20 → 0.32; 400×800×20 → 0.36 | [1], [2] |
| «Укладання керамічного паркету, дрібної дошки» | Затирка | 0.4 | Within 25 % | 150×600×9 → 0.30; 100×600×9 → 0.42 | [1], [2] |
| «Облицювання будинків клінкером «під цеглу»», «облицювання клінкерною плиткою», «облицювання фасаду клінкерною плиткою» | Затирка, joint 10 | 2.9 | Right | 240×71×10 → 2.92 (240×71×14 → 4.09, 240×52×10 → 3.74) | [1] |
| Unknown format — «затирання швів від 3 мм», «заміна затірки швів», «ремонт облицювання з плитки», «облицювання стандартною плиткою», «облицювання плиткою короба», «укладання плитки на шар клею більше 1 см», «заповнення товстого шва напівсухою сумішшю», stairs (SECTION) | Затирка | as is | Not computable — the name carries no format | — | — |
| «Укладання плитки 300х300» | Клей для плитки цементний C1 | 5.2 | **Right** | Tile 20–30 cm → 8 mm notch → 0.65 kg/m² per mm of notch × 8 = 5.2; no back-buttering (a C1 format) | [8] Ceresit CM 11: 8 mm = 5.2; [9] KREISEL 101: 8 mm = 5.2 |
| «Укладання плитки 300х600», «укладання керамічного паркету, дрібної дошки» | Клей для плитки цементний C1 | 7.8 | **Right** | Longest side > 40 cm → 12 mm notch → 0.65 × 12 = 7.8; back-buttering (~8.5) only from 60×60 on C2 (V189) | [8] Ceresit CM 11 Plus / Pro: 12 mm = 7.8; [9] KREISEL: 12 mm = 7.8. A master laying 300×600 on a wall with a 10 mm notch gets 6.5 — his own fork |
| «Циклювання паркету з лакуванням» | Ґрунт-лак 0.11 + Лак паркетний 0.22 | primer + 2 coats | **3 coats not needed**: the manufacturers' norm is primer + 2 topcoats (3 coats in all) | 0.11 l per coat = 9 m²/l | [10] Bona Mega / Traffic HD: primer + 2 coats at 8–10 m²/l («3 coats in total»); [11] Pallmann: primer Pall-X 325 + «minimum of 2 coats» ~100 ml/m²; Loba 2K Supra: 2 coats, a third for heavy use |

---

## 3. Not confirmed — the figure stays

| Work | What was wanted | What is missing |
|---|---|---|
| «Напівсуха стяжка механізована (з фіброю)» (now: Стяжка цементна (суха суміш) 2 kg/m²/mm, THICKNESS, default 40) | Cement + sand + fibre | **Fibre is confirmed:** 0.6–0.9 kg/m³ — [12] Sika Fibermesh-150 (Nov 2023, for concrete) and [13] Isomat (600–900 g/m³ concrete, 900–1 200 mortar; 2025); [14] Protex gives 0.3–0.5 for semi-dry screed. **Cement per m³ — no ДСТУ and no cement producer's recipe:** only sellers' articles (~350 kg/m³ M500, 1:4 by mass) and the German VDZ ceiling (450 kg/m³). The dry mix stays. Fibre alone, without cement and sand, would be half a line — not proposed |
| «Укладання бруківки типу "старе місто" на гарцовку» | + cement + sand | One manufacturer ([15] TROTTO: sand:cement 4:1, bed 3–5 cm, search-snippet quote) and a dealer (Planeta 2000: 1:4–7). No ratio in ДБН / ДСТУ. German sources prescribe factory bedding mortar instead (SAKRET NBM 4D, 30–70 mm) |
| «Укладання фанери або osb на стяжку чи лаги» | + fixings | Swiss Krono and Egger give 150 / 300 mm spacing only on joists; nothing for a screed (Egger on solid slabs: floating or dry-screed laying, no dowel spacing) |
| «Фарбування безповітряним методом (airless)» | More paint | Only [16] Brillux states «20 % spray loss» (airless ~250 ml/m² per coat vs ~120 rolled, partly a thicker film); [17] Caparol TI 329 gives the same 150 ml/m² per coat for brush, roller and airless. 0.22 stays |
| «Фарбування 3d панелей» | A relief factor | Only [18] Śnieżka (relief surfaces +20–30 %, generic, not panels) and a panel seller (BeautyWalls: 200–400 ml/m², per coat or in all — unclear). 0.22 stays |

---

## 4. Questions for the owner (no change)

1. **«Цементно-піщана стяжка до 20м2 / понад 20м2»** — bags of dry mix (today, 2.0 kg/m²/mm, THICKNESS, default
   40 mm) or cement + sand? The bags are backed by 17 products at 1.8–2.0 kg/m²/mm (NORMS-SUMMARY §2.8). Cement +
   sand has no checked per-m³ recipe — the same gap as the semi-dry screed above.
2. **«Монтаж конструкцій (перегородки 2 сторони) із гіпсокартону»** — the master types the area of BOTH faces (V127
   ruling), while the public calculator doubles one face. A hint on the materials screen («площа обох сторін»)?

---

## 5. What stage 2 would change (after the OK)

- **V254 (built):** the 5 mosaic rows (1.3, `baseline_param` 2), the clinker floor (2.1), outdoor porcelain (0.33),
  the mesh (1.1 m²/m²) beside both plasters «по сітці».
- **Public snapshot** (`npm run seo:snapshot`, local backend at V254): one case moves — «4 м² мозаїки у душовій»,
  grout 4 kg (2 packs) → 6 kg (3 packs). Nothing else.
- Only rows still at their shipped figure move; a library row that changed since is a `WARNING` and left as it is
  (V176 / V189 rule). Masters' own norms are not touched.
- Public calculators: check which pages count mosaic and clinker; `npm run seo:snapshot`, then `seo:check` after the
  deploy.

**Prod catalog count** (run on prod):

```sql
select lower(name), count(distinct owner_id)
from catalog_items
where owner_id is not null
  and lower(name) in ('укладання мозаїки', 'облицювання мозаїкою обсягів', 'облицювання мозаїкою (великі обсяги)',
                      'облицювання радіусних поверхонь мозаїкою', 'ремонт облицювання з мозаїки',
                      'затирання швів у декоративній плитці, мозаїці', 'укладання клінкерної підлогової плитки',
                      'укладання керамограніту на вулиці', 'штукатурка фасаду цементно-вапняна по сітці')
group by 1;
```

---

## 6. Sources

1. **Mapei Ultracolor Plus**, technical sheet (GB) code 2801-7-2014 (PDF created 2014-07-18, modified 2015-04-07):
   printed formula «(A + B) / (A x B) x C x D x 1.6 = kg/m²» and the consumption table. Read in full.
   https://www.mapei.com/docs/librariesprovider26/products-documents/1_2801_ultracolorplus__gb_f3ca3cd73f6341819d68bd1c6526a116.pdf?sfvrsn=a8264edf_0
   — an old edition; newer ones drop the table for an online calculator.
2. **Atlas Fuga Ceramiczna**, karta techniczna, «Data aktualizacji: 2026-01-02»: formula
   z = (a1+a2)/(a1·a2) × S × b × c × g, g = 1650 kg/m³; its own examples use a joint depth of 2 mm (mosaic) / 7.5 mm.
   Read in full. https://www.atlas.com.pl/wp-content/uploads/2026/08/atlas_fuga_ceramiczna_plik_karta-techniczna.pdf
3. **Ceresit CT 325**, technical description (UA), PDF created 2021-11-16, Henkel signature 2025-11-27. Read in full.
   https://datasheets.tdx.henkel.com/CERESIT-CT-325-uk_UA.pdf
4. **Baumit Armierungsgewebe**, PDS «04-07-24» (search-result text, PDF not opened).
   https://www.baumit-selbermachen.de/chameleon/public/e8e78665-7d5c-7ec3-0699-fdd4ffd4d2bd/PDS_Armierungsgewebe_de_57224.pdf
5. **akurit GM (Sievert)**, TI «Stand: 11.08.2022» (search-result text).
   https://www.sievert.ch/fileStorages/Produktdaten/Dokumente/TI-akurit-GM-CH.pdf
6. **MALFA AW-10**, «Stand 22.01.2018» (search-result text), via shop.mega.de (`/medias/915531-original.pdf`).
7. **Ceresit CE 40 Aquastatic**, technical description UA (PDF created 2022-09-30, no printed date) and global
   («CERESIT_CE40_TDS_12_2018», PDF 2020-07-24): 2×2 cm / 2 mm ≈ 0.6; 5×5 / 3 ≈ 0.7; 10×10 / 2 ≈ 0.4; 15×15 / 3 ≈ 0.4;
   10×20 / 3 ≈ 0.4 (thickness not stated). https://dm.henkel-dam.com/is/content/henkel/tehnichnij-opis-ceresit-ce-40
8. **Ceresit CM 11 / CM 11 Plus / CM 11 Pro**, technical descriptions UA (signed 2025-11-27 … 2026-07-28):
   0.65 kg/m² per mm of notch, 8 mm = 5.2, 12 mm = 7.8. https://datasheets.tdx.henkel.com/CERESIT-CM-11-uk_UA.pdf
   — summarised in `C:\Work\Materials calculators\NORMS-SUMMARY.md` §2.1.
9. **KREISEL 101 / 102 / 103** (+ NANOFIX / EXPERT), ТО 07.08.2026, kreisel.ua `/biblioteka/tekhnichnii-opis-to` —
   same table, NORMS-SUMMARY §2.1.
10. **Bona Mega** TDS (PDF 2019-10-25) and **Bona Traffic HD Raw** EU (2023-04-19).
    https://www.wood-finishes-direct.com/datasheets/bona-mega/TDS-Bona-Mega-Varnish.pdf,
    https://cms.bona.com/globalassets/tds---bona-traffic-hd-raw-eu-2304.pdf (the «3 coats in total» wording is
    search-reported; the PDF did not extract).
11. **Pallmann Pall-X 98** data sheet (no date seen; PDF did not extract, figures search-reported) and Pall-X 325
    product page. https://int.pallmann.net/fileadmin/MAM/136324/PALL-X_98_semi-gloss-matte_EN.pdf;
    **Loba 2K Supra A.T.**, TI_GB_11465.
    https://products.loba.de/live/server/downloads/PDF/Archiv/TI_GB_11465_2K_Supra_A_T_matt_satin.pdf
12. **Sika Fibermesh-150**, product data sheet v01.04, Nov 2023 (for concrete).
    https://gbr.sika.com/content/dam/dms/gb01/q/sika_fibermesh_-150.pdf
13. **Isomat polypropylene fibres**, technical sheet (2025/12 in the URL).
    https://www.isomat.com.de/wp-content/uploads/2025/12/D-POLYPROPYLENE-FIBERS.pdf
14. **Protex POLYEX MESH**, article 2022-07-27.
    https://protex.com.ua/ua/articles/primenenie-fibry-polyex-mesh-v-polusuhih-styajkah/
15. **TROTTO** laying guide (no date seen; search-snippet quote).
    https://trotto.com.ua/blog/yak-pravylno-ukladaty-trotuarnu-plytku-pokrokova-instrukcziya-vid-zavodu-vyrobnyka-trotuarnoyi-plytky-trotto/
16. **Brillux Praxismerkblatt 229**, «Stand: 04.05.2026». https://www.brillux.de/produkte/kat1/pm-pdfs/de/pm229.pdf
17. **Caparol TI 329** (no date seen). https://www.caparol.de/caparol_pim_import/caparol_de/products/ti/2745/TI_329.pdf
18. **Śnieżka**, technical advice 2024-11-13.
    https://www.sniezka.ua/poradi/tjehniczni-poradi/jak-rozraxuvati-kilkist-farbi-dlja-konkrjetnogo-primiszjennja-formuli-prikladi-ta-poradi-jekspjerta
19. **Sika SikaCeram CleanGrout**, karta techniczna, May 2021: glass mosaic 2×2×0.4 cm, joint 2 mm = 1 300 g/m²
    (owner-supplied). https://pol.sika.com/content/dam/dms/plcon/b/sikaceram-cleangrout.pdf

**Read in full vs search-reported:** every proposed change rests on at least one document read in full (Mapei,
Atlas, Ceresit CT 325). Baumit, akurit, MALFA, Egger, the Bona «3 coats in total» wording and Pallmann's figures
come from search-result text, not from an opened PDF.
