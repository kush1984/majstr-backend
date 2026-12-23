package com.majstr.backend.pdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Small PDFs that inflate past the heap (deep review B7) — see {@link PdfBombTest} for what each one aims at. */
public final class PdfBombs {

    private PdfBombs() {}

    /** 1.1 GB of whitespace. */
    public static byte[] spaces() throws IOException {
        return page(deflate(out -> {
            byte[] spaces = new byte[1 << 20];
            Arrays.fill(spaces, (byte) ' ');
            for (int i = 0; i < 1100; i++) out.write(spaces);
            out.write("BT /F1 12 Tf 72 720 Td (x) Tj ET".getBytes(StandardCharsets.US_ASCII));
        }), null);
    }

    /** The owner's (а): 20 MB of {@code (62 letters)Tj 0 -1 Td}. */
    public static byte[] lines() throws IOException {
        return page(deflate(out -> {
            out.write("BT /F1 12 Tf 72 720 Td ".getBytes(StandardCharsets.US_ASCII));
            byte[] line = ("(" + "a".repeat(62) + ")Tj 0 -1 Td ").getBytes(StandardCharsets.US_ASCII);
            for (long written = 0; written < 20L * 1024 * 1024; written += line.length) out.write(line);
            out.write("ET".getBytes(StandardCharsets.US_ASCII));
        }), null);
    }

    /** The owner's (б): one 600 MB string. */
    public static byte[] string() throws IOException {
        return page(deflate(PdfBombs::oneHugeString), null);
    }

    /** (б) inside a Form XObject the page draws. */
    public static byte[] form() throws IOException {
        return page(deflate(out -> out.write("q /Fx Do Q".getBytes(StandardCharsets.US_ASCII))),
                deflate(PdfBombs::oneHugeString));
    }

    private static void oneHugeString(OutputStream out) throws IOException {
        out.write("BT /F1 12 Tf 72 720 Td (".getBytes(StandardCharsets.US_ASCII));
        byte[] chunk = new byte[1 << 20];
        Arrays.fill(chunk, (byte) 'a');
        for (int i = 0; i < 600; i++) out.write(chunk);
        out.write(")Tj ET".getBytes(StandardCharsets.US_ASCII));
    }

    private interface Body {
        void write(OutputStream out) throws IOException;
    }

    private static byte[] deflate(Body body) throws IOException {
        ByteArrayOutputStream deflated = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(deflated, new Deflater(Deflater.BEST_COMPRESSION), 1 << 16)) {
            body.write(out);
        }
        return deflated.toByteArray();
    }

    /** One page with Helvetica; {@code form}, when given, is a Form XObject /Fx the content may draw. */
    private static byte[] page(byte[] content, byte[] form) throws IOException {
        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        String xobject = form == null ? "" : "/XObject<</Fx 5 0 R>>";
        pdf.write(("%PDF-1.4\n"
                + "1 0 obj <</Type/Catalog/Pages 2 0 R>> endobj\n"
                + "2 0 obj <</Type/Pages/Kids[3 0 R]/Count 1>> endobj\n"
                + "3 0 obj <</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents 4 0 R"
                + "/Resources<</Font<</F1<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>>>" + xobject + ">>>> endobj\n"
                + "4 0 obj <</Length " + content.length + "/Filter/FlateDecode>>\nstream\n")
                .getBytes(StandardCharsets.US_ASCII));
        pdf.write(content);
        pdf.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        if (form != null) {
            pdf.write(("5 0 obj <</Type/XObject/Subtype/Form/BBox[0 0 595 842]"
                    + "/Resources<</Font<</F1<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>>>>>"
                    + "/Length " + form.length + "/Filter/FlateDecode>>\nstream\n").getBytes(StandardCharsets.US_ASCII));
            pdf.write(form);
            pdf.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        }
        pdf.write("trailer <</Root 1 0 R>>\n%%EOF\n".getBytes(StandardCharsets.US_ASCII));
        return pdf.toByteArray();
    }
}
