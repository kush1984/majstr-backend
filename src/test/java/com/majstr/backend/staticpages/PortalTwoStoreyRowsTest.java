package com.majstr.backend.staticpages;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * On a phone a line is TWO storeys (owner, 2026-12-25): the name across the width, «21 м² × 250,00» and the sum
 * under it — the estimate (rooms included) and the act alike. Read as TEXT like the other static-page guards; the
 * look itself was checked on screenshots at 360 / 375 px.
 */
class PortalTwoStoreyRowsTest {

    private static String page() throws IOException {
        return Files.readString(Path.of("src/main/resources/static/portal/index.html"), StandardCharsets.UTF_8);
    }

    private static String twoStoreyBlock(String page) {
        int start = page.indexOf("a line in TWO storeys");
        assertThat(start).as("the phone block").isPositive();
        return page.substring(start, page.indexOf("</style>", start));
    }

    @Test
    void bothTablesAreMarked_andTheirLinesBecomeTwoStoreys() throws IOException {
        String page = page();
        assertThat(page).contains("<table class=\"items${withNotes ? ' with-notes' : ''}\">")
                .contains("<tr class=\"act-line\">")
                .contains("<tr class=\"act-group\">");
        String block = twoStoreyBlock(page);
        assertThat(block).contains("@media (max-width: 480px)")
                .contains("grid-template-areas: \"name name name name name\" \"qty unit price . sum\";")
                .contains("grid-template-areas: \"no name name name name name\" \"no qty unit price . sum\";")
                .contains("content: \"× \";");
    }

    @Test
    void itComesAfterTheColumnWidths_soItWins() throws IOException {
        String page = page();
        int actWidths = page.indexOf("table.act-lines th:nth-child(6), table.act-lines td:nth-child(6) { width: 21%; }");
        assertThat(page.indexOf("a line in TWO storeys")).isGreaterThan(actWidths);
    }

    /**
     * A «%» line with a computed base has price 0: its cell is empty, so the phone reads «15 %» with no «× 0,00»;
     * a frozen base (consolidation) keeps «15 % × 29 687,50». The estimate and the act alike (owner, 2026-12-25).
     */
    @Test
    void aPercentLineWithNoPriceShowsNoTimesZero() throws IOException {
        String page = page();
        assertThat(page).contains("function priceCell(unitCode, price) {")
                .contains("const percent = unitCode === 'PERCENT' || unitCode === '%';")
                .contains("return percent && Number(price || 0) === 0 ? '' : amount(price);")
                .contains("<td class=\"num\">${priceCell(i.unit, i.unitPrice)}</td>")
                .contains("${priceCell(it.unit, it.unitPrice)}</td>");
        assertThat(twoStoreyBlock(page))
                .contains("table.items tr.section-body td:nth-child(4):not(:empty)::before,")
                .contains("table.act-lines tr.act-line td:nth-child(5):not(:empty)::before {");
    }

    /**
     * A quantity — the estimate's AND the act's — as WorkActPdfService.formatQuantity prints it: a decimal comma, up
     * to three places, no «,00» on a whole number («0,125», «118,75», «21»). Its own format: percentFormat stays
     * at two places for the markup / discount percents.
     */
    @Test
    void aQuantityHasACommaAndUpToThreePlaces_inTheEstimateAndTheAct() throws IOException {
        String page = page();
        assertThat(page).contains("const quantityFormat = new Intl.NumberFormat('uk-UA', { maximumFractionDigits: 3 });")
                .contains("const percentFormat = new Intl.NumberFormat('uk-UA', { maximumFractionDigits: 2 });")
                .contains("return Number.isFinite(n) ? withMinus(quantityFormat.format(n)) : String(value ?? '');")
                .contains("<td class=\"num\">${qty(i.quantity)}</td>")
                .contains("<td style=\"text-align:right;white-space:nowrap\">${qty(it.quantity)}</td>")
                .doesNotContain("<td class=\"num\">${escapeHtml(i.quantity)}</td>")
                .doesNotContain("${amount(it.quantity)}");
    }

    /**
     * Every negative sum — a line, «Разом по розділу», «Разом по приміщенню», the totals, the act — carries «−»
     * (U+2212), never Intl's hyphen: the one place is money() / amount(), which every sum goes through.
     */
    @Test
    void everySumCarriesATrueMinus() throws IOException {
        String page = page();
        assertThat(page).contains("return String(text).replace(/^-/, '\\u2212');")
                .contains("return withMinus(moneyFormat.format(Number(value))) + ' грн';")
                .contains("return withMinus(moneyFormat.format(Number(value)));")
                .contains("<td class=\"num\">${amount(sum)}</td>")
                .contains("<span>Разом по приміщенню «${escapeHtml(room.name)}»</span><span>${money(sum)}</span>");
        // No sum formatted around the two helpers: a bare moneyFormat.format outside them would print a hyphen.
        assertThat(page.split("moneyFormat\\.format\\(", -1)).as("moneyFormat.format only inside money/amount/priceText")
                .hasSizeLessThanOrEqualTo(4);
        // A local `const signed` in renderAct / renderSection once shadowed a helper of that name and blanked the
        // act page: the helper keeps a name no render function declares.
        assertThat(page).doesNotContain("function signed(");
    }

    /** The grid would otherwise show a folded section's lines again. */
    @Test
    void aCollapsedSectionStillHidesItsLinesAndTotal() throws IOException {
        assertThat(twoStoreyBlock(page()))
                .contains("table.items tbody.collapsed tr.section-body,\n            table.items tbody.collapsed tr.section-total { display: none; }");
    }
}
