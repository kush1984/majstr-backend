package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** What he did with a nudge that the server cannot see by itself — for the admin's figures only. */
public record NudgeActionRequest(@NotNull @Pattern(regexp = "REMIND_CLIENT|OPENED") String action) {}
