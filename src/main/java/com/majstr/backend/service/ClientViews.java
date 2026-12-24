package com.majstr.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * «Відкрив учора, але не підписав» (iteration-assistant-4): stamps {@code estimates.client_viewed_at} when a client
 * page showing the estimate is read — the per-estimate link and the project portal, never the master's preview. The
 * page's data is fetched by its JavaScript, which a link-preview bot (Viber, Telegram) does not run, so a preview
 * card never counts as «відкрив». At most once per 10 minutes per estimate.
 *
 * <p>Deep review A1/A2 (2026-12-23): the stamp used to run in a REQUIRES_NEW transaction inside the page's own — a
 * second connection held by the page, and when the page was a signature's answer, an UPDATE waiting on the row the
 * signature had locked until the 30 s statement timeout. Now it is handed to {@link ClientViewStamp} after the page's
 * transaction commits (or at once, outside one), on its own pool; a signature's answer does not stamp at all.</p>
 */
@Component
@RequiredArgsConstructor
public class ClientViews {

    private final AfterCommit afterCommit;
    private final ClientViewStamp stamp;

    public void opened(Collection<UUID> estimateIds) {
        if (estimateIds.isEmpty()) return;
        List<UUID> ids = List.copyOf(estimateIds);
        afterCommit.run(() -> stamp.stamp(ids));
    }
}
