package com.majstr.backend.service;

import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.PaymentReceiptRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * What the client still owes on one object (V238, «Очікує оплату»): the contract less what he paid for
 * it, plus what he owes for material — the SAME figures the economy shows («За договором» −
 * «Оплачено за договором», and «Клієнт винен за матеріал»), so the object card and the economy never
 * name two different debts. Negative = he paid more than he owes (an overpayment).
 */
@Component
@RequiredArgsConstructor
public class ClientDebtCalculator {

    private final EstimateRepository estimateRepository;
    private final PaymentReceiptRepository paymentReceiptRepository;
    private final MaterialRefundCalculator refundCalculator;

    public BigDecimal owes(UUID projectId) {
        BigDecimal contracted = orZero(estimateRepository.sumIncomeCounted(projectId));
        MaterialRefundSplit split = refundCalculator.forObject(projectId);
        BigDecimal workPaid = split.workPaid(orZero(paymentReceiptRepository.sumByProjectId(projectId)));
        return contracted.subtract(workPaid).add(split.materialsOutstanding().max(BigDecimal.ZERO));
    }

    private static BigDecimal orZero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
