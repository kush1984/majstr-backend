package com.majstr.backend.dto;

import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.PaymentKind;
import com.majstr.backend.entity.PaymentStatus;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One of his own payments as the billing return page reads it (iteration-gtm-events): {@code paid} once the
 * verified webhook settled it, the amount charged in hryvnias, and what it bought — {@code PRO} (a checkout
 * or an auto-renewal) or {@code OBJECT} (one object without a subscription, V214). The return page reports
 * a purchase from this, never from a figure of its own.
 */
public record PaymentStatusResponse(
        UUID id,
        PaymentStatus status,
        boolean paid,
        BigDecimal amount,
        String currency,
        String kind
) {
    /** ISO 4217 numeric code the payments table stores for the hryvnia. */
    private static final int UAH = 980;

    public static PaymentStatusResponse from(Payment p) {
        return new PaymentStatusResponse(
                p.getId(),
                p.getStatus(),
                p.getStatus() == PaymentStatus.SUCCESS,
                p.getAmount(),
                p.getCcy() == UAH ? "UAH" : String.valueOf(p.getCcy()),
                p.getKind() == PaymentKind.OBJECT ? "OBJECT" : "PRO");
    }
}
