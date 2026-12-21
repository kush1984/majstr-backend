package com.majstr.backend.integration;

import com.lowagie.text.Anchor;
import com.lowagie.text.Document;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.PdfStamper;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.ClientType;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActItem;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.entity.WorkActLineKind;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.service.EstimatePdfService;
import com.majstr.backend.service.PdfFontProvider;
import com.majstr.backend.service.WorkActPdfService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The two sample PDFs on majstr.pro (/zrazok/…) are rendered HERE, by the app's own estimate and act
 * generators, from {@code sample-docs.json} — the PWA's copy of what the sample pages print
 * (iteration-public-pages). Static files, never a public render endpoint: an anonymous visitor must not
 * cost us a PDF render.
 *
 * <p>Every run renders both and checks the totals; with {@code -Dsamples.out=<dir>} it also writes them,
 * each page stamped «Зроблено в Majstr.pro — …» and the JSON's hash in the PDF's keywords — the PWA's
 * samplePdf.test.ts compares that hash with its own JSON, so a page and its PDF cannot drift apart.</p>
 */
@SpringBootTest
class SamplePdfsIntegrationTest extends IntegrationTestBase {

    private static final String REGISTER = "https://majstr.pro/register?utm_source=sample_pdf&utm_medium=referral";

    @Autowired EstimatePdfService estimatePdf;
    @Autowired WorkActPdfService actPdf;
    @Autowired PdfFontProvider fonts;

