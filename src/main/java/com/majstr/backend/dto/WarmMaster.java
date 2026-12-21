package com.majstr.backend.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A master who pushed against a FREE limit — the admin's «Впирались у ліміт — напиши їм» row.
 * {@code phone} is {@code users.phone} only: the number shared with the bot ({@code contact_phone}, V226)
 * stays out of this list by the owner's word.
 */
public record WarmMaster(
        UUID userId,
        String fullName,
        String email,
        String phone,
        String plan,
        String source,
        long objects,
        long estimates,
        long signedEstimates,
        long limitClicks,
        long totalClicks,
        /** Trigger → clicks, every trigger he tapped, most-tapped first. */
        Map<String, Long> clicksByTrigger,
        Instant lastActiveAt,
        boolean everPaid
) {}
