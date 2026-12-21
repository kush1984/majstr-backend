# SEO fixes from Google Search Console, 3 months (PWA 1.114.0, PWA-only)

- **Status:** ✅ points 1 and 3 pushed 2026-12-21 (PWA `303c848`); point 2 done in PWA 1.115.0 — the owner chose a
  real blank.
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

## Point 2 — done (PWA 1.115.0)

- `public/zrazok/blank-akta.pdf` — a REAL blank: the app's act (headings, parties with РНОКПП / IBAN / група,
  the items columns, «І. Виконані роботи», «ІІ. Матеріали», «ІІІ. Додаткові роботи», totals, «прописом», the
  statements, signatures) with every field empty. Drawn by `SamplePdfsIntegrationTest` (`-Dsamples.out`) in the act
  PDF's fonts and columns — not by `WorkActPdfService`, which prints sums from lines and would print «0,00» and
  «нуль гривень» on an empty act. The test reads it back: no «0,00», no sample names.
- Title/H1 «Акт виконаних робіт з матеріалами — зразок і бланк»; description and og/twitter alike.
- Top: «⬇ Бланк акта (PDF)» — the one filled button (`seo-pdf-button-main`, `data-track="pdf:blank"`), then
  «⬇ Заповнений зразок (PDF)» and «Скласти свій онлайн →» outlined.
- «Акт виконаних робіт для ФОП»: РНОКПП, IBAN і банк, група й ставка, «не є платником ПДВ»; paper, or КЕП in Дія
  (`DIIA_SIGN_URL`, the app's own link; «у Majstr ця підказка є на екрані акта»); requisites entered once in the
  settings.
- FAQ +2 («Чим бланк відрізняється від зразка?», «Що вказати в акті виконаних робіт ФОП?»), FAQPage JSON-LD word for
  word (5 questions).

## Point 2 — the original ask

Title/H1, a visible «PDF» button, «Акт виконаних робіт для ФОП» (РНОКПП, IBAN, група єдиного податку; paper or
КЕП with the Дія link), FAQ + FAQPage JSON-LD word for word — after the owner picks «зразок» vs a real blank.
