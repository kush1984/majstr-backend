package com.majstr.backend.dto;

import java.util.UUID;

/**
 * «Додати в «Садова 14» чи новий об'єкт?» answered (owner's fixes, 2026-12-23): {@code projectId} = his object;
 * null = a new object made from what was heard.
 */
public record AssistantProjectRequest(UUID projectId) {}
