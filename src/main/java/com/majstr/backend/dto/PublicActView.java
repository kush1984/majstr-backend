package com.majstr.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The client-facing view of ONE work-completion act, reached by its {@code ?a=} share token. A
 * settled document the client reviews and signs — deliberately a fresh, minimal shape (not the
 * owner's {@code WorkActResponse}, which carries internal flags): only what the portal page renders.
 * Units are pre-formatted Ukrainian labels so the page prints them as-is.
 *
 * <p>Never carries anything the client shouldn't see: no economy figures, no other acts, no
 * estimate internals — just this act's own lines and totals.</p>
 */
public record PublicActView(
        String number,
        String title,         // optional stage name («Штукатурні роботи»)
        String kind,          // INTERIM / FINAL
        String status,        // SENT / SIGNED
        LocalDate issuedAt,
        LocalDate periodFrom,
        LocalDate periodTo,
        String contractRef,
        String objectName,
        String objectAddress,
        String contractorName,
        String clientName,
        List<Item> items,
        List<Receipt> receipts,
        BigDecimal total,
        BigDecimal receiptsTotal,
        BigDecimal advanceOffset,
        BigDecimal payable,
        String payableInWords,
        Instant signedAt,
        String signerName,
        /** The act's {@code @Version} at render time — the portal sends it back with the signature
         *  and a mismatch is refused (B-61). Every write to the act, its lines or its receipts
         *  moves it (B-60's {@code touch}), so it says «this is the document you were reading». */
        long version,
        /** The training sample (V197): the page shows «Навчальний приклад Majstr». */
        boolean sample,
        /** Where the client pays the master (V217) — null when the master filled none. */
        PayTo payTo,
        /** «Фото до акта» (V234), in the master's order; streamed from {@code …/photos/{photoId}/file?v=}. */
        List<Photo> photos
) {
    /** A photo the master put with the act; {@code v} changes whenever its picture does. */
    public record Photo(UUID photoId, String caption, boolean hiddenWorks, String v) {}

    public record Item(
            String name,
            String category,
            String estimateName,   // which estimate this line came from (null for additional works)
            String unit,           // pre-formatted label
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal
    ) {}

    /** A receipt or invoice re-billed on the act: the amount is what counts, the photo is the proof.
     *  {@code hasPhoto} tells the portal page whether to render a link to the image endpoint. */
    public record Receipt(
            UUID id,
            String label,
            LocalDate issuedAt,
            BigDecimal amount,
            /** Part of the receipt taken back to the shop (V115). {@code amount} stays what the
             *  photo says; what is billed is the difference, so the client can reconcile both. */
            BigDecimal returnedAmount,
            boolean hasPhoto,
            /** The receipt's positions are inside the act's own lines (round 2) — shown as proof,
             *  excluded from «Разом за чеками»: the amount is already billed by those lines. */
            boolean itemized
    ) {}
}
