package com.majstr.backend.pdf;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deep review B7 (2026-12-23): small PDFs whose content inflates past what the heap holds, handed to every place
 * that opens an uploaded PDF, in a JVM with the production heap (-Xmx768m). Each must come back — refused or
 * degraded, never an OutOfMemoryError that takes the whole server with it.
 *
 * <ul>
 *   <li>{@code spaces} — 1.1 GB of whitespace (PDFBox skips it: the first version of this test, too weak alone);</li>
 *   <li>{@code lines} — the owner's (а): 20 MB of {@code (62 letters)Tj 0 -1 Td}, ~70 KB on disk — millions of
 *       glyphs, each a {@code TextPosition} kept by the text stripper;</li>
 *   <li>{@code string} — the owner's (б): ONE 600 MB string, built in memory by the parser before any glyph;</li>
 *   <li>{@code form} — (б) inside a Form XObject the page only draws.</li>
 * </ul>
 */
class PdfBombTest {

    static final List<String> BOMBS = List.of("spaces", "lines", "string", "form");
    static final List<String> ENTRIES = List.of("DocumentReader", "ProjectImportService.pdfText",
            "ProjectImportService.pageGuard", "SheetTiler");

    @TempDir static Path dir;

    @BeforeAll
    static void makeTheBombs() throws Exception {
        write("spaces", PdfBombs.spaces());
        write("lines", PdfBombs.lines());
        write("string", PdfBombs.string());
        write("form", PdfBombs.form());
        for (String bomb : BOMBS) {
            assertThat(Files.size(dir.resolve(bomb + ".pdf"))).as(bomb + " is small enough to upload")
                    .isLessThan(15L * 1024 * 1024);
        }
    }

    static Path bomb(String name) {
        return dir.resolve(name + ".pdf");
    }

    static Iterable<Arguments> everyBombAtEveryDoor() {
        List<Arguments> all = new ArrayList<>();
        for (String bomb : BOMBS) for (String entry : ENTRIES) all.add(Arguments.of(bomb, entry));
        return all;
    }

    @ParameterizedTest(name = "{0} → {1}")
    @MethodSource("everyBombAtEveryDoor")
    void anInflatingPdf_neverTakesTheHeap(String bomb, String entry) throws Exception {
        String log = probe(entry, bomb);
        assertThat(log).as(bomb + " → " + entry + ":\n" + tail(log)).contains("SURVIVED");
    }

    /** The control: inflated whole, the bomb does take the heap — so a survivor above really guarded itself. */
    @Test
    void theBombIsReal() throws Exception {
        assertThat(probe("Control", "spaces")).contains("DIED java.lang.OutOfMemoryError");
    }

    private static String probe(String entry, String bomb) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // The class path through an @argfile: on Windows it is longer than a command line may be.
        Path args = dir.resolve("probe.args");
        if (!Files.exists(args)) {
            Files.writeString(args, "-cp \"" + System.getProperty("java.class.path").replace("\\", "/") + "\"");
        }
        Path log = dir.resolve(bomb + "-" + entry + ".log");
        Process p = new ProcessBuilder(java, "-Xmx768m", "@" + args, PdfBombProbe.class.getName(), entry,
                bomb(bomb).toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean done = p.waitFor(120, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            return "STILL RUNNING after 2 min\n" + Files.readString(log);
        }
        return Files.readString(log);
    }

    private static void write(String name, byte[] pdf) throws IOException {
        Files.write(dir.resolve(name + ".pdf"), pdf);
    }

    private static String tail(String log) {
        return log.length() > 1500 ? log.substring(log.length() - 1500) : log;
    }
}
