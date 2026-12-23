package com.majstr.backend.pdf;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.filter.Filter;
import org.apache.pdfbox.filter.FilterFactory;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Set;

/**
 * The one door through which a master's imported PDF is opened (deep review B7, 2026-12-23). A file of a few hundred KB can
 * inflate to gigabytes: one 600 MB string is built whole by the content parser before any glyph is drawn, and 20 MB of
 * short {@code Tj} lines become millions of glyphs the text stripper keeps. Both took the server's heap. So, before
 * anything parses a page, the inflated size of everything a page draws — its content streams, every Form XObject it
 * can reach and its annotations' appearances — is COUNTED, streaming, and given up past the limit; and text is
 * extracted under a glyph limit. Over a limit = {@link TooHeavy}: the caller treats the file as unreadable and never
 * sends it to a model either.
 *
 * <p>Used by the master's imports (signed in). Not counted, a known remainder (open-questions): a gigabyte hidden in
 * a font program ({@code FontFile2}), a {@code ToUnicode} map, or an object stream ({@code ObjStm}, inflated by
 * {@code Loader.loadPDF} itself, before any measuring); images (a scanned page is mostly image). A client's receipt
 * never comes here — it goes to the model unopened.</p>
 */
public final class SafePdf {

    /** What one kind of upload may hold. Bytes are INFLATED bytes. */
    public record Limits(int maxPages, long maxPageBytes, long maxTotalBytes, int maxGlyphs) {}

    /** An estimate or price list a master imports (the reader caps pages at 20 itself). */
    public static final Limits DOCUMENT = new Limits(Integer.MAX_VALUE, 16L << 20, 64L << 20, 200_000);
    /**
     * A sheet of a design album (plans, schedules): CAD exports draw every line as an operator, so a real sheet's
     * content runs to tens of MB inflated. 64 MB a page, 256 MB a file (the importer caps pages at 10).
     */
    public static final Limits DRAWINGS = new Limits(Integer.MAX_VALUE, 64L << 20, 256L << 20, 200_000);

    /** Over a limit: unreadable for us, and not to be sent to a model. */
    public static final class TooHeavy extends RuntimeException {
        public TooHeavy(String what) {
            super("PDF too heavy: " + what);
        }
    }

    private SafePdf() {}

    /** Opens and measures it; the caller closes the document. {@link IOException} = not a PDF we can parse. */
    public static PDDocument open(byte[] bytes, Limits limits) throws IOException {
        PDDocument doc = Loader.loadPDF(bytes);
        try {
            measure(doc, limits);
            return doc;
        } catch (IOException | RuntimeException e) {
            doc.close();
            throw e;
        }
    }

    /** The text, page by page, under the glyph limit. */
    public static String text(PDDocument doc, Limits limits) throws IOException {
        return new CappedStripper(limits.maxGlyphs()).getText(doc);
    }

    static void measure(PDDocument doc, Limits limits) throws IOException {
        int pages = doc.getNumberOfPages();
        if (pages > limits.maxPages()) {
            throw new TooHeavy(pages + " pages");
        }
        Counter total = new Counter(limits.maxTotalBytes(), "the file");
        for (PDPage page : doc.getPages()) {
            Counter perPage = new Counter(limits.maxPageBytes(), "a page");
            Set<COSBase> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            Iterator<PDStream> contents = page.getContentStreams();
            while (contents.hasNext()) {
                count(contents.next().getCOSObject(), seen, perPage, total);
            }
            forms(page.getResources(), seen, perPage, total);
            for (PDAnnotation annotation : page.getAnnotations()) {
                PDAppearanceStream look = annotation.getNormalAppearanceStream();
                if (look != null) {
                    count(look.getCOSObject(), seen, perPage, total);
                    forms(look.getResources(), seen, perPage, total);
                }
            }
        }
    }

