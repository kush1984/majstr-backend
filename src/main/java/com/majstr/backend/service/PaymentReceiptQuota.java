package com.majstr.backend.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * How many client receipts may be read by the model on ONE master's bill in a day (deep review C5). The shared
 * {@code AiFlowBudget} is a ceiling for everyone; this one stops a single portal link — anyone can open it — from
 * spending a master's share. Counted from {@code ai_call} (one row per call, V245), so it needs no state of its own.
 */
@Component
public class PaymentReceiptQuota {

    private final JdbcTemplate jdbc;
    private final int perMasterPerDay;

    public PaymentReceiptQuota(JdbcTemplate jdbc,
                               @Value("${app.ai.payment-receipt-per-master-per-day:30}") int perMasterPerDay) {
        this.jdbc = jdbc;
        this.perMasterPerDay = perMasterPerDay;
    }

    /** Whether one more receipt of this master's objects may be read now. */
    public boolean allows(UUID ownerId) {
        Long used = jdbc.queryForObject("""
                SELECT count(*) FROM ai_call
                WHERE user_id = ? AND flow = 'PAYMENT_RECEIPT' AND created_at > now() - interval '1 day'
                """, Long.class, ownerId);
        return used == null || used < perMasterPerDay;
    }
}
