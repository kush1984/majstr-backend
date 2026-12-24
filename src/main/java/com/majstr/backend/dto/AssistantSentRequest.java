package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * The price went to the client (iteration-assistant-2a): as TEXT or a PDF without a link (the estimate keeps DRAFT
 * and gets {@code text_sent_at}), or with the signing LINK (the share flow's own mark-sent already moved it to SENT).
 */
public record AssistantSentRequest(@NotNull @Pattern(regexp = "TEXT|LINK|PDF") String as) {
}
