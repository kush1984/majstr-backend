package com.majstr.backend.entity;

public enum ProjectStatus {
    DRAFT,
    ESTIMATING,
    IN_PROGRESS,
    COMPLETED,
    CANCELLED,
    /** The work is closed (FINAL act signed or «Завершити»), but the client still owes money (V238):
     *  the object completes by itself when the payment that clears it is recorded. */
    AWAITING_PAYMENT
}
