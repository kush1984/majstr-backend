package com.majstr.backend.dto;

import java.util.UUID;

/**
 * The master's answer to «Схоже, цей чек уже є в чеках обʼєкта — це він?» (iteration-receipt-link).
 *
 * @param projectReceiptId «Так, це він» — the object receipt this act receipt is the same paper as; the act
 *                         keeps its own photo. {@code null} = «Ні, інший»: the question is never asked again.
 */
public record WorkActReceiptTwinRequest(UUID projectReceiptId) {
}
