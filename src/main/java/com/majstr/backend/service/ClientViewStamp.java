package com.majstr.backend.service;

import com.majstr.backend.config.BackgroundErrors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * The «відкрив» stamp itself (deep review A2, 2026-12-23): on its own pool, after the page's transaction is over, each
 * statement its own — never a second connection held inside the page, never a wait the client feels. Whatever goes
 * wrong (no connection, a lock, the pool full) is reported and forgotten.
 */
@Component
@RequiredArgsConstructor
public class ClientViewStamp {

    private final JdbcTemplate jdbc;

    @Async("metricsExecutor")
    public void stamp(List<UUID> estimateIds) {
        try {
            for (UUID id : estimateIds) {
                jdbc.update("""
                        UPDATE estimates SET client_viewed_at = now()
                        WHERE id = ? AND status IN ('SENT', 'DRAFT')
                          AND (client_viewed_at IS NULL OR client_viewed_at < now() - interval '10 minutes')
                        """, id);
            }
        } catch (RuntimeException e) {
            BackgroundErrors.capture("client view stamp", e);
        }
    }
}
