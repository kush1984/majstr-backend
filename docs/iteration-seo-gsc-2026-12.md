# SEO fixes from Google Search Console, 3 months (PWA 1.114.0, PWA-only)

- **Status:** ⏳ points 1 and 3 pushed 2026-12-21 (PWA `303c848`); point 2 (/zrazok-akta) waits for the owner's answer on
  «бланк».
- **Migration:** none. **Backend:** none.

## Goal (owner, 2026-12-21)

GSC: 56 clicks, average position 12. (1) /kalkulyator-ploshchi-stin — 1 438 impressions, position 6,6, 2 clicks:
a title and description worth clicking, no promise the page does not keep. (2) /zrazok-akta — positions 50–68
for «зразок акта виконаних робіт», 10 for «… фоп»: title/H1 for «з матеріалами — зразок і бланк», the PDF as
«Бланк акта (PDF)», a «для ФОП» section, FAQ + JSON-LD. (3) «майстер про» — 36 impressions, position 5,6,
0 clicks: does the home page carry the brand.

## Read from the code first

- The wall-area page counts in the browser on one «Порахувати», no sign-up — «онлайн, безкоштовно, без
  реєстрації, одразу» is true.
- `/zrazok/zrazok-akta.pdf` is a FILLED sample (made-up names and sums), not a blank form: calling it «Бланк»
  would promise what the page does not have. Asked the owner: keep «зразок», or add a real blank PDF from the
  same generator.
- The app's КЕП hint (act screen) links `https://diia.gov.ua/services/pidpisannya-dokumentiv` (`DIIA_SIGN_URL`).
- The home title carries «Majstr (Майстер Про)» only since 2026-11-26 (a third of the GSC window);
  Organization/SoftwareApplication had `alternateName`, but there was no `WebSite` markup — which is what Google
  reads for the site name above a result.

## What changed

1. `kalkulyator-ploshchi-stin.html`: title «Калькулятор площі стін онлайн — мінус вікна й двері | Majstr»;
   description «Онлайн і безкоштовно, без реєстрації: …одразу побачите площу стін без прорізів, периметр, площу
   стелі й підлоги та плінтус»; og/twitter titles alike. H1 unchanged (tests pin it).
3. `index.html`: `WebSite` JSON-LD (`name` Majstr, `alternateName` Майстер Про / Майстр / Majstr.pro); og:title and
   twitter:title «Majstr (Майстер Про) — кошторис клієнту за 5 хвилин». No runtime `document.title` override exists.

## Point 2 — waiting

Title/H1, a visible «PDF» button, «Акт виконаних робіт для ФОП» (РНОКПП, IBAN, група єдиного податку; paper or
КЕП with the Дія link), FAQ + FAQPage JSON-LD word for word — after the owner picks «зразок» vs a real blank.
