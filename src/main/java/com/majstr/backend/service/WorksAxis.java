package com.majstr.backend.service;

import com.majstr.backend.dto.ObjectEconomyActsResponse;
import com.majstr.backend.repository.EstimateItemManualCloseRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.PaymentReceiptRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import com.majstr.backend.repository.WorkActReceiptRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The object's FREE-visible works axis (acts iteration): contracted / accepted-by-acts / received /
 * closed by hand. The ONE computation behind the economy's «За договором · Виконано · Отримано» and
 * the progress line on an object's card (object-card-progress) — two screens, one set of figures.
 * Not owner-checked: every caller has loaded the object as its owner already.
 */
@Component
@RequiredArgsConstructor
public class WorksAxis {

    private final EstimateRepository estimateRepository;
    private final WorkActItemRepository workActItemRepository;
    private final WorkActReceiptRepository workActReceiptRepository;
    private final PaymentReceiptRepository paymentReceiptRepository;
    private final EstimateItemManualCloseRepository manualCloseRepository;
    private final MaterialRefundCalculator refundCalculator;

    /** The same {@code sumIncomeCounted} the payments summary uses for «За договором», so the two
     *  figures never disagree. */
    public ObjectEconomyActsResponse of(UUID objectId) {
        BigDecimal contracted = estimateRepository.sumIncomeCounted(objectId);
        // Lines + re-billed receipts: both are on the act the client signed, and both were absorbed
        // into «За договором» by ActAddendumCreator — count one without the other and the axis lies.
        BigDecimal accepted = workActItemRepository.sumSignedActLineTotals(objectId)
                .add(workActReceiptRepository.sumSignedActReceipts(objectId));
        // Payment for the WORK only: the client's material money is his, not progress on the
        // contract (object-money iteration) — the same split «Залишок» is measured with.
        BigDecimal received = refundCalculator.forObject(objectId)
                .workPaid(paymentReceiptRepository.sumByProjectId(objectId));
        // The master's own «Закрити позиції» marks (V236) — work done without an act, owner-only.
        BigDecimal manual = manualCloseRepository.sumClosedValue(objectId);
        return new ObjectEconomyActsResponse(contracted, accepted, received, manual);
    }
}
