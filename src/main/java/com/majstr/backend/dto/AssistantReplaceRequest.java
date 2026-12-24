package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** «Це не та робота» (iteration-assistant-6): the row of HIS catalog the line or the question becomes. */
public record AssistantReplaceRequest(@NotNull UUID catalogItemId) {}