    /** Every Form XObject these resources reach, nested ones too; each stream once (a form may draw itself). */
    private static void forms(PDResources resources, Set<COSBase> seen, Counter page, Counter total) throws IOException {
        if (resources == null) {
            return;
        }
        for (COSName name : resources.getXObjectNames()) {
            PDXObject xobject;
            try {
                xobject = resources.getXObject(name);
            } catch (IOException e) {
                continue; // a broken entry draws nothing
            }
            if (xobject instanceof PDFormXObject form && !seen.contains(form.getCOSObject())) {
                count(form.getCOSObject(), seen, page, total);
                forms(form.getResources(), seen, page, total);
            }
        }
    }

    /**
     * Inflates the stream into a counter, never into memory: PDFBox's own {@code createInputStream()} /
     * {@code createView()} decode the WHOLE stream into a heap buffer first — the very thing a bomb aims at. Each
     * filter of the chain decodes into the next; every stage but the last is held, but only up to the page limit.
     */
    private static void count(COSStream stream, Set<COSBase> seen, Counter page, Counter total) throws IOException {
        if (!seen.add(stream)) {
            return;
        }
        List<COSName> filters = filters(stream);
        InputStream in = stream.createRawInputStream();
        try {
            for (int i = 0; i < filters.size(); i++) {
                Filter filter = FilterFactory.INSTANCE.getFilter(filters.get(i));
                if (i == filters.size() - 1) {
                    filter.decode(in, new CountingSink(page, total), stream, i);
                } else {
                    BoundedBuffer next = new BoundedBuffer(page.limit);
                    filter.decode(in, next, stream, i);
                    in.close();
                    in = new ByteArrayInputStream(next.toByteArray());
                }
            }
            if (filters.isEmpty()) {
                in.transferTo(new CountingSink(page, total));
            }
        } finally {
            in.close();
        }
    }

    private static List<COSName> filters(COSStream stream) {
        COSBase f = stream.getDictionaryObject(COSName.FILTER);
        if (f instanceof COSName name) {
            return List.of(name);
        }
        List<COSName> out = new ArrayList<>();
        if (f instanceof COSArray array) {
            for (int i = 0; i < array.size(); i++) {
                if (array.getObject(i) instanceof COSName name) {
                    out.add(name);
                }
            }
        }
        return out;
    }

    /** Counts what is written to it, stores nothing. */
    private static final class CountingSink extends OutputStream {
        private final Counter page;
        private final Counter total;

        CountingSink(Counter page, Counter total) {
            this.page = page;
            this.total = total;
        }

        @Override
        public void write(int b) {
            page.add(1);
            total.add(1);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            page.add(len);
            total.add(len);
        }
    }

    /** An intermediate stage of a filter chain, refused past the page limit. */
    private static final class BoundedBuffer extends ByteArrayOutputStream {
        private final long limit;

        BoundedBuffer(long limit) {
            this.limit = limit;
        }

        @Override
        public synchronized void write(int b) {
            check(1);
            super.write(b);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            check(len);
            super.write(b, off, len);
        }

        private void check(int more) {
            if (count + (long) more > limit) {
                throw new TooHeavy("a filter stage inflates past " + (limit >> 20) + " MB");
            }
        }
    }

    private static final class Counter {
        final long limit;
        private final String what;
        private long bytes;

        Counter(long limit, String what) {
            this.limit = limit;
            this.what = what;
        }

        void add(long n) {
            bytes += n;
            if (bytes > limit) {
                throw new TooHeavy(what + " inflates past " + (limit >> 20) + " MB");
            }
        }
    }

    /** Stops at the glyph limit instead of keeping millions of {@code TextPosition}s. */
    private static final class CappedStripper extends PDFTextStripper {
        private int left;

        CappedStripper(int maxGlyphs) {
            this.left = maxGlyphs;
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            if (--left < 0) {
                throw new TooHeavy("more text than a document of this kind holds");
            }
            super.processTextPosition(text);
        }
    }
}
