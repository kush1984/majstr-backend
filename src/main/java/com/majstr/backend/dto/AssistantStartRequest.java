package com.majstr.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * «Розкажи — я заповню» (iteration-assistant-2a): what the master said or typed. {@code projectId} = an existing
 * object (from its «Що далі?»); null = a new object made from what he said.
 */
public record AssistantStartRequest(@NotBlank @Size(max = 4000) String text, UUID projectId, UUID id) {
    /**
     * {@code id} — made by the phone for this one attempt: a retry of the same attempt (a timeout, a double tap) is the
     * same run, never a second one, and the phone can read back exactly that run after an error.
     */
    public AssistantStartRequest(String text, UUID projectId) {
        this(text, projectId, null);
    }
}
