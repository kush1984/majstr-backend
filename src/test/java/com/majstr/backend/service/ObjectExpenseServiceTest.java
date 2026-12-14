package com.majstr.backend.service;

import com.majstr.backend.dto.ExpenseRequest;
import com.majstr.backend.dto.ExpenseResponse;
import com.majstr.backend.dto.ObjectEconomyMaterialsResponse;
import com.majstr.backend.dto.ObjectEconomyResponse;
import com.majstr.backend.dto.PaymentsSummaryResponse;
import com.majstr.backend.entity.ExpenseCategory;
import com.majstr.backend.entity.ExpenseSource;
import com.majstr.backend.entity.ObjectExpense;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.ExpenseLinkedToReceiptException;
import com.majstr.backend.feature.DefaultFeatureGuard;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ObjectExpenseRepository;
import com.majstr.backend.repository.PaymentReceiptRepository;
import com.majstr.backend.repository.ProjectReceiptRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import com.majstr.backend.repository.WorkActReceiptRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ObjectExpenseServiceTest {

    @Mock ObjectExpenseRepository expenseRepository;
    @Mock EstimateRepository estimateRepository;
    @Mock com.majstr.backend.repository.EstimateItemRepository estimateItemRepository;
    @Mock ProjectService projectService;
    @Mock UserRepository userRepository;
    @Mock PaymentService paymentService;
    @Mock WorkActItemRepository workActItemRepository;
    @Mock com.majstr.backend.repository.EstimateItemManualCloseRepository manualCloseRepository;
    @Mock WorkActReceiptRepository workActReceiptRepository;
    @Mock PaymentReceiptRepository paymentReceiptRepository;
    @Mock ProjectReceiptRepository projectReceiptRepository;
    @Mock MaterialRefundCalculator refundCalculator;
    @Mock ReopenGuard reopenGuard;

    // The REAL gate (backed by PlanConfig) so the PRO/FREE decision is genuinely tested.
    private final DefaultFeatureGuard featureGuard = new DefaultFeatureGuard();

    private ObjectExpenseService service() {
        // The REAL works axis over the mocked repositories: the economy's figures are what it is about.
        WorksAxis worksAxis = new WorksAxis(estimateRepository, workActItemRepository, workActReceiptRepository,
                paymentReceiptRepository, manualCloseRepository, refundCalculator);
        return new ObjectExpenseService(expenseRepository, estimateRepository, estimateItemRepository, projectService,
                userRepository, featureGuard, paymentService, workActItemRepository, projectReceiptRepository,
                refundCalculator, reopenGuard, worksAxis);
    }

    /** The works axis sums two queries (act lines + act receipts) and adds them — both are
     *  COALESCE'd in SQL, so a mock must return a number, never null. */
    private void actsAxisZero(UUID object) {
        given(workActItemRepository.sumSignedActLineTotals(object)).willReturn(BigDecimal.ZERO);
        given(workActReceiptRepository.sumSignedActReceipts(object)).willReturn(BigDecimal.ZERO);
        // «Отримано» on this axis is work money only (object-money iteration), so it now subtracts
        // the material split from the received sum — which, COALESCE'd in SQL, is never null.
        given(paymentReceiptRepository.sumByProjectId(object)).willReturn(BigDecimal.ZERO);
    }

    /** The materials axis (V129) is FREE-visible and computed unconditionally, so every economy
     *  test walks through it. Since B-65 the two sums it needs come from one calculator, so that is
     *  what a test stubs — the split it hands back is never null. */
    private void materialsAxisZero(UUID object) {
        given(refundCalculator.forObject(object))
                .willReturn(MaterialRefundSplit.of(BigDecimal.ZERO, BigDecimal.ZERO));
    }

    private void user(UUID id, Plan plan) {
        given(userRepository.findById(id)).willReturn(Optional.of(User.builder().id(id).plan(plan).build()));
    }

    private Project object(ProjectStatus status) {
        Project p = new Project();
        p.setStatus(status);
        return p;
    }

    private static PaymentsSummaryResponse payments(BigDecimal received) {
        return payments(BigDecimal.ZERO, received);
    }

    private static PaymentsSummaryResponse payments(BigDecimal contractedTotal, BigDecimal received) {
        return new PaymentsSummaryResponse(contractedTotal, received, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, received, BigDecimal.ZERO, List.of());
    }

    /**
     * The materials card asks for what is still OWED, not for what was spent (review B-65). It used
     * to show the gross receivable, so a client who had already handed the 2 000 ₴ back was asked
     * for it again on the very screen that had just counted his payment.
     */
    @Test
    void theMaterialsAxisAsksForWhatIsStillOwed() {
        UUID owner = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        user(owner, Plan.PRO);
        given(projectService.loadOwned(object, owner)).willReturn(object(ProjectStatus.IN_PROGRESS));
        actsAxisZero(object);
        given(refundCalculator.forObject(object)).willReturn(
                MaterialRefundSplit.of(new BigDecimal("800.00"), new BigDecimal("2000.00")));
        given(paymentService.summaryUnchecked(object)).willReturn(payments(BigDecimal.ZERO));

        ObjectEconomyMaterialsResponse materials = service().economy(object, owner).materials();

        // The receipts themselves are unchanged — it is the ASK that moves.
        assertThat(materials.reimbursable()).isEqualByComparingTo("2000.00");
        assertThat(materials.refundApplied()).isEqualByComparingTo("800.00");
        assertThat(materials.outstanding()).isEqualByComparingTo("1200.00");
    }

    /** The works axis «Отримано» is payment for the WORK: money «на матеріал» is the client's. */
    @Test
    void theWorksAxisLeavesTheClientsMaterialMoneyOut() {
        UUID owner = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        user(owner, Plan.PRO);
        given(projectService.loadOwned(object, owner)).willReturn(object(ProjectStatus.IN_PROGRESS));
        actsAxisZero(object);
        given(paymentReceiptRepository.sumByProjectId(object)).willReturn(new BigDecimal("5000.00"));
        given(refundCalculator.forObject(object)).willReturn(
                MaterialRefundSplit.of(new BigDecimal("800.00"), BigDecimal.ZERO));
        given(paymentService.summaryUnchecked(object)).willReturn(payments(BigDecimal.ZERO));

        assertThat(service().economy(object, owner).acts().received()).isEqualByComparingTo("4200.00");
    }

    // ---- FREE/PRO split on economy() ---------------------------------------

    @Test
    void freeUser_economy_getsPaymentsTooForNow_andNeverInternals() {
        // TEMPORARY business decision — see the comment on Plan.FREE in PlanConfig: economy
        // opened up to FREE (previously: FREE saw only the signed-acts panels, nothing past
        // them) while the AI-calling flows are hidden in the PWA to cut AI spend.
        UUID owner = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        user(owner, Plan.FREE);
        given(projectService.loadOwned(object, owner)).willReturn(object(ProjectStatus.IN_PROGRESS));
        actsAxisZero(object);
        materialsAxisZero(object);
        given(paymentService.summaryUnchecked(object)).willReturn(payments(BigDecimal.ZERO));

        ObjectEconomyResponse eco = service().economy(object, owner);

        assertThat(eco.payments()).isNotNull();
        // internals is ALWAYS null since review B-85 — «Прибуток» left the object with the
        // crew-margin iteration and nothing has read the field since.
        assertThat(eco.internals()).isNull();
    }

    @Test
    void proUser_economy_getsPaymentsAndNeverInternals() {
        UUID owner = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        user(owner, Plan.PRO);
        given(projectService.loadOwned(object, owner)).willReturn(object(ProjectStatus.IN_PROGRESS));
        actsAxisZero(object);
        materialsAxisZero(object);
        given(paymentService.summaryUnchecked(object)).willReturn(payments(BigDecimal.ZERO));

        ObjectEconomyResponse eco = service().economy(object, owner);

        assertThat(eco.payments()).isNotNull();
        // internals is ALWAYS null since review B-85 — «Прибуток» left the object with the
        // crew-margin iteration and nothing has read the field since.
        assertThat(eco.internals()).isNull();
    }

    @Test
    void expenseJournal_alsoAllowsFreeNow_temporarily() {
        // TEMPORARY business decision — see the comment on Plan.FREE in PlanConfig: the expense
        // journal (add/list/update/delete) shares requireEconomy with economy(), so it opened up
        // to FREE at the same time, for the same reason.
        UUID owner = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        user(owner, Plan.FREE);
        given(projectService.loadOwned(object, owner)).willReturn(new Project());

        assertThatCode(() -> service().list(object, owner)).doesNotThrowAnyException();
    }

    @Test
    void proUser_add_persistsWithDefaults() {
        UUID owner = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        user(owner, Plan.PRO);
        given(projectService.loadOwned(object, owner)).willReturn(new Project());
        given(expenseRepository.save(any(ObjectExpense.class))).willAnswer(i -> i.getArgument(0));

        ExpenseResponse res = service().add(object, owner,
                new ExpenseRequest(new BigDecimal("450.00"), ExpenseCategory.MATERIALS, "  клей  ", null, null));

        assertThat(res.amount()).isEqualByComparingTo("450.00");
        assertThat(res.category()).isEqualTo(ExpenseCategory.MATERIALS);
        assertThat(res.note()).isEqualTo("клей");              // trimmed
        // Defaulted to today IN KYIV, not in the server's zone (review B-83): a flip at 00:30
        // local time used to date the row to the previous day.
        assertThat(res.spentAt())
                .isEqualTo(LocalDate.now(com.majstr.backend.config.LocalizationConfig.ZONE));
        assertThat(res.source()).isEqualTo(ExpenseSource.MANUAL); // hand-entered → unforeseen
    }

    /**
     * «Прибуток» is GONE from the object, and this is the guard that keeps it gone (review B-85).
     *
     * <p>The formula — contracted minus every {@code object_expense} — subtracted costs the app
     * gives a master no way to enter against an object, so it read ≈ «За договором» for everyone.
     * Two tests used to pin that arithmetic; what is worth pinning now is that the figure is not
     * computed at all: no expense aggregate is read on the economy path, however much the object
     * has spent.</p>
     */
    @Test
    void economy_neverSendsInternals_andNeverEvenAsksForTheExpenseTotal() {
        UUID owner = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        user(owner, Plan.PRO);
        given(projectService.loadOwned(object, owner)).willReturn(object(ProjectStatus.IN_PROGRESS));
        actsAxisZero(object);
        materialsAxisZero(object);
        given(paymentService.summaryUnchecked(object))
                .willReturn(payments(new BigDecimal("14000.00"), new BigDecimal("6000.00")));

        ObjectEconomyResponse eco = service().economy(object, owner);

        assertThat(eco.internals()).isNull();
        assertThat(eco.payments().contractedTotal()).isEqualByComparingTo("14000.00");
        verify(expenseRepository, never()).sumAll(object);
    }

    // ---- offline authoring (client-supplied ids) ---------------------------

    @Test
    void add_replayedWithTheSameClientId_doesNotDoubleCountTheMoney() {
        // Money must never duplicate: a second copy of an expense silently understates the
        // object's profit, and the master would be reading a wrong number about their own cash.
        UUID ownerId = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();
        UUID clientId = UUID.randomUUID();
        user(ownerId, Plan.PRO);
        given(projectService.loadOwned(objectId, ownerId)).willReturn(object(ProjectStatus.IN_PROGRESS));
        given(expenseRepository.findById(clientId)).willReturn(Optional.of(ObjectExpense.builder()
                .id(clientId).objectId(objectId).amount(new BigDecimal("450.00"))
                .category(ExpenseCategory.MATERIALS).source(ExpenseSource.MANUAL).build()));

        var resp = service().add(objectId, ownerId,
                new ExpenseRequest(new BigDecimal("450.00"), ExpenseCategory.MATERIALS, null, null, null),
                clientId);

        assertThat(resp.id()).isEqualTo(clientId);
        verify(expenseRepository, never()).save(any(ObjectExpense.class));
    }

    @Test
    void delete_alreadyGoneIsANoOp_notA404() {
        UUID ownerId = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();
        UUID expenseId = UUID.randomUUID();
        user(ownerId, Plan.PRO);
        given(projectService.loadOwned(objectId, ownerId)).willReturn(object(ProjectStatus.IN_PROGRESS));
        given(expenseRepository.findByIdAndObjectId(expenseId, objectId)).willReturn(Optional.empty());

        assertThatCode(() -> service().delete(objectId, expenseId, ownerId)).doesNotThrowAnyException();

        verify(expenseRepository, never()).delete(any(ObjectExpense.class));
    }

    /**
     * An expense an object receipt created belongs to that receipt (V129) — the receipt mirrors its
     * amount, label and date onto the row, so the two are one fact. Editing or deleting it HERE
     * would leave the receipt claiming «це моя витрата» over a figure the journal no longer agrees
     * with, in the one place the master reads his profit. He is sent to the receipt instead, where
     * the same two taps also turn the claim off outright.
     */
    @Test
    void anExpenseAnObjectReceiptOwnsIsNotEditableInTheJournal() {
        UUID ownerId = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();
        UUID expenseId = UUID.randomUUID();
        user(ownerId, Plan.PRO);
        given(projectService.loadOwned(objectId, ownerId)).willReturn(object(ProjectStatus.IN_PROGRESS));
        ObjectExpense owned = ObjectExpense.builder()
                .id(expenseId).objectId(objectId).amount(new BigDecimal("483.50"))
                .category(ExpenseCategory.MATERIALS).source(ExpenseSource.RECEIPT).build();
        given(expenseRepository.findByIdAndObjectId(expenseId, objectId)).willReturn(Optional.of(owned));
        given(projectReceiptRepository.existsByExpenseId(expenseId)).willReturn(true);

        assertThatThrownBy(() -> service().delete(objectId, expenseId, ownerId))
                .isInstanceOf(ExpenseLinkedToReceiptException.class);
        assertThatThrownBy(() -> service().update(objectId, expenseId, ownerId,
                new ExpenseRequest(new BigDecimal("99.00"), ExpenseCategory.MATERIALS, null, null, null)))
                .isInstanceOf(ExpenseLinkedToReceiptException.class);

        verify(expenseRepository, never()).delete(any(ObjectExpense.class));
        assertThat(owned.getAmount()).as("refused, not half-applied").isEqualByComparingTo("483.50");
    }

    /**
     * The test is the BACK-LINK, never {@code source = RECEIPT}: an act's receipts are posted as
     * MATERIALS/RECEIPT rows too ({@code ActAddendumCreator.postReceiptExpenses}) and no receipt row
     * owns those. Keying on the source would have frozen them in the journal for good.
     */
    @Test
    void anActReceiptsExpenseStaysEditable_noReceiptRowOwnsIt() {
        UUID ownerId = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();
        UUID expenseId = UUID.randomUUID();
        user(ownerId, Plan.PRO);
        given(projectService.loadOwned(objectId, ownerId)).willReturn(object(ProjectStatus.IN_PROGRESS));
        ObjectExpense fromAnAct = ObjectExpense.builder()
                .id(expenseId).objectId(objectId).amount(new BigDecimal("2400.00"))
                .category(ExpenseCategory.MATERIALS).source(ExpenseSource.RECEIPT).build();
        given(expenseRepository.findByIdAndObjectId(expenseId, objectId)).willReturn(Optional.of(fromAnAct));
        given(projectReceiptRepository.existsByExpenseId(expenseId)).willReturn(false);

        service().delete(objectId, expenseId, ownerId);

        verify(expenseRepository).delete(fromAnAct);
    }
}
