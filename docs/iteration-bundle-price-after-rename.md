# A bundle line under a renamed wording keeps its price (2026-12-01)

**Owner's screenshot:** an estimate from a master's own bundle — «Вирівнювання стін», «Демонтажні роботи»,
«Монтаж кутника внутрішнього/мет.» at 0 ₴, while the price hint under the same line said «По країні:
~170 ₴ за м²». «Чого воно тут не бере … а з шаблону ставить 0, хоча для деяких інших позицій ціни є?»

## Cause

All three are wordings V160 (painter catalog review) renamed — «Вирівнювання стін» → «Вирівнювання стін
стартовою шпаклівкою по площині», etc. V160 rewrote the library, the master's LIBRARY catalog rows and his
FORKED default bundles, but never a bundle he BUILT himself (`estimate_template_items` of an own template
with no `template_default_override`). Applying a bundle prices each line by its name in his catalog
(`EstimateTemplateService`, `NameKeys`), so the old name matched nothing → 0 ₴. The price hint follows
`CatalogRenames` (old key → new key), hence its figure. «Штукатурні роботи (від)» kept 350 ₴: his own
(non-LIBRARY) row with the old name was never renamed, so it still matched.

## Fix

- On a miss, `applyTemplates` follows the same recorded rename (`CatalogRenames.load()` — read once per
  apply, only when a name misses) and prices the line from his row under the new wording, through the same
  `CatalogFiling.rowFor` (trade-aware) as a direct match.
- The line keeps his bundle's wording; his bundle is not rewritten (owner: his templates, his names).
- A name that was never renamed still misses at 0 ₴ — no market figure is ever written into a line.
- Test: `EstimateTemplateServiceTest.applyToProject_aBundleLineUnderARenamedWording_takesThePriceOfHisRenamedRow`.

Not changed: lines already applied at 0 ₴ stay as they are (the master types the price, or re-applies).
