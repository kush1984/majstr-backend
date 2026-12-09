package com.majstr.backend.service;

import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActItem;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import com.majstr.backend.repository.WorkActRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * «Підсумковий акт» means the last one — and once the client has signed it, nothing else may still
 * become a document on that object (review B-62).
 *
 * <p>{@link WorkActCreator} has always refused a second act after a FINAL one, so the rule looked
 * closed. It was not: a REJECTED act is not an OPEN act, so the object could carry a rejected
 * interim act, get a FINAL act created, signed and paid — and the master could then move the
 * rejected one back to DRAFT and sign it too. The object ends up with an act dated after its own
 * closing act, and (before {@link ActLineBinder} capped quantities) with 120 м² closed on a 100 м²
 * position.</p>
 *
 * <p>The guard therefore sits on every door that can still turn a non-signed act into a signed one —
 * the move back to DRAFT, the publish to SENT and the offline signature. With the DRAFT move
 * refused, the other two are unreachable in practice; they carry the check anyway, for the same
 * reason {@link ActLineBinder#requireStillValid} runs at every door: the answer has to be the same
 * wherever it is asked, and a future path that forgets to ask is the bug this class exists to
 * prevent. The portal's own sign is deliberately NOT guarded — a SENT act cannot coexist with a
 * signed FINAL once publish refuses it, and an error the CLIENT cannot act on is worse than none.</p>
 */
@Component
@RequiredArgsConstructor
class ActFinalGuard {

    private final WorkActRepository workActRepository;
    private final WorkActItemRepository itemRepository;
    private final EstimateRepository estimateRepository;
    private final EstimateItemRepository estimateItemRepository;
    private final ActLineBinder lineBinder;

    /** Refuses when a SIGNED FINAL act other than this one already closed the object. */
    void requireObjectNotClosed(WorkAct act) {
        if (workActRepository.existsByProjectIdAndKindAndStatusAndIdNot(
                act.getProject().getId(), WorkActKind.FINAL, WorkActStatus.SIGNED, act.getId())) {
            throw new WorkActConflictException("error.work-act.final-signed", "WORK_ACT_FINAL_SIGNED");
        }
    }

    /**
     * A FINAL act may leave the master's hands only when it closes everything that is still open
     * (owner, 2026-12-09): every quantity-bearing line of every SIGNED ∧ counted estimate, less what
     * SIGNED acts and the master's own marks (V236) already closed, less this act's own quantities,
     * must come to zero. A master picked «Фінальний» by mistake with three estimates untouched, the
     * client signed, and the object was closed. Runs at publish and at the offline signature — the
     * two doors the master controls; an INTERIM act passes untouched.
     */
    void requireNothingLeftOpen(WorkAct act) {
        if (act.getKind() != WorkActKind.FINAL) {
            return;
        }
        Map<UUID, BigDecimal> own = new HashMap<>();
        for (WorkActItem item : itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(act.getId())) {
            if (item.getEstimateItemId() != null) {
                own.merge(item.getEstimateItemId(), item.getQuantity(), BigDecimal::add);
            }
        }
        if (anythingOpen(act.getProject().getId(), own)) {
            throw new WorkActConflictException("error.work-act.final-open", "WORK_ACT_FINAL_OPEN");
        }
    }

    /**
     * Whether any quantity-bearing line of the object's SIGNED ∧ counted estimates is still open once
     * SIGNED acts, the manual marks and {@code extra} (an act's own quantities, or none) are taken off.
     * Also asked after «Закрити позиції», to offer «Усе закрито — завершити обʼєкт?».
     */
    boolean anythingOpen(UUID projectId, Map<UUID, BigDecimal> extra) {
        Map<UUID, BigDecimal> closed = lineBinder.closedDone(projectId, lineBinder.signedDone(projectId));
        for (Estimate e : estimateRepository.findByProjectIdOrderByCreatedAtDesc(projectId)) {
            if (e.getStatus() != EstimateStatus.SIGNED || e.getKind() == EstimateKind.ADDENDUM
                    || !e.isCountInEconomy()) {
                continue;
            }
            for (EstimateItem it : estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(e.getId())) {
                if (it.getUnit() == Unit.PERCENT) {
                    continue; // a «%» line has no quantity to close
                }
                BigDecimal left = it.getQuantity()
                        .subtract(closed.getOrDefault(it.getId(), BigDecimal.ZERO))
                        .subtract(extra.getOrDefault(it.getId(), BigDecimal.ZERO));
                if (left.signum() > 0) {
                    return true;
                }
            }
        }
        return false;
    }
}
