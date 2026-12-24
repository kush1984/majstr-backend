package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;

/** «Я → Підказки»: one kind switched on or off. */
public record NudgePrefRequest(@NotNull Boolean enabled) {}
