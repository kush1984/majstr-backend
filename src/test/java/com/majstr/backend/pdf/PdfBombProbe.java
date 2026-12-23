package com.majstr.backend.pdf;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Run in a child JVM with a small heap by {@link PdfBombTest}: hands the bomb to ONE real PDF entry point (by
 * reflection — they are private) and prints {@code SURVIVED} if the call came back, whatever it answered.
 */
public final class PdfBombProbe {

    public static void main(String[] args) throws Exception {
        byte[] pdf = Files.readAllBytes(Path.of(args[1]));
        try {
            switch (args[0]) {
                case "DocumentReader" -> call("com.majstr.backend.service.importer.DocumentReader", "pdfText", instance(
                        "com.majstr.backend.service.importer.DocumentReader"), pdf);
                case "ProjectImportService.pdfText" -> call("com.majstr.backend.service.measurement.ProjectImportService",
                        "pdfText", instance("com.majstr.backend.service.measurement.ProjectImportService"), pdf);
                case "ProjectImportService.pageGuard" -> call("com.majstr.backend.service.measurement.ProjectImportService",
                        "pageGuard", instance("com.majstr.backend.service.measurement.ProjectImportService"), pdf);
                case "SheetTiler" -> {
                    Method m = Class.forName("com.majstr.backend.service.measurement.SheetTiler")
                            .getDeclaredMethod("tiles", byte[].class, String.class);
                    m.setAccessible(true);
                    m.invoke(null, pdf, "x");
                }
                case "Control" -> {
                    // Proves the file is a real bomb: open it and inflate its page whole.
                    try (var doc = org.apache.pdfbox.Loader.loadPDF(pdf);
                         var in = doc.getPage(0).getContents()) {
                        System.out.println("pages " + doc.getNumberOfPages() + ", inflated " + in.readAllBytes().length);
                    } catch (Error e) {
                        System.out.println("DIED " + e);
                        System.exit(3);
                    }
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Error) {
                System.out.println("DIED " + cause);
                StackTraceElement[] st = cause.getStackTrace();
                for (int i = 0; i < Math.min(25, st.length); i++) System.out.println("  at " + st[i]);
                System.exit(3);
            }
            // an exception the caller handles is a survival
            System.out.println("refused: " + e.getCause());
        }
        System.out.println("SURVIVED");
        System.exit(0);
    }

    private static Object instance(String type) throws Exception {
        var field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Object unsafe = field.get(null);
        return unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, Class.forName(type));
    }

    private static void call(String type, String name, Object target, byte[] pdf) throws Exception {
        Method m = Class.forName(type).getDeclaredMethod(name, byte[].class);
        m.setAccessible(true);
        m.invoke(target, pdf);
    }
}
