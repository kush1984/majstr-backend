package com.majstr.backend.service;

import com.majstr.backend.dto.FiscalIdentity;
import com.majstr.backend.entity.ProjectReceipt;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActReceipt;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.repository.ProjectReceiptRepository;
import com.majstr.backend.repository.WorkActReceiptRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One slip, one act (review B-79).
 *
 * <p>V134 made the same paper visible across the two receipt tables and {@code ActReceiptReconciler}
 * settles an object receipt against the act that bills it. What nothing refused was the SAME slip on
 * TWO acts: a receipt photographed once and attached to act 3 and again to act 4 was shown as a
 * «duplicate» warning on both and then billed on both — the client paid 4 800 ₴ for a 2 400 ₴
 * purchase, and {@code receipts_to_expenses} posted the cost twice as well.</p>
 *
 * <p>The identity is authoritative and asks nothing, exactly as V134 decided: one {@code fn} + one
 * {@code id} is one piece of paper, so there is no override flag to offer. The way out is to correct
 * the receipt — delete it from the act that should not carry it, or clear the code if the master
 * really did photograph two different papers whose codes we read wrongly.</p>
 *
 * <p><b>Only an already-SIGNED act counts.</b> Two OPEN acts cannot coexist on an object anyway, and
 * a REJECTED act bills nothing. Checked at the master's doors — the publish and {@code signOffline}
 * — and also at the portal signature, which is the one place where refusing the CLIENT is still
 * the lesser harm: the alternative is billing him twice for the same slip.</p>
 */
@Component
@RequiredArgsConstructor
public class ActReceiptDuplicateGuard {

    private final WorkActReceiptRepository receiptRepository;
    private final ProjectReceiptRepository projectReceipts;

    public void requireNoReceiptBilledElsewhere(WorkAct act) {
        requireNoLinkBilledElsewhere(act);
        Map<String, WorkActReceipt> signedElsewhere = new HashMap<>();
        for (WorkActReceipt r : receiptRepository.findIdentifiedByProjectId(act.getProject().getId())) {
            if (r.getWorkAct().getId().equals(act.getId())
                    || r.getWorkAct().getStatus() != WorkActStatus.SIGNED) {
                continue;
            }
            signedElsewhere.putIfAbsent(keyOf(r), r);
        }
        if (signedElsewhere.isEmpty()) {
            return;
        }
        for (WorkActReceipt mine : receiptRepository.findByWorkActIdNewestFirst(act.getId())) {
            if (!FiscalIdentity.complete(mine.getFiscalFn(), mine.getFiscalId())) {
                continue;
            }
            WorkActReceipt twin = signedElsewhere.get(keyOf(mine));
            if (twin != null) {
                throw new WorkActConflictException("error.work-act.receipt-already-billed",
                        "WORK_ACT_RECEIPT_ALREADY_BILLED");
            }
        }
    }

    /**
     * The same rule for a paper without a QR, joined by id (V235, {@link ReceiptTwins}): an object
     * receipt this act took must not already be billed on another act — stamped {@code billed_on_act_id},
     * or taken by a receipt on another SIGNED act. Same code as the fiscal case: it is the same mistake.
     */
    private void requireNoLinkBilledElsewhere(WorkAct act) {
        Set<UUID> mine = new HashSet<>();
        for (WorkActReceipt r : receiptRepository.findByWorkActIdNewestFirst(act.getId())) {
            if (r.getSourceProjectReceiptId() != null) {
                mine.add(r.getSourceProjectReceiptId());
            }
        }
        if (mine.isEmpty()) {
            return;
        }
        for (Object[] link : receiptRepository.findLinksByProjectId(act.getProject().getId())) {
            if (mine.contains((UUID) link[0]) && !act.getId().equals(link[1]) && link[3] == WorkActStatus.SIGNED) {
                throw alreadyBilled();
            }
        }
        for (ProjectReceipt source : projectReceipts.findAllById(mine)) {
            if (source.getBilledOnActId() != null && !source.getBilledOnActId().equals(act.getId())) {
                throw alreadyBilled();
            }
        }
    }

    private static WorkActConflictException alreadyBilled() {
        return new WorkActConflictException("error.work-act.receipt-already-billed",
                "WORK_ACT_RECEIPT_ALREADY_BILLED");
    }

    /** {@link FiscalIdentity} is the ONE definition of the key — never a local concatenation (B-21). */
    private static String keyOf(WorkActReceipt r) {
        return FiscalIdentity.key(r.getFiscalFn(), r.getFiscalId());
    }
}
