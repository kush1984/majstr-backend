package com.majstr.backend.service;

import com.majstr.backend.dto.EstimateManualCloseRequest;
import com.majstr.backend.dto.EstimateManualCloseResponse;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateItemManualClose;
import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.exception.WorkActValidationException;
import com.majstr.backend.repository.EstimateItemManualCloseRepository;
import com.majstr.backend.repository.EstimateItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * «Закрити позиції» (V236, iteration-final-act): a master who does not close work with acts marks an
 * estimate line done — whole or part — from the economy. The mark counts as done for the acts'
 * remainder ({@link ActLineBinder#closedDone}), the estimate's chip and the owner's economy, and is
 * never shown to the client.
 *
 * <p>Only lines an act could close may be marked — the same rule as {@link ActLineBinder}: a SIGNED,
 * counted, non-ADDENDUM estimate, no «%» line, and never more than the acts left open. Like money and
 * status, it stays open on a read-only object: it records a fact, it does not edit the document.</p>
 */
@Service
@RequiredArgsConstructor
public class EstimateManualCloseService {

    private static final int QUANTITY_SCALE = 3;
    private static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    private final EstimateService estimateService;
    private final EstimateItemRepository estimateItemRepository;
    private final EstimateItemManualCloseRepository manualCloseRepository;
    private final ActLineBinder lineBinder;
    private final ActFinalGuard finalGuard;

    @Transactional(readOnly = true)
    public EstimateManualCloseResponse get(UUID estimateId, UUID ownerId) {
        Estimate estimate = requireCloseable(estimateService.loadOwned(estimateId, ownerId));
        return view(estimate);
    }

    @Transactional
    public EstimateManualCloseResponse save(UUID estimateId, EstimateManualCloseRequest req, UUID ownerId) {
        Estimate estimate = requireCloseable(estimateService.loadOwned(estimateId, ownerId));
        Map<UUID, EstimateItem> lines = new HashMap<>();
        for (EstimateItem it : estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId)) {
            lines.put(it.getId(), it);
        }
        Map<UUID, BigDecimal> byActs = lineBinder.signedDone(estimate.getProject().getId());
        for (EstimateManualCloseRequest.Line line : req.lines()) {
            EstimateItem item = lines.get(line.estimateItemId());
            if (item == null || item.getUnit() == Unit.PERCENT) {
                throw new WorkActValidationException(
                        "error.manual-close.not-closeable", "MANUAL_CLOSE_NOT_CLOSEABLE");
            }
            BigDecimal quantity = line.quantity().setScale(QUANTITY_SCALE, ROUNDING);
            if (quantity.signum() == 0) {
                manualCloseRepository.deleteById(item.getId());
                continue;
            }
            BigDecimal open = item.getQuantity().subtract(byActs.getOrDefault(item.getId(), BigDecimal.ZERO));
            if (quantity.compareTo(open) > 0) {
                throw new WorkActValidationException("error.manual-close.over", "MANUAL_CLOSE_OVER");
            }
            EstimateItemManualClose mark = manualCloseRepository.findById(item.getId())
                    .orElseGet(() -> EstimateItemManualClose.builder().estimateItemId(item.getId()).build());
            mark.setQuantity(quantity);
            manualCloseRepository.save(mark);
        }
        manualCloseRepository.flush();
        return view(estimate);
    }

    private EstimateManualCloseResponse view(Estimate estimate) {
        UUID projectId = estimate.getProject().getId();
        Map<UUID, BigDecimal> byActs = lineBinder.signedDone(projectId);
        Map<UUID, BigDecimal> manual = lineBinder.manualDone(projectId);
        List<EstimateManualCloseResponse.Line> out = new ArrayList<>();
        for (EstimateItem it : estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId())) {
            if (it.getUnit() == Unit.PERCENT) {
                continue; // a «%» line has no quantity to close
            }
            out.add(new EstimateManualCloseResponse.Line(
                    it.getId(), it.getType(), it.getName(), it.getCategory(), it.getUnit(), it.getUnitPrice(),
                    it.getQuantity(), byActs.get(it.getId()), manual.get(it.getId())));
        }
        boolean allClosed = !finalGuard.anythingOpen(projectId, Map.of());
        // «Очікує оплату» is a completion already asked for — the work side has nothing more to offer.
        boolean completed = estimate.getProject().getStatus() == ProjectStatus.COMPLETED
                || estimate.getProject().getStatus() == ProjectStatus.AWAITING_PAYMENT;
        return new EstimateManualCloseResponse(projectId, estimate.getName(), out, allClosed, completed);
    }

    /** The same estimates an act may close ({@link ActLineBinder}); anything else is not closeable. */
    private static Estimate requireCloseable(Estimate e) {
        if (e.getStatus() != EstimateStatus.SIGNED || !e.isCountInEconomy() || e.getKind() == EstimateKind.ADDENDUM) {
            throw new WorkActValidationException("error.manual-close.not-closeable", "MANUAL_CLOSE_NOT_CLOSEABLE");
        }
        return e;
    }
}
