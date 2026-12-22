package com.majstr.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * «Увійти через Telegram» starts: the SHA-256 (hex) of a secret only this browser tab holds. The sign-in is
 * finished only by whoever shows that secret — a link that someone else started opens in another browser
 * and goes nowhere.
 */
public record TelegramLoginStartRequest(
        @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String browserHash
) {}
