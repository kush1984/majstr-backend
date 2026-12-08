package com.majstr.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * An object receipt that MAY be the same paper as an act receipt photographed again (iteration-receipt-link,
 * the safety net): no fiscal identity on either side, not billed, not taken into another act, the same sum
 * to the kopeck, dated within three days. Only ever a question — «Схоже, цей чек уже є в чеках обʼєкта: …
 * це він?» — never linked automatically: equal sums on different papers are ordinary (B-21).
 *
 * @param date the paper's own date, else the day it was filed (Kyiv)
 */
public record WorkActReceiptPossibleTwin(UUID projectReceiptId, String label, BigDecimal amount, LocalDate date,
                                         boolean reimbursable) {
}
