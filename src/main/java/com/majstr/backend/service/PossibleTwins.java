package com.majstr.backend.service;

import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.dto.FiscalIdentity;
import com.majstr.backend.dto.WorkActReceiptPossibleTwin;
import com.majstr.backend.entity.ProjectReceipt;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActReceipt;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.repository.ProjectReceiptRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The safety net for a paper photographed twice anyway (iteration-receipt-link): an act receipt with no
 * fiscal code and no link, whose sum and date match an object receipt that is still free, is ASKED about
 * — «Схоже, цей чек уже є в чеках обʼєкта … це він?». Never linked automatically: two papers for the
 * same sum within a week are ordinary on a site, and settling one against the other costs money (B-21).
 *
 * <p>Asked only while the act is not signed, only for a priced receipt, and never again after «Ні,
 * інший» ({@code twin_dismissed}).</p>
 */
@Component
@RequiredArgsConstructor
class PossibleTwins {

    /** ±3 days: a slip read the same evening, or filed on the object a few days after the market. */
    static final long WINDOW_DAYS = 3;

    private final ProjectReceiptRepository projectReceipts;

    /** The candidates for each of {@code receipts} (all of one act), keyed by act receipt id; absent = none. */
    Map<UUID, List<WorkActReceiptPossibleTwin>> forAct(WorkAct act, List<WorkActReceipt> receipts,
                                                       ReceiptIdentityIndex.Twins twins) {
        if (act.getStatus() == WorkActStatus.SIGNED || receipts.stream().noneMatch(PossibleTwins::asks)) {
            return Map.of();
        }
        List<ProjectReceipt> free = projectReceipts.findTwinCandidates(act.getProject().getId()).stream()
                .filter(p -> !twins.taken(p.getId()))
                .toList();
        Map<UUID, List<WorkActReceiptPossibleTwin>> out = new HashMap<>();
        for (WorkActReceipt r : receipts) {
            if (!asks(r)) {
                continue;
            }
            LocalDate day = dayOf(r.getIssuedAt(), r.getCreatedAt());
            List<WorkActReceiptPossibleTwin> found = free.stream()
                    .filter(p -> p.getAmount().compareTo(r.getAmount()) == 0)
                    .filter(p -> Math.abs(ChronoUnit.DAYS.between(day, dayOf(p.getIssuedAt(), p.getCreatedAt())))
                            <= WINDOW_DAYS)
                    .map(p -> new WorkActReceiptPossibleTwin(p.getId(), p.getLabel(), p.getAmount(),
                            dayOf(p.getIssuedAt(), p.getCreatedAt()), p.isReimbursable()))
                    .toList();
            if (!found.isEmpty()) {
                out.put(r.getId(), found);
            }
        }
        return out;
    }

    /** Only a priced paper with no code, no link and no «Ні, інший» is worth a question. */
    private static boolean asks(WorkActReceipt r) {
        return r.getSourceProjectReceiptId() == null
                && !r.isTwinDismissed()
                && r.getAmount() != null && r.getAmount().signum() > 0
                && FiscalIdentity.key(r.getFiscalFn(), r.getFiscalId()) == null;
    }

    private static LocalDate dayOf(LocalDate issued, Instant created) {
        if (issued != null) {
            return issued;
        }
        return (created == null ? Instant.now() : created).atZone(LocalizationConfig.ZONE).toLocalDate();
    }
}
