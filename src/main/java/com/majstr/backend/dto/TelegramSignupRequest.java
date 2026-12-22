package com.majstr.backend.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A new master after «Увійти через Telegram»: the one email field, plus the same first-touch attribution a
 * registration carries. Consent is the form's own line under the button, stamped on the new account.
 */
public record TelegramSignupRequest(
        @NotBlank @Size(max = 128) String signupToken,
        @NotBlank @Email @Size(max = 255) String email,
        @Size(max = 40) String ref,
        @Size(max = 40) String promoCode,
        @Size(max = 60) String utmSource,
        @Size(max = 60) String utmMedium,
        @Size(max = 100) String utmCampaign,
        @Size(max = 100) String referrerHost,
        @Size(max = 100) String entryPath
) {}
