package com.majstr.backend.service;

import com.majstr.backend.config.BackgroundErrors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Old assistant runs (owner's fixes, 2026-12-23): a run that never became an estimate and was left for 30 days is
 * deleted; any other run left that long forgets his words — what he said and his words per line (V252). Daily, fail-soft.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantCleanupJob {

    static final int DAYS = 30;

    private final JdbcTemplate jdbc;

    @Scheduled(cron = "${app.assistant.cleanup-cron:0 40 3 * * *}", zone = "Europe/Kyiv")
    public void clean() {
        try {
            int deleted = jdbc.update("""
                    DELETE FROM assistant_session
                    WHERE step = 'TELL' AND estimate_id IS NULL AND updated_at < now() - make_interval(days => ?)
                    """, DAYS);
            int forgotten = jdbc.update("""
                    UPDATE assistant_session SET heard_text = NULL, line_words = NULL, undo = NULL
                    WHERE (heard_text IS NOT NULL OR line_words IS NOT NULL OR undo IS NOT NULL)
                      AND updated_at < now() - make_interval(days => ?)
                    """, DAYS);
            log.info("Assistant cleanup: {} abandoned runs deleted, {} runs' words forgotten", deleted, forgotten);
        } catch (RuntimeException e) {
            BackgroundErrors.capture("assistant cleanup", e);
        }
    }
}
