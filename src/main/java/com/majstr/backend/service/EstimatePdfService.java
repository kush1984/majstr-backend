package com.majstr.backend.service;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.User;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.feature.PaidObject;
import com.majstr.backend.storage.StorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.Locale;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class EstimatePdfService {

    private static final int MONEY_SCALE = 2;
    private static final RoundingMode MONEY_ROUNDING = RoundingMode.HALF_UP;
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final Locale UA = Locale.forLanguageTag("uk-UA");
    private static final Color HEADER_BG = new Color(230, 230, 230);
    /** Section rows sit between the column header and the lines, so a shade lighter. */
    private static final Color SECTION_BG = new Color(245, 245, 245);
    /** Matches the label the editor shows for unfiled lines. */
    private static final String NO_CATEGORY = "Без категорії";
    /** The lines of a consolidated estimate that sit in no room (V232). */
    private static final String NO_ROOM = "Інше";
    private final PdfFontProvider fonts;
    private final FeatureGuard featureGuard;
    private final StorageService storage;

    public byte[] render(PdfModel model) throws DocumentException, IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4, 40, 40, 50, 50);
        PdfBrandFooter.install(PdfWriter.getInstance(document, out), fonts);
        document.open();
        try {
            SampleMark.addTo(document, model.project(), fonts);
            addHeader(document, model);
            addProjectInfo(document, model);
            Map<String, List<EstimateItem>> rooms = rooms(model.items());
            if (rooms.isEmpty()) {
                addItemsTable(document, "РОБОТИ", model.workItems());
                addItemsTable(document, "МАТЕРІАЛИ", model.materialItems());
            } else {
                addRooms(document, rooms);
            }
            addTotals(document, model, rooms);
            addNotesAndSignatures(document, model);
            addDocHashFooter(document, model);
            addReceipts(document, model.receiptImages());
        } finally {
            document.close();
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------- sections

    /** The SHA-256 of the snapshot a signature stored (V150, B-76) — printed only on a signed one. */
    private void addDocHashFooter(Document doc, PdfModel model) throws DocumentException {
        String hash = model.docHash();
        if (hash == null || hash.isBlank()) {
            return;
        }
        Paragraph p = new Paragraph("Цифровий відбиток документа (SHA-256): " + hash,
                fonts.regular(7));
        p.setSpacingBefore(14);
        doc.add(p);
    }

    private void addHeader(Document doc, PdfModel model) throws DocumentException, IOException {
        PdfPTable header = new PdfPTable(2);
        header.setWidthPercentage(100);
        header.setWidths(new int[]{4, 1});

        PdfPCell info = new PdfPCell();
        info.setBorder(0);
        info.addElement(new Paragraph(ContractorName.display(model.contractor()), fonts.bold(16)));
        // Optional since V190: no phone, no line — never «Тел.: null».
        String phone = ContractorName.phone(model.contractor());
        if (phone != null) {
            info.addElement(new Paragraph("Тел.: " + phone, fonts.regular(10)));
        }
        header.addCell(info);

        PdfPCell logoCell = new PdfPCell();
        logoCell.setBorder(0);
        logoCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        // Logo lives behind the BRANDED_PDF feature flag — if the user is
        // on a plan without it, render the rest of the PDF normally and
        // skip the logo. Throws are intentionally NOT used here.
        if (model.branded() != null ? model.branded()
                : PaidObject.branded(featureGuard, model.contractor(), model.project())) {
            tryLoadLogo(model.contractor().getLogoUrl()).ifPresent(image -> {
                image.scaleToFit(80, 60);
                logoCell.addElement(image);
            });
        }
        header.addCell(logoCell);
        doc.add(header);
        doc.add(new Paragraph(" "));
    }

    private void addProjectInfo(Document doc, PdfModel model) throws DocumentException {
        Estimate estimate = model.estimate();
        Project project = model.project();
        Client client = model.client();

        PdfPTable info = new PdfPTable(2);
        info.setWidthPercentage(100);
        info.setWidths(new int[]{1, 2});
        info.setSpacingAfter(8);

        addInfoRow(info, "Об'єкт:", project.getName());
        if (project.getAddress() != null && !project.getAddress().isBlank()) {
            addInfoRow(info, "Адреса:", project.getAddress().trim());
        }
        if (client != null) {
            String phone = client.getPhone();
            addInfoRow(info, "Клієнт:", phone == null || phone.isBlank()
                    ? client.getFullName() : client.getFullName() + ", " + phone);
        }
        // Kyiv, not UTC: an estimate created after midnight local time would otherwise be
        // dated to the previous day on the document the client keeps.
        addInfoRow(info, "Дата:", DATE_FORMAT.format(
                estimate.getCreatedAt().atZone(LocalizationConfig.ZONE).toLocalDate()));
        if (estimate.getValidUntil() != null) {
            addInfoRow(info, "Дійсний до:", DATE_FORMAT.format(estimate.getValidUntil()));
        }
        doc.add(info);
    }

    /**
     * One type's table — «РОБОТИ» or «МАТЕРІАЛИ» — split into the sections the master arranged.
     *
     * <p>A section is the run of lines sharing a category. The caller passes them already ordered by
     * {@code sortOrder}, so grouping in first-appearance order reproduces exactly what the master
     * dragged into place on screen, without the PDF needing to know anything about ordering.</p>
     *
     * <p>An estimate whose lines carry no category at all renders exactly as it did before sections
     * existed: no headers, no subtotals. A master who does not file their lines should not be shown a
     * «Без категорії» heading over the whole document, and a subtotal identical to the grand total
     * would be noise on a client-facing page.</p>
     */
    private void addItemsTable(Document doc, String title, List<EstimateItem> items) throws DocumentException {
        if (items.isEmpty()) {
            return;
        }
        Paragraph heading = new Paragraph(title, fonts.bold(12));
        heading.setSpacingBefore(8);
        heading.setSpacingAfter(4);
        doc.add(heading);

        PdfPTable table = new PdfPTable(5);
        table.setWidthPercentage(100);
        table.setWidths(new float[]{6f, 1.2f, 1.2f, 1.6f, 1.8f});

        addColumnHeader(table, "Назва");
        addColumnHeader(table, "Од.");
        addColumnHeader(table, "К-сть");
        addColumnHeader(table, "Ціна");
        addColumnHeader(table, "Сума");

        // Every line by id, so a percentage row can name the line it is measured against.
        Map<UUID, EstimateItem> byId = new LinkedHashMap<>();
        for (EstimateItem item : items) {
            byId.put(item.getId(), item);
        }

        Map<String, List<EstimateItem>> sections = new LinkedHashMap<>();
        for (EstimateItem item : items) {
            String category = item.getCategory() == null ? "" : item.getCategory().trim();
            sections.computeIfAbsent(category, k -> new ArrayList<>()).add(item);
        }
        boolean sectioned = sections.size() > 1 || !sections.containsKey("");

        for (Map.Entry<String, List<EstimateItem>> section : sections.entrySet()) {
            if (sectioned) {
                addSectionHeader(table, section.getKey().isEmpty() ? NO_CATEGORY : section.getKey());
            }
            BigDecimal sectionTotal = BigDecimal.ZERO;
            for (EstimateItem item : section.getValue()) {
                BigDecimal lineTotal = amountOf(item);
                sectionTotal = sectionTotal.add(lineTotal);
                table.addCell(nameCell(item));
                table.addCell(textCell(UnitLabel.ua(item.getUnit()), Element.ALIGN_CENTER));
                table.addCell(textCell(formatQuantity(item.getQuantity()), Element.ALIGN_RIGHT));
                // A percentage has no price per unit. «500 ₴/%» meant nothing to the client and
                // «0,00» would read as free work, so the cell says what the percentage is OF —
                // the same wording the app and the portal show, so the three cannot disagree.
                table.addCell(textCell(priceCell(item, byId), Element.ALIGN_RIGHT));
                table.addCell(textCell(formatMoney(lineTotal), Element.ALIGN_RIGHT));
            }
            if (sectioned && section.getValue().size() >= 2) {
                addSectionSubtotal(table, sectionTotal);
            }
        }
        doc.add(table);
    }

    /**
     * Full-width row naming a section, lighter than the column header so that still reads as one.
     *
     * Centred, per the owner: with the whole row spanning the table, a left-aligned heading sits under
     * the «Назва» column and reads as another line rather than as a divider. Measured — the title
     * lands at x≈276 of a 595pt page against x=44 for a line — because it is the CELL's alignment that
     * governs here, not the phrase's.
     */
    private void addSectionHeader(PdfPTable table, String name) {
        PdfPCell cell = new PdfPCell(new Phrase(name, fonts.bold(10)));
        cell.setColspan(5);
        cell.setBackgroundColor(SECTION_BG);
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        cell.setPadding(5);
        table.addCell(cell);
    }

    /** What this stage costs — what a master is actually asked on site, and what a client compares. */
    private void addSectionSubtotal(PdfPTable table, BigDecimal total) {
        // Bold, same weight as the figure beside it: this is the number a master is asked on site,
        // so it should read as a total rather than as a caption.
        PdfPCell label = new PdfPCell(new Phrase("Разом по розділу", fonts.bold(10)));
        label.setColspan(4);
        label.setHorizontalAlignment(Element.ALIGN_RIGHT);
        label.setPadding(4);
        table.addCell(label);

        PdfPCell value = new PdfPCell(new Phrase(formatMoney(total), fonts.bold(10)));
        value.setHorizontalAlignment(Element.ALIGN_RIGHT);
        value.setPadding(4);
        table.addCell(value);
    }

    /**
     * The lines of a consolidated estimate by room (V232), rooms in the order their first line
     * comes, the lines no room claims last under «Інше». Empty when no line has a room — an ordinary
     * estimate, which renders exactly as it did before rooms existed.
     */
    static Map<String, List<EstimateItem>> rooms(List<EstimateItem> items) {
        if (items.stream().allMatch(i -> blank(i.getRoom()))) {
            return Map.of();
        }
        Map<String, List<EstimateItem>> rooms = new LinkedHashMap<>();
        List<EstimateItem> roomless = new ArrayList<>();
        for (EstimateItem item : items) {
            if (blank(item.getRoom())) {
                roomless.add(item);
            } else {
                rooms.computeIfAbsent(ClientSafeName.of(item.getRoom().trim()), k -> new ArrayList<>()).add(item);
            }
        }
        if (!roomless.isEmpty()) {
            rooms.merge(NO_ROOM, roomless, (a, b) -> { a.addAll(b); return a; });
        }
        return rooms;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * A consolidated estimate printed as the estimates it was made of: per room a heading, its works
     * and its materials (each still split into the categories inside it), and what the room costs.
     * A master asked for exactly that — «щоб там показувалось теж по приміщеннях, вартість за кожне
     * приміщення, і потім загальна вартість» — after the mixed list left the client unable to tell
     * which line was whose.
     */
    private void addRooms(Document doc, Map<String, List<EstimateItem>> rooms) throws DocumentException {
        for (Map.Entry<String, List<EstimateItem>> room : rooms.entrySet()) {
            Paragraph heading = new Paragraph(room.getKey(), fonts.bold(14));
            heading.setSpacingBefore(12);
            heading.setSpacingAfter(2);
            doc.add(heading);
            List<EstimateItem> lines = room.getValue();
            addItemsTable(doc, "РОБОТИ", lines.stream().filter(i -> i.getType() == ItemType.WORK).toList());
            addItemsTable(doc, "МАТЕРІАЛИ", lines.stream().filter(i -> i.getType() == ItemType.MATERIAL).toList());
            Paragraph total = new Paragraph("Разом по приміщенню «" + room.getKey() + "»: "
                    + formatMoney(computeTotals(lines).grand), fonts.bold(11));
            total.setAlignment(Element.ALIGN_RIGHT);
            total.setSpacingBefore(4);
            doc.add(total);
        }
    }

    private void addTotals(Document doc, PdfModel model, Map<String, List<EstimateItem>> rooms)
            throws DocumentException {
        Totals totals = computeTotals(model.items());

        PdfPTable table = new PdfPTable(2);
        table.setWidthPercentage(50);
        table.setHorizontalAlignment(Element.ALIGN_RIGHT);
        table.setSpacingBefore(12);
        table.setWidths(new int[]{2, 1});

        // Each room's cost once more above the grand total — the client compares rooms here.
        for (Map.Entry<String, List<EstimateItem>> room : rooms.entrySet()) {
            addTotalRow(table, room.getKey() + ":", formatMoney(computeTotals(room.getValue()).grand), false);
        }
        addTotalRow(table, "Сума робіт:", formatMoney(totals.works), false);
        addTotalRow(table, "Сума матеріалів:", formatMoney(totals.materials), false);
        addTotalRow(table, "РАЗОМ:", formatMoney(totals.grand), true);
        // Deposit / balance, only when a deposit was recorded (client-facing).
        BigDecimal deposit = model.estimate().getDepositAmount();
        if (deposit != null) {
            BigDecimal balance = totals.grand.subtract(deposit).max(BigDecimal.ZERO)
                    .setScale(MONEY_SCALE, MONEY_ROUNDING);
            addTotalRow(table, "Завдаток:", formatMoney(deposit), false);
            addTotalRow(table, "ЗАЛИШОК:", formatMoney(balance), true);
        }
        doc.add(table);
    }

    private void addNotesAndSignatures(Document doc, PdfModel model) throws DocumentException {
        if (model.estimate().getNotes() != null && !model.estimate().getNotes().isBlank()) {
            Paragraph notesTitle = new Paragraph("Умови:", fonts.bold(11));
            notesTitle.setSpacingBefore(16);
            doc.add(notesTitle);
            Paragraph notes = new Paragraph(model.estimate().getNotes(), fonts.regular(10));
            notes.setSpacingAfter(20);
            doc.add(notes);
        }

        PdfPTable signatures = new PdfPTable(2);
        signatures.setWidthPercentage(100);
        signatures.setSpacingBefore(30);
        signatures.addCell(signatureCell("Підрядник:", ContractorName.signer(model.contractor())));
        signatures.addCell(signatureCell("Клієнт:", model.client() == null ? "" : model.client().getFullName()));
        doc.add(signatures);
        // «Погоджено усно» (V250): the client signed nothing — the page and the paper must never read otherwise.
        if (model.estimate().isAgreedOffline() && model.estimate().getSignedAt() != null) {
            Paragraph agreed = new Paragraph(agreedOfflineLine(model.estimate().getSignedAt()), fonts.regular(9));
            agreed.setSpacingBefore(8);
            doc.add(agreed);
        }
    }

    public static String agreedOfflineLine(java.time.Instant signedAt) {
        return "Погоджено усно (позначив майстер, "
                + DATE_FORMAT.format(signedAt.atZone(LocalizationConfig.ZONE).toLocalDate()) + ")";
    }

    /**
     * Receipts the master chose to attach, as a «ЧЕКИ» appendix on its own page(s) at the end — the
     * master's own record, not part of the priced tables (embedding an image mid-table is unreadable).
     * Each receipt is scaled to fit the printable area, so a tall photo lands about one per page. A
     * corrupt image is skipped, never fatal — the estimate PDF still renders.
     */
    private void addReceipts(Document doc, List<byte[]> receiptImages) throws DocumentException {
        if (receiptImages == null || receiptImages.isEmpty()) {
            return;
        }
        doc.newPage();
        Paragraph heading = new Paragraph("ЧЕКИ", fonts.bold(12));
        heading.setSpacingAfter(8);
        doc.add(heading);

        int n = 0;
        for (byte[] bytes : receiptImages) {
            n++;
            try {
                if (ImageBounds.exceeded(bytes)) {
                    log.warn("Skipping receipt image {} in PDF: its dimensions are too large", n);
                    continue;
                }
                Image image = Image.getInstance(bytes);
                image.scaleToFit(500, 640);
                image.setAlignment(Element.ALIGN_CENTER);
                Paragraph caption = new Paragraph("Чек " + n, fonts.regular(9));
                caption.setSpacingBefore(6);
                caption.setSpacingAfter(2);
                doc.add(caption);
                doc.add(image);
            } catch (Exception e) {
                log.warn("Could not embed receipt image {} in PDF: {}", n, e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------- helpers

    private Optional<Image> tryLoadLogo(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        try (InputStream stream = storage.open(key).orElse(null)) {
            if (stream == null) {
                return Optional.empty();
            }
            byte[] bytes = stream.readAllBytes();
            if (ImageBounds.exceeded(bytes)) {
                log.warn("Skipping contractor logo {}: its dimensions are too large", key);
                return Optional.empty();
            }
            return Optional.of(Image.getInstance(bytes));
        } catch (Exception e) {
            log.warn("Could not load contractor logo {}: {}", key, e.getMessage());
            return Optional.empty();
        }
    }

    private void addInfoRow(PdfPTable table, String label, String value) {
        PdfPCell labelCell = new PdfPCell(new Phrase(label, fonts.bold(10)));
        labelCell.setBorder(0);
        labelCell.setPaddingBottom(2);
        PdfPCell valueCell = new PdfPCell(new Phrase(value, fonts.regular(10)));
        valueCell.setBorder(0);
        valueCell.setPaddingBottom(2);
        table.addCell(labelCell);
        table.addCell(valueCell);
    }

    private void addColumnHeader(PdfPTable table, String text) {
        PdfPCell cell = new PdfPCell(new Phrase(text, fonts.bold(10)));
        cell.setBackgroundColor(HEADER_BG);
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        cell.setPadding(5);
        table.addCell(cell);
    }

    /** The line's name, and under it the master's comment when the client may read it (V206). */
    private PdfPCell nameCell(EstimateItem item) {
        String note = EstimateLineNote.forClient(item);
        if (note == null) {
            return textCell(item.getName(), Element.ALIGN_LEFT);
        }
        Phrase phrase = new Phrase(item.getName(), fonts.regular(10));
        phrase.add(new Chunk("\n" + note, fonts.regular(8)));
        PdfPCell cell = new PdfPCell(phrase);
        cell.setHorizontalAlignment(Element.ALIGN_LEFT);
        cell.setPadding(4);
        return cell;
    }

    private PdfPCell textCell(String text, int alignment) {
        PdfPCell cell = new PdfPCell(new Phrase(text, fonts.regular(10)));
        cell.setHorizontalAlignment(alignment);
        cell.setPadding(4);
        return cell;
    }

    private void addTotalRow(PdfPTable table, String label, String value, boolean emphasize) {
        Font font = emphasize ? fonts.bold(12) : fonts.regular(11);
        PdfPCell labelCell = new PdfPCell(new Phrase(label, font));
        labelCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        labelCell.setBorder(emphasize ? 1 : 0);
        labelCell.setPadding(5);
        PdfPCell valueCell = new PdfPCell(new Phrase(value, font));
        valueCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        valueCell.setBorder(emphasize ? 1 : 0);
        valueCell.setPadding(5);
        if (emphasize) {
            labelCell.setBackgroundColor(HEADER_BG);
            valueCell.setBackgroundColor(HEADER_BG);
        }
        table.addCell(labelCell);
        table.addCell(valueCell);
    }

    private PdfPCell signatureCell(String label, String name) {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(0);
        cell.setPadding(10);
        cell.addElement(new Paragraph(label, fonts.regular(10)));
        cell.addElement(new Paragraph(" ", fonts.regular(10)));
        cell.addElement(new Paragraph("__________________________", fonts.regular(10)));
        cell.addElement(new Paragraph(name, fonts.regular(9)));
        return cell;
    }

    private String formatMoney(BigDecimal value) {
        return String.format(UA, "%,.2f грн", value.setScale(MONEY_SCALE, MONEY_ROUNDING));
    }

    private String formatQuantity(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() <= 0
                ? stripped.toPlainString()
                : String.format(UA, "%,." + stripped.scale() + "f", stripped);
    }

    /**
     * The line's money — the amount the server stored (V88), never recomputed here.
     *
     * <p>The PDF is the document a client is quoted from. Re-deriving the arithmetic in a second
     * place is how a printed sheet ends up disagreeing with the screen it was printed from, and a
     * percentage of the estimate's own subtotal cannot be derived per row at all.</p>
     */
    private static BigDecimal amountOf(EstimateItem item) {
        return item.getLineTotal() == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING)
                : item.getLineTotal();
    }

    /** What goes in the price column: a price, or — for «%» — what the percentage is measured OF. */
    private String priceCell(EstimateItem item, Map<UUID, EstimateItem> byId) {
        if (item.getUnit() != Unit.PERCENT) {
            return formatMoney(item.getUnitPrice());
        }
        PercentBaseKind kind = item.getPercentBaseKind() == null
                ? PercentBaseKind.MANUAL : item.getPercentBaseKind();
        return switch (kind) {
            case MANUAL -> "від " + formatMoney(item.getUnitPrice());
            case TOTAL -> "від суми кошторису";
            case POSITION -> {
                if (item.getPercentBaseItemIds().isEmpty() && item.getLineTotal() != null
                        && item.getLineTotal().signum() == 0) {
                    yield ""; // not chosen yet: the line is 0 ₴, nothing to explain to the client
                }
                List<String> names = new ArrayList<>();
                for (UUID id : item.getPercentBaseItemIds()) {
                    EstimateItem base = byId.get(id);
                    if (base == null) {
                        names = null;
                        break;
                    }
                    names.add("«" + base.getName() + "»");
                }
                // Several bases are named one by one (owner ruling 2026-11-23): the client sees
                // what the percentage is measured against.
                yield names == null || names.isEmpty() ? "база видалена" : "від " + String.join(", ", names);
            }
        };
    }

    private Totals computeTotals(List<EstimateItem> items) {
        BigDecimal works = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        BigDecimal materials = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        for (EstimateItem item : items) {
            BigDecimal line = amountOf(item);
            if (item.getType() == ItemType.WORK) {
                works = works.add(line);
            } else {
                materials = materials.add(line);
            }
        }
        return new Totals(works, materials, works.add(materials));
    }

    private record Totals(BigDecimal works, BigDecimal materials, BigDecimal grand) {}

    /**
     * Input bundle. {@code client} may be null when no client is linked.
     */
    public record PdfModel(
            User contractor,
            Project project,
            Client client,
            Estimate estimate,
            List<EstimateItem> items,
            /** Receipt photo bytes to append as a «ЧЕКИ» section; empty for the portal / no-receipt path. */
            List<byte[]> receiptImages,
            /** SHA-256 of a signature's snapshot (B-76), printed in the footer; null when unsigned. */
            String docHash,
            /** The logo decision a signature froze; null asks the feature guard. */
            Boolean branded
    ) {
        public PdfModel(User contractor, Project project, Client client, Estimate estimate,
                        List<EstimateItem> items, List<byte[]> receiptImages) {
            this(contractor, project, client, estimate, items, receiptImages, null, null);
        }

        /** Loads what the render reads, so it can run after the session has closed. */
        public PdfModel loaded() {
            Hibernate.initialize(contractor);
            Hibernate.initialize(project);
            Hibernate.initialize(client);
            Hibernate.initialize(estimate);
            return this;
        }

        public PdfModel withReceiptImages(List<byte[]> images) {
            return new PdfModel(contractor, project, client, estimate, items, images, docHash, branded);
        }

        public List<EstimateItem> workItems() {
            return items.stream().filter(i -> i.getType() == ItemType.WORK).toList();
        }

        public List<EstimateItem> materialItems() {
            return items.stream().filter(i -> i.getType() == ItemType.MATERIAL).toList();
        }
    }
}
