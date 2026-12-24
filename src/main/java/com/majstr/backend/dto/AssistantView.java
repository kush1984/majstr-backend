package com.majstr.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One run of the assistant as the master sees it (iteration-assistant-2a): the step it stands at, the object and
 * estimate it made, what the price is made of, and the few things it did not hear. Every figure is read from the
 * estimate — the assistant computes nothing of its own.
 *
 * @param step           TELL / PRICE / SEND / DONE
 * @param waitingEmail   the words are kept, waiting for a confirmed email (FREE)
 * @param heardNothing   the last try found no position in what was said; the words are kept
 * @param sections       works by section, the estimate's own sums
 * @param approximate    positions priced with the market figure («орієнтовно»), not his own price
 * @param questions      what it did not hear — answered with one number, or left out
 * @param seconds        from the first word to «надіслано» (DONE only)
 * @param assumed        rows taken as the typical size because he named none («Укладання плитки 300х600»)
 * @param lines          every work line, so «Ціна» shows what was heard («14 м² × 250 ₴») and its quantity is
 *                       corrected right on the row
 * @param source         VOICE (told or typed) or SKETCH (made from the measurements, iteration-assistant-3)
 * @param choices        what was heard names one of his live objects: «Додати в «Садова 14» чи новий об'єкт?» —
 *                       nothing is made until he answers (empty otherwise)
 * @param busy           another request is reading the words right now — wait, do not send them again
 * @param sample         a run on the training sample («Спробувати на прикладі»): nothing of it goes to a client
 * @param addedByCheck   what the accepted FORGOT and CHEAP hints add, counting only lines still in the estimate
 *                       («Ви додали забуте: +N ₴»); zero = nothing to say
 * @param taught         the last «Це не та робота» correction, for its toast and «Скасувати»; null = none to undo
 * @param teachable      a line of this run carries his heard words — tapping its name can teach (the «Не та робота?»
 *                       line is shown only then)
 */
public record AssistantView(UUID id, String step, boolean waitingEmail, boolean heardNothing, UUID projectId,
                            String projectName, UUID estimateId, BigDecimal worksTotal, BigDecimal materialsTotal,
                            int positions, List<Section> sections, List<String> approximate,
                            List<Question> questions, Instant startedAt, Instant sentAt, String sentAs,
                            Long seconds, SecondEye secondEye, List<String> assumed, List<Line> lines,
                            String source, List<Choice> choices, boolean busy, boolean sample,
                            BigDecimal addedByCheck, Taught taught, boolean teachable) {

    /**
     * A correction that can still be undone. {@code words} — his words the pair was saved for (null = nothing was
     * remembered, the line was only replaced); {@code name} — the row of his catalog it is now.
     */
    public record Taught(String words, String name) {}

    /** One of his live objects the heard address or name matches; {@code readOnly} — it cannot take an estimate. */
    public record Choice(UUID projectId, String name, String address, boolean readOnly) {}

    public record Section(String name, BigDecimal total) {}

    /** One work line of the estimate; {@code section} is the name of the {@link Section} it sits in. */
    public record Line(UUID itemId, String section, String name, BigDecimal quantity, String unit,
                       BigDecimal unitPrice, BigDecimal total) {}

    /**
     * @param kind          QUANTITY (how many, {@code unit}) or PRICE (per {@code unit}) — one number either way
     * @param suggested     a QUANTITY question's pre-filled number: the one quantity he said in the same unit for
     *                      another position («демонтаж 14 м², монтаж нової» → 14), shown with {@code suggestedFrom} —
     *                      he still taps «Додати»; null when there is no single such number
     * @param suggestedFrom the position that number was said for
     * @param suggestedVia  MARKUP = the number is the metres of his «Розмітка на фото» («з розмітки»); null = another
     *                      position ({@code suggestedFrom})
     * @param offerRemember a PRICE question for a work not in his catalog: «Запам'ятати ціну в каталозі» is offered
     */
    public record Question(String key, String kind, String name, String unit, BigDecimal suggested,
                           String suggestedFrom, String suggestedVia, boolean offerRemember) {}

    /**
     * «Друге око» on «Перевірка» (iteration-assistant-2b). {@code visible} — the hints shown in full; FREE also gets
     * {@code teasedCount} more worth {@code teasedAmount}, behind PRO ({@code full} false). Null before «Перевірка».
     */
    public record SecondEye(List<Hint> visible, int teasedCount, BigDecimal teasedAmount, boolean full) {}

    /**
     * @param kind             FORGOT / CHEAP / MISMATCH
     * @param amount           what «Так» adds to the works total (negative = takes away)
     * @param state            SHOWN / ACCEPTED / REJECTED
     * @param quantityEditable a FORGOT row's quantity may be changed before «Так»
     * @param quantity         null = not known (the floor was not said): the card asks for it
     * @param price            the unit price «Так» adds at — the card recomputes the sum from his number
     */
    public record Hint(java.util.UUID id, String kind, String title, String detail, BigDecimal amount, String state,
                       boolean quantityEditable, BigDecimal quantity, String unit, BigDecimal price) {}
}
