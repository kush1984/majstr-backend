package com.majstr.backend.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * The one nudge on the home screen (iteration-assistant-4). The texts are the PWA's; this carries the facts only.
 *
 * @param kind           ESTIMATE_NOT_SENT / CLIENT_SILENT / ACT_NOT_SIGNED / CLIENT_OWES
 * @param entityId       the estimate, the act, or the object (CLIENT_OWES)
 * @param entityName     the estimate's or act's own name, if any
 * @param since          sent / last edited / completed — what the days count from
 * @param days           whole days since {@code since}, Kyiv
 * @param clientViewedAt the client last opened the page with it (CLIENT_SILENT) — «відкрив учора, але не підписав»
 * @param hasLink        the estimate went out as a link (else as text): «Нагадати клієнту» can re-send the link;
 *                       «Він погодився» is offered on CLIENT_SILENT only
 */
public record NudgeView(String kind, UUID entityId, UUID projectId, String projectName, String entityName,
                        Instant since, long days, Instant clientViewedAt, boolean hasLink) {}
