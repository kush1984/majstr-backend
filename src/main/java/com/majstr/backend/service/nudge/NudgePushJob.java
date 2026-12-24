package com.majstr.backend.service.nudge;

import com.majstr.backend.config.BackgroundErrors;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The morning run (iteration-assistant-4): 9:05 Kyiv, inside the owner's 9:00–20:00 window — at most one client
 * nudge per master per day. Its own bean, fail-soft: a bug here cannot touch anything else that runs at nine.
 */
@Component
@RequiredArgsConstructor
public class NudgePushJob {

    private final NudgeService nudges;

    @Scheduled(cron = "${app.nudges.push-cron:0 5 9 * * *}", zone = "Europe/Kyiv")
    public void push() {
        try {
            nudges.pushDue();
        } catch (RuntimeException e) {
            BackgroundErrors.capture("nudge push run", e);
        }
    }
}
