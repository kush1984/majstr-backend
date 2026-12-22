package com.majstr.backend.service.ai;

/** A model's JSON together with what the call used — the usage feeds the per-call accounting only. */
public record AiReply(String json, AiUsage usage) {
}
