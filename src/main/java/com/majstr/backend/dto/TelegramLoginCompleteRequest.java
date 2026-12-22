package com.majstr.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** What Telegram sent back to /auth/telegram/callback, and the tab's own secret (its hash went to /start). */
public record TelegramLoginCompleteRequest(
        @NotBlank @Size(max = 512) String code,
        @NotBlank @Size(max = 128) String state,
        @NotBlank @Size(max = 128) String browserSecret
) {}
