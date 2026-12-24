package com.majstr.backend.dto;

import jakarta.validation.constraints.Size;

/**
 * Body for POST /api/upgrade/interest — the painted-door "what do you need?" text. {@code trigger} = which door it came
 * from (PRO_PLUS — «Що б ти хотів у PRO+?», iteration-assistant-5); null = the PRO form, as before.
 */
public record UpgradeInterestRequest(@Size(max = 4000) String reason, @Size(max = 40) String trigger) {
    public UpgradeInterestRequest(String reason) {
        this(reason, null);
    }
}
