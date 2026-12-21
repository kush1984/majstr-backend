package com.majstr.backend.dto;

import java.util.List;

/**
 * The admin's view of the way from a PRO button to a payment: per trigger, who tapped, who reached
 * the monobank invoice and who paid — and the masters worth a personal letter.
 */
public record WarmMastersResponse(List<FunnelRow> funnel, List<WarmMaster> masters) {

    /**
     * One trigger's funnel, all time, {@code role = USER}. A payment is credited to the master's LAST
     * click within the 2 hours before its invoice was made; one with no such click is {@code NONE}.
     * {@code unverifiedNow} — of the clickers, whose email is unverified today (checkout refuses them).
     */
    public record FunnelRow(String trigger, long clicks, long masters, long unverifiedNow,
                            long openedInvoice, long paid) {}
}
