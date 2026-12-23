package com.majstr.backend.service;

import com.majstr.backend.exception.AiExtractionException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the model's answer turns into before {@link PaymentReceiptCheck} sees it (V217). */
class PaymentReceiptReaderTest {

    private final PaymentReceiptReader reader = new PaymentReceiptReader(null, new ObjectMapper());

    @Test
    void readsTheFields_normalisingIbanAndDate() {
        var read = reader.parse("""
                {"amount":"10 000,50","currency":"UAH","status":"success","date":"19.11.2026",
                 "recipientIban":"ua21 3223 1300 0002 6007 2335 6600 1","recipientCardLast4":"1234",
                 "recipientName":"Іван П."}""");

        assertThat(read.amount()).isEqualByComparingTo("10000.50");
        assertThat(read.status()).isEqualTo(PaymentReceiptReader.Status.SUCCESS);
        assertThat(read.date()).isEqualTo(LocalDate.of(2026, 11, 19));
        assertThat(read.recipientIban()).isEqualTo("UA213223130000026007233566001");
        assertThat(read.recipientCardLast4()).isEqualTo("1234");
    }

    @Test
    void theSentinelsBecomeNulls_andAMaskedLastFourIsNotGuessed() {
        var read = reader.parse("""
                {"amount":0,"currency":"","status":"maybe","date":"","recipientIban":"",
                 "recipientCardLast4":"**34","recipientName":""}""");

        assertThat(read.amount()).isNull();
        assertThat(read.currency()).isNull();
        assertThat(read.status()).isEqualTo(PaymentReceiptReader.Status.UNKNOWN);
        assertThat(read.date()).isNull();
        assertThat(read.recipientIban()).isNull();
        assertThat(read.recipientCardLast4()).isNull();
    }

    @Test
    void anUnusableAnswerIsAnExtractionFailure() {
        assertThatThrownBy(() -> reader.parse("not json")).isInstanceOf(AiExtractionException.class);
    }

    @Test
    void aFileThatIsNeitherPictureNorPdfIsNotSentAnywhere() {
        assertThatThrownBy(() -> reader.read("text/plain", new byte[] {1}))
                .isInstanceOf(AiExtractionException.class);
    }

    /**
     * Deep review B7: a receipt PDF is never opened here — every bomb goes to the model as the very bytes the client
     * sent, as a document; and the reader has no PDFBox in it at all.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"spaces", "lines", "string", "form"})
    void aReceiptPdf_goesToTheModelUnopened(String bomb) throws Exception {
        byte[] pdf = switch (bomb) {
            case "spaces" -> com.majstr.backend.pdf.PdfBombs.spaces();
            case "lines" -> com.majstr.backend.pdf.PdfBombs.lines();
            case "string" -> com.majstr.backend.pdf.PdfBombs.string();
            default -> com.majstr.backend.pdf.PdfBombs.form();
        };
        var extractors = org.mockito.Mockito.mock(com.majstr.backend.service.ai.AiExtractors.class);
        var extractor = org.mockito.Mockito.mock(com.majstr.backend.service.ai.JsonExtractor.class);
        org.mockito.Mockito.when(extractors.forFlow(com.majstr.backend.service.ai.AiFlow.PAYMENT_RECEIPT)).thenReturn(extractor);
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.List<com.majstr.backend.service.ai.AiInput>> input =
                org.mockito.ArgumentCaptor.forClass(java.util.List.class);
        org.mockito.Mockito.when(extractor.requestJson(input.capture(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyMap())).thenReturn("{\"amount\":0}");

        new PaymentReceiptReader(extractors, new ObjectMapper()).read("application/pdf", pdf);

        assertThat(input.getValue()).filteredOn(i -> i instanceof com.majstr.backend.service.ai.AiInput.Pdf)
                .singleElement().satisfies(i ->
                        assertThat(((com.majstr.backend.service.ai.AiInput.Pdf) i).bytes()).isSameAs(pdf));
    }

    @Test
    void theReaderNeverTouchesPdfBox() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/majstr/backend/service/PaymentReceiptReader.java"));
        assertThat(source).doesNotContain("org.apache.pdfbox").doesNotContain("SafePdf");
    }

    @Test
    void aReceiptPdfOverThreeMegabytes_isNotRead_norSentToTheModel() {
        // No extractors at all: a model call would be a NullPointerException, not TooLarge.
        assertThatThrownBy(() -> reader.read("application/pdf", new byte[PaymentReceiptReader.MAX_PDF_BYTES + 1]))
                .isInstanceOf(PaymentReceiptReader.TooLarge.class);
    }
}
