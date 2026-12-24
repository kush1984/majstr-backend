package com.majstr.backend.dto;

import java.util.UUID;

/** «Спробувати на прикладі»: the phone's attempt id, so a retry opens the same example (null = a new one). */
public record AssistantExampleRequest(UUID id) {}