    private static String json() throws Exception {
        try (InputStream in = SamplePdfsIntegrationTest.class.getResourceAsStream("/sample-docs.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    /** sha256 of the JSON text with LF line ends — the same figure the PWA test computes. */
    static String hash(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rendersBothSamplesWithTheAppsGenerators_fromThePagesData() throws Exception {
        String text = json();
        JsonNode docs = JsonMapper.builder().build().readTree(text);
        User contractor = contractor(docs.get("contractor"));
        Client client = Client.builder().fullName(docs.get("client").asString()).clientType(ClientType.PERSON).build();

        byte[] estimate = estimatePdf.render(estimateModel(docs.get("estimate"), contractor, client));
        byte[] act = actPdf.render(actModel(docs.get("act"), contractor, client));

        String estimateText = textOf(estimate);
        String actText = textOf(act);
        BigDecimal estimateTotal = kop(docs.get("estimate").get("totalKop").asLong());
        assertThat(sum(docs.get("estimate").get("lines"))).isEqualByComparingTo(estimateTotal);
        assertThat(estimateText).contains(money(estimateTotal));
        BigDecimal actTotal = sum(docs.get("act").get("lines")).add(sum(docs.get("act").get("additional")));
        BigDecimal payable = actTotal.subtract(kop(docs.get("act").get("advanceKop").asLong()));
        assertThat(actText).contains(money(actTotal)).contains(money(payable));

        String out = System.getProperty("samples.out");
        if (out != null && !out.isBlank()) {
            String footer = docs.get("footer").asString();
            String keywords = "sample-docs:" + hash(text);
            Path dir = Path.of(out);
            Files.createDirectories(dir);
            Files.write(dir.resolve("zrazok-koshtorysu.pdf"), stamp(estimate, footer, keywords, "Зразок кошторису"));
            Files.write(dir.resolve("zrazok-akta.pdf"), stamp(act, footer, keywords, "Зразок акта виконаних робіт"));
            Files.write(dir.resolve("blank-akta.pdf"), stamp(blankAct(), footer, keywords, "Бланк акта виконаних робіт"));
        }
    }

    /**
     * «Бланк акта (PDF)» on /zrazok-akta (iteration-seo-gsc-2026-12): the app's act with nothing filled in — the
     * same headings, parties, columns, totals and statements as {@link WorkActPdfService}, in the same fonts, with
     * lines to write on. Drawn here rather than by the generator: the generator prints sums from lines, and an act
     * with no lines would print «0,00» and «нуль гривень» where a blank has empty lines.
     */
    @Test
    void theBlankActIsTheAppsActWithEveryFieldEmpty() throws Exception {
        String text = textOf(blankAct());
        assertThat(text).contains("АКТ № ______ приймання-передачі виконаних робіт")
                .contains("РНОКПП:").contains("IBAN:").contains("єдиного податку")
                .contains("І. ВИКОНАНІ РОБОТИ").contains("ІІ. МАТЕРІАЛИ").contains("ІІІ. ДОДАТКОВІ РОБОТИ")
                .contains("Найменування").contains("Сума")
                .contains("Разом за актом:").contains("До сплати:").contains("Сума до сплати прописом:")
                .contains("Роботи виконано в повному обсязі та з належною якістю.")
                .doesNotContain("0,00").doesNotContain("Майстренко");
    }

    private byte[] blankAct() throws Exception {
        String line = "____________________________________________";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 40, 40, 50, 50);
        PdfWriter.getInstance(doc, out);
        doc.open();
        doc.add(new Paragraph("АКТ № ______ приймання-передачі виконаних робіт", fonts.bold(14)));
        doc.add(new Paragraph("За договором: № ______ від «___» ____________ 20___ р.", fonts.regular(10)));
        doc.add(new Paragraph(" "));
        doc.add(new Paragraph("Дата складання: «___» ____________ 20___ р.", fonts.regular(10)));
        doc.add(new Paragraph("Роботи виконано в період: з «___» __________ 20___ р. по «___» __________ 20___ р.",
                fonts.regular(10)));
        doc.add(new Paragraph("Місце складання: " + line, fonts.regular(10)));
        Paragraph object = new Paragraph("Об'єкт: " + line + "______", fonts.regular(10));
        object.setSpacingAfter(8);
        doc.add(object);

        blankParty(doc, "Виконавець:", List.of(line + "______",
                "РНОКПП: ______________________",
                "Адреса: " + line,
                "IBAN: UA__ ______ ________________________, банк ________________",
                "Не є платником ПДВ; платник єдиного податку ___-ї групи, ___ %"));
        blankParty(doc, "Замовник:", List.of(line + "______",
                "РНОКПП / ЄДРПОУ: ______________________",
                "Адреса: " + line));

        blankSection(doc, "І. ВИКОНАНІ РОБОТИ", 12);
        blankSection(doc, "ІІ. МАТЕРІАЛИ (куплені Виконавцем)", 6);
        blankSection(doc, "ІІІ. ДОДАТКОВІ РОБОТИ (не передбачені кошторисом)", 4);

        PdfPTable totals = new PdfPTable(2);
        totals.setWidthPercentage(55);
        totals.setHorizontalAlignment(Element.ALIGN_RIGHT);
        totals.setSpacingBefore(12);
        totals.setWidths(new int[]{2, 1});
        for (String label : List.of("Разом за роботами:", "Разом за матеріалами:", "Разом за актом:",
                "Зараховано авансів:", "До сплати:")) {
            blankTotal(totals, label, label.equals("До сплати:"));
        }
        doc.add(totals);
        Paragraph words = new Paragraph("Сума до сплати прописом: " + line + line, fonts.regular(10));
        words.setSpacingBefore(6);
        doc.add(words);

        Paragraph agree = new Paragraph("Сторони підтверджують, що зазначені додаткові роботи погоджені Замовником "
                + "та виконані за його згодою. Підписанням цього Акта Замовник підтверджує їх погодження та приймання.",
                fonts.regular(9));
        agree.setSpacingBefore(12);
        doc.add(agree);
        Paragraph quality = new Paragraph("Роботи виконано в повному обсязі та з належною якістю. "
                + "Сторони претензій одна до одної не мають.", fonts.regular(10));
        quality.setSpacingBefore(12);
        doc.add(quality);

        PdfPTable signatures = new PdfPTable(2);
        signatures.setWidthPercentage(100);
        signatures.setSpacingBefore(30);
        signatures.addCell(blankSignature("Виконавець:"));
        signatures.addCell(blankSignature("Замовник:"));
        doc.add(signatures);
        doc.close();
        return out.toByteArray();
    }

    private void blankParty(Document doc, String title, List<String> lines) throws Exception {
        Paragraph heading = new Paragraph(title, fonts.bold(10));
        heading.setSpacingBefore(6);
        doc.add(heading);
        for (String l : lines) {
            Paragraph p = new Paragraph(l, fonts.regular(10));
            p.setSpacingBefore(3);
            doc.add(p);
        }
    }

    /** The act's own items table (WorkActPdfService.newItemsTable) with {@code rows} empty rows to write in. */
    private void blankSection(Document doc, String title, int rows) throws Exception {
        Paragraph heading = new Paragraph(title, fonts.bold(12));
        heading.setSpacingBefore(10);
        heading.setSpacingAfter(4);
        doc.add(heading);
        PdfPTable table = new PdfPTable(6);
        table.setWidthPercentage(100);
        table.setWidths(new float[]{0.6f, 5.4f, 1.1f, 1.2f, 1.6f, 1.8f});
        for (String h : List.of("№", "Найменування", "Од. вим.", "К-ть", "Ціна", "Сума")) {
            PdfPCell cell = new PdfPCell(new Phrase(h, fonts.bold(10)));
            cell.setBackgroundColor(new Color(230, 230, 230));
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(5);
            table.addCell(cell);
        }
        for (int i = 1; i <= rows; i++) {
            for (int c = 0; c < 6; c++) {
                PdfPCell cell = new PdfPCell(new Phrase(c == 0 ? String.valueOf(i) : " ", fonts.regular(10)));
                cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                cell.setMinimumHeight(20);
                table.addCell(cell);
            }
        }
        doc.add(table);
    }

    private void blankTotal(PdfPTable table, String label, boolean emphasize) {
        Font font = emphasize ? fonts.bold(12) : fonts.regular(11);
        PdfPCell labelCell = new PdfPCell(new Phrase(label, font));
        labelCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        labelCell.setBorder(0);
        labelCell.setPadding(5);
        PdfPCell valueCell = new PdfPCell(new Phrase("______________", font));
        valueCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        valueCell.setBorder(0);
        valueCell.setPadding(5);
        table.addCell(labelCell);
        table.addCell(valueCell);
    }

    private PdfPCell blankSignature(String label) {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(0);
        cell.setPadding(10);
        cell.addElement(new Paragraph(label, fonts.regular(10)));
        cell.addElement(new Paragraph(" ", fonts.regular(10)));
        cell.addElement(new Paragraph("__________________________", fonts.regular(10)));
        cell.addElement(new Paragraph("(підпис)          (ПІБ)", fonts.regular(9)));
        return cell;
    }

    // ---- the sample, as entities the generators read (never saved) ----------------------------------------

    private static User contractor(JsonNode c) {
        return User.builder()
                .id(UUID.nameUUIDFromBytes("sample-contractor".getBytes(StandardCharsets.UTF_8)))
                .email("sample@majstr.pro")
                .fullName(c.get("name").asString())
                .legalName(c.get("legalName").asString())
                .taxGroup((short) c.get("taxGroup").asInt())
                .taxRate(BigDecimal.valueOf(c.get("taxRate").asInt()))
                .vatPayer(false)
                .build();
    }

    private static EstimatePdfService.PdfModel estimateModel(JsonNode e, User contractor, Client client) {
        Project project = Project.builder().id(UUID.randomUUID()).owner(contractor).name(e.get("object").asString()).build();
        Estimate estimate = Estimate.builder()
                .id(UUID.randomUUID())
                .project(project)
                .name("Кошторис на ремонтні роботи")
                .status(EstimateStatus.DRAFT)
                .notes(e.get("terms").asString())
                .createdAt(LocalDate.parse(e.get("date").asString()).atStartOfDay().toInstant(java.time.ZoneOffset.UTC))
                .build();
        List<EstimateItem> items = new ArrayList<>();
        int order = 0;
        for (JsonNode line : e.get("lines")) {
            items.add(EstimateItem.builder()
                    .id(UUID.randomUUID())
                    .estimate(estimate)
                    .type(ItemType.WORK)
                    .category(line.get("section").asString())
                    .name(line.get("name").asString())
                    .unit(Unit.valueOf(line.get("unit").asString()))
                    .quantity(line.get("quantity").decimalValue())
                    .unitPrice(line.get("price").decimalValue())
                    .lineTotal(total(line))
                    .sortOrder(order++)
                    .build());
        }
        return new EstimatePdfService.PdfModel(contractor, project, client, estimate, items, List.of(), null, false);
    }

    private static WorkActPdfService.PdfModel actModel(JsonNode a, User contractor, Client client) {
        Project project = Project.builder().id(UUID.randomUUID()).owner(contractor).name(a.get("object").asString()).build();
        WorkAct act = WorkAct.builder()
                .id(UUID.randomUUID())
                .userId(contractor.getId())
                .project(project)
                .number(a.get("number").asString())
                .kind(WorkActKind.FINAL)
                .status(WorkActStatus.DRAFT)
                .issuedAt(LocalDate.parse(a.get("date").asString()))
                .periodFrom(LocalDate.parse(a.get("from").asString()))
                .periodTo(LocalDate.parse(a.get("to").asString()))
                .place(a.get("place").asString())
                .advanceOffset(kop(a.get("advanceKop").asLong()))
                .createdAt(Instant.now())
                .build();
        UUID estimateId = UUID.randomUUID();
        List<WorkActItem> items = new ArrayList<>();
        int order = 0;
        for (JsonNode line : a.get("lines")) {
            items.add(actItem(act, line, estimateId, WorkActLineKind.ESTIMATE, order++));
        }
        for (JsonNode line : a.get("additional")) {
            items.add(actItem(act, line, null, WorkActLineKind.ADDITIONAL, order++));
        }
        return new WorkActPdfService.PdfModel(contractor, project, client, act, items, List.of(),
                Map.of(estimateId, "Кошторис на ремонтні роботи"), null, null, false);
    }

    private static WorkActItem actItem(WorkAct act, JsonNode line, UUID estimateId, WorkActLineKind kind, int order) {
        WorkActItem item = WorkActItem.builder()
                .id(UUID.randomUUID())
                .workAct(act)
                .estimateId(estimateId)
                .estimateItemId(estimateId == null ? null : UUID.randomUUID())
                .type(ItemType.WORK)
                .category(line.get("section").asString())
                .name(line.get("name").asString())
                .unit(Unit.valueOf(line.get("unit").asString()))
                .quantity(line.get("quantity").decimalValue())
                .unitPrice(line.get("price").decimalValue())
                .lineTotal(total(line))
                .cumulativeBefore(BigDecimal.ZERO)
                .sortOrder(order)
                .build();
        item.setLineKind(kind);
        return item;
    }

    private static BigDecimal total(JsonNode line) {
        return line.get("quantity").decimalValue().multiply(line.get("price").decimalValue()).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal sum(JsonNode lines) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode line : lines) {
            sum = sum.add(total(line));
        }
        return sum;
    }

    private static BigDecimal kop(long kop) {
        return BigDecimal.valueOf(kop, 2);
    }

    /** «38 912,60» — the PDFs' money: grouped by a (narrow) space, comma decimals. */
    private static String money(BigDecimal value) {
        String plain = value.setScale(2, RoundingMode.HALF_UP).toPlainString();
        String whole = plain.substring(0, plain.indexOf('.'));
        StringBuilder grouped = new StringBuilder();
        for (int i = 0; i < whole.length(); i++) {
            if (i > 0 && (whole.length() - i) % 3 == 0) {
                grouped.append(' ');
            }
            grouped.append(whole.charAt(i));
        }
        return grouped + "," + plain.substring(plain.indexOf('.') + 1);
    }

    private static String textOf(byte[] pdf) throws Exception {
        try (var doc = org.apache.pdfbox.Loader.loadPDF(pdf)) {
            // Any space-like separator the PDF uses for thousands reads as a plain space here.
            return new org.apache.pdfbox.text.PDFTextStripper().getText(doc).replace(' ', ' ').replace(' ', ' ');
        }
    }

    /** The footer line on every page (a link to sign-up), the title, and the JSON's hash in the keywords. */
    private byte[] stamp(byte[] pdf, String footer, String keywords, String title) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfStamper stamper = new PdfStamper(reader, out);
        stamper.setInfoDictionary(new java.util.HashMap<>(Map.of("Keywords", keywords, "Title", title, "Author", "Majstr.pro")));
        Font font = fonts.bold(8);
        font.setColor(new Color(242, 107, 31));
        for (int page = 1; page <= reader.getNumberOfPages(); page++) {
            var size = reader.getPageSize(page);
            PdfContentByte over = stamper.getOverContent(page);
            Anchor link = new Anchor(footer, font);
            link.setReference(REGISTER);
            ColumnText.showTextAligned(over, Element.ALIGN_CENTER, new Phrase(link),
                    (size.getLeft() + size.getRight()) / 2, size.getBottom() + 42, 0); // above the brand footer (~27 pt)
        }
        stamper.close();
        reader.close();
        return out.toByteArray();
    }
}
