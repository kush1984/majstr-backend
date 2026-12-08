package com.majstr.backend.service;

import com.majstr.backend.dto.FiscalIdentity;
import com.majstr.backend.entity.ProjectReceipt;
import com.majstr.backend.entity.WorkActReceipt;

/**
 * The ONE answer to «is this act receipt the same paper as that object receipt?» (iteration-receipt-link).
 *
 * <p>Two ways, both certain, neither a guess: the same complete printed fiscal identity (V134 — one fn +
 * one id is one slip from one till), or an explicit link by id (V235 — the master TOOK the object receipt
 * into the act, or answered «Так, це він»). The link is what a paper without a QR — a market stall, a
 * building base, a handwritten invoice — never had, and without it that paper was billed on the act AND
 * kept on the object.</p>
 *
 * <p>Every reader that settles, refuses or warns about a twin asks here, never a local copy of either
 * half: five places each re-stating «same paper» is how one of them drifts (B-21). The SQL twin clause in
 * {@code WorkActReceiptRepository.findOutOfPocketByOwnerAndPeriod} is the same rule in JPQL and must
 * change with this.</p>
 */
final class ReceiptTwins {

    private ReceiptTwins() {
    }

    static boolean same(WorkActReceipt actReceipt, ProjectReceipt objectReceipt) {
        if (objectReceipt.getId() != null && objectReceipt.getId().equals(actReceipt.getSourceProjectReceiptId())) {
            return true;
        }
        String key = FiscalIdentity.key(actReceipt.getFiscalFn(), actReceipt.getFiscalId());
        return key != null && key.equals(FiscalIdentity.key(objectReceipt.getFiscalFn(), objectReceipt.getFiscalId()));
    }

    /** The link alone — a pair the master joined by hand is a known twin, never a «duplicate» warning. */
    static boolean linked(WorkActReceipt actReceipt, ProjectReceipt objectReceipt) {
        return objectReceipt.getId() != null && objectReceipt.getId().equals(actReceipt.getSourceProjectReceiptId());
    }
}
