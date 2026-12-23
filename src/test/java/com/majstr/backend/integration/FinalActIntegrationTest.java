package com.majstr.backend.integration;

import com.majstr.backend.dto.ActProgressResponse;
import com.majstr.backend.dto.EstimateManualCloseRequest;
import com.majstr.backend.dto.EstimateManualCloseResponse;
import com.majstr.backend.dto.WorkActCreateRequest;
import com.majstr.backend.dto.WorkActItemsRequest;
import com.majstr.backend.dto.WorkActResponse;
import com.majstr.backend.dto.WorkActSignOfflineRequest;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.exception.WorkActValidationException;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.WorkActRepository;
import com.majstr.backend.service.EstimateManualCloseService;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.ObjectExpenseService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.WorkActService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * iteration-final-act (V236), end to end against real Postgres: a FINAL act may only close an object
 * with nothing left open, its signature completes the object, a mistaken one is made interim (by hand
 * or by taking the object back to work) without touching the signed document, and «Закрити позиції»
 * — the master's own done-marks — count everywhere an act's closing counts for HIM.
 */
class FinalActIntegrationTest extends IntegrationTestBase {

    @Autowired WorkActService workActService;
    @Autowired EstimateManualCloseService manualCloseService;
    @Autowired EstimateService estimateService;
    @Autowired ObjectExpenseService objectExpenseService;
    @Autowired ProjectService projectService;
    @Autowired UserRepository userRepository;
    @Autowired ProjectRepository projectRepository;
    @Autowired EstimateRepository estimateRepository;
    @Autowired EstimateItemRepository estimateItemRepository;
    @Autowired WorkActRepository workActRepository;
    @Autowired com.majstr.backend.service.PaymentService paymentService;

    @Test
    void finalAct_isRefusedWhileAnotherEstimateIsStillOpen() throws Exception {
        // The incident: four signed estimates, a FINAL act closing part of one, signed — the object
        // closed with three estimates never touched.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        signedEstimateWithLine(p, "Плитка", "20.000", "600.00");

        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");

        assertThatThrownBy(() -> workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOf(WorkActConflictException.class)
                .hasMessage("error.work-act.final-open");
        assertThat(workActRepository.findById(fin.id()).orElseThrow().getStatus()).isEqualTo(WorkActStatus.DRAFT);
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.IN_PROGRESS);
    }

    @Test
    void finalAct_closingEverything_signsAndCompletesTheObject() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        pay(p, owner, "14500.00"); // paid in full — nothing owed, so it completes (V238)

        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        Project after = projectRepository.findById(p.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(ProjectStatus.COMPLETED);
        assertThat(after.getCompletedAt()).isNotNull();
    }

    @Test
    void makeInterim_reopensTheObject_keepsTheSignedDocument_andAllowsNewActs() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        WorkAct signed = workActRepository.findById(fin.id()).orElseThrow();
        String hash = signed.getDocHash();
        UUID document = signed.getSignedDocumentId();

        WorkActResponse made = workActService.makeInterim(fin.id(), owner.getId());

        assertThat(made.kind()).isEqualTo(WorkActKind.INTERIM);
        assertThat(made.status()).isEqualTo(WorkActStatus.SIGNED);
        assertThat(made.finalRevertedAt()).isNotNull();
        WorkAct reverted = workActRepository.findById(fin.id()).orElseThrow();
        assertThat(reverted.getDocHash()).isEqualTo(hash);
        assertThat(reverted.getSignedDocumentId()).isEqualTo(document);
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.IN_PROGRESS);
        // An extra job: a new signed estimate, and a new act on it.
        Estimate extra = signedEstimateWithLine(p, "Відкоси", "10.000", "300.00");
        WorkActResponse next = create(p, owner, WorkActKind.INTERIM);
        setSingleLine(next.id(), owner, extra, lineOf(extra), "10.000");
        workActService.signOffline(next.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        assertThat(workActRepository.findById(next.id()).orElseThrow().getStatus()).isEqualTo(WorkActStatus.SIGNED);
    }

    @Test
    void makeInterim_refusesAnythingButASignedFinalAct() {
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        WorkActResponse draft = create(p, owner, WorkActKind.FINAL);

        assertThatThrownBy(() -> workActService.makeInterim(draft.id(), owner.getId()))
                .isInstanceOf(WorkActConflictException.class)
                .hasMessage("error.work-act.not-final");
    }

    @Test
    void takingACompletedObjectBackToWork_turnsItsFinalActInterim() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        projectService.updateStatus(p.getId(), ProjectStatus.IN_PROGRESS, owner.getId());

        WorkAct reverted = workActRepository.findById(fin.id()).orElseThrow();
        assertThat(reverted.getKind()).isEqualTo(WorkActKind.INTERIM);
        assertThat(reverted.getFinalRevertedAt()).isNotNull();
        signedEstimateWithLine(p, "Відкоси", "10.000", "300.00");
        assertThat(create(p, owner, WorkActKind.INTERIM).status()).isEqualTo(WorkActStatus.DRAFT);
    }

    @Test
    void aRejectedFinalAct_noLongerBlocksTheNextAct() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        markSent(fin.id());
        workActService.changeStatus(fin.id(), WorkActStatus.REJECTED, owner.getId());

        assertThat(create(p, owner, WorkActKind.INTERIM).status()).isEqualTo(WorkActStatus.DRAFT);
    }

    @Test
    void manualClose_countsForActsProgressEstimateAndEconomy_butNotForTheClient() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        UUID line = lineOf(a);

        EstimateManualCloseResponse saved = manualCloseService.save(a.getId(),
                new EstimateManualCloseRequest(List.of(new EstimateManualCloseRequest.Line(line, new BigDecimal("60")))),
                owner.getId());

        assertThat(saved.lines().get(0).closedManually()).isEqualByComparingTo("60");
        assertThat(saved.objectAllClosed()).isFalse();
        ActProgressResponse.Line progress = workActService.progress(p.getId(), owner.getId()).lines().get(0);
        assertThat(progress.remaining()).isEqualByComparingTo("40");
        assertThat(estimateService.get(a.getId(), owner.getId()).items().get(0).closedManually())
                .isEqualByComparingTo("60");
        assertThat(objectExpenseService.economy(p.getId(), owner.getId()).acts().acceptedManually())
                .isEqualByComparingTo("8700.00");
        assertThat(objectExpenseService.economy(p.getId(), owner.getId()).acts().acceptedByActs())
                .isEqualByComparingTo("0");
        // An act may close only what is left; the act's own «виконано раніше» stays the acts' alone.
        WorkActResponse act = create(p, owner, WorkActKind.INTERIM);
        assertThatThrownBy(() -> setSingleLine(act.id(), owner, a, line, "41.000"))
                .isInstanceOf(WorkActValidationException.class)
                .hasMessage("error.work-act.over-estimate");
        WorkActResponse ok = setSingleLine(act.id(), owner, a, line, "40.000");
        assertThat(ok.items().get(0).cumulativeBefore()).isEqualByComparingTo("0");
    }

    @Test
    void manualClose_refusesMoreThanActsLeftOpen_andZeroRemovesTheMark() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        UUID line = lineOf(a);
        WorkActResponse act = create(p, owner, WorkActKind.INTERIM);
        setSingleLine(act.id(), owner, a, line, "70.000");
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> manualCloseService.save(a.getId(), new EstimateManualCloseRequest(List.of(
                new EstimateManualCloseRequest.Line(line, new BigDecimal("31")))), owner.getId()))
                .isInstanceOf(WorkActValidationException.class)
                .hasMessage("error.manual-close.over");

        EstimateManualCloseResponse all = manualCloseService.save(a.getId(), new EstimateManualCloseRequest(List.of(
                new EstimateManualCloseRequest.Line(line, new BigDecimal("30")))), owner.getId());
        assertThat(all.objectAllClosed()).isTrue();
        assertThat(all.objectCompleted()).isFalse();

        EstimateManualCloseResponse cleared = manualCloseService.save(a.getId(), new EstimateManualCloseRequest(List.of(
                new EstimateManualCloseRequest.Line(line, BigDecimal.ZERO))), owner.getId());
        assertThat(cleared.lines().get(0).closedManually()).isNull();
        assertThat(cleared.objectAllClosed()).isFalse();
    }

    @Test
    void finalAct_passesWhenManualMarksCloseTheRest() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        Estimate b = signedEstimateWithLine(p, "Плитка", "20.000", "600.00");
        pay(p, owner, "26500.00");
        manualCloseService.save(b.getId(), new EstimateManualCloseRequest(List.of(
                new EstimateManualCloseRequest.Line(lineOf(b), new BigDecimal("20")))), owner.getId());

        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.COMPLETED);
    }

    @Test
    void manualClose_refusesAnEstimateThatIsNotSigned() {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate draft = estimateRepository.save(Estimate.builder()
                .project(p).status(EstimateStatus.DRAFT).countInEconomy(true).build());

        assertThatThrownBy(() -> manualCloseService.get(draft.getId(), owner.getId()))
                .isInstanceOf(WorkActValidationException.class)
                .hasMessage("error.manual-close.not-closeable");
    }

    @Test
    void aFinalActWithMoneyOwed_waitsForPayment_andTheClearingPaymentCompletesIt() throws Exception {
        // V238, the master's prod case: closed objects with money still owed nobody looked at again.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00"); // 14 500
        paymentService.addReceipt(p.getId(), owner.getId(), new com.majstr.backend.dto.PaymentReceiptRequest(
                "Аванс", new BigDecimal("10000.00"), LocalDate.now(), false), null);

        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        Project waiting = projectRepository.findById(p.getId()).orElseThrow();
        assertThat(waiting.getStatus()).isEqualTo(ProjectStatus.AWAITING_PAYMENT);
        assertThat(waiting.getCompletedAt()).isNull();
        assertThat(projectService.get(p.getId(), owner.getId()).clientOwes()).isEqualByComparingTo("4500.00");

        // Part of it: still waiting.
        paymentService.addReceipt(p.getId(), owner.getId(), new com.majstr.backend.dto.PaymentReceiptRequest(
                "Доплата", new BigDecimal("4000.00"), LocalDate.now(), false), null);
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.AWAITING_PAYMENT);

        // 600 for 500 owed — an overpayment completes it too.
        paymentService.addReceipt(p.getId(), owner.getId(), new com.majstr.backend.dto.PaymentReceiptRequest(
                "Решта", new BigDecimal("600.00"), LocalDate.now(), false), null);
        Project done = projectRepository.findById(p.getId()).orElseThrow();
        assertThat(done.getStatus()).isEqualTo(ProjectStatus.COMPLETED);
        assertThat(done.getCompletedAt()).isNotNull();
    }

    @Test
    void takingAnObjectWaitingForPaymentBackToWork_turnsItsFinalActInterim() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00");
        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.AWAITING_PAYMENT);

        projectService.updateStatus(p.getId(), ProjectStatus.IN_PROGRESS, owner.getId());

        assertThat(workActRepository.findById(fin.id()).orElseThrow().getKind()).isEqualTo(WorkActKind.INTERIM);
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.IN_PROGRESS);
    }

    /** Deep review C1: a payment taken back (deleted or made smaller) re-opens the debt — COMPLETED waits again. */
    @Test
    void aPaymentDeletedOrReduced_afterCompletion_putsTheObjectBackToAwaitingPayment() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate a = signedEstimateWithLine(p, "Штукатурка", "100.000", "145.00"); // 14 500
        var paid = paymentService.addReceipt(p.getId(), owner.getId(), new com.majstr.backend.dto.PaymentReceiptRequest(
                "Повна оплата", new BigDecimal("14500.00"), LocalDate.now(), false), null).get(0);
        WorkActResponse fin = create(p, owner, WorkActKind.FINAL);
        setSingleLine(fin.id(), owner, a, lineOf(a), "100.000");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.COMPLETED);

        // Made smaller: 4 500 owed again.
        paymentService.editReceipt(p.getId(), paid.id(), owner.getId(), new com.majstr.backend.dto.PaymentReceiptEditRequest(
                new BigDecimal("10000.00"), LocalDate.now(), "Повна оплата", false));
        Project waiting = projectRepository.findById(p.getId()).orElseThrow();
        assertThat(waiting.getStatus()).isEqualTo(ProjectStatus.AWAITING_PAYMENT);
        assertThat(waiting.getCompletedAt()).isNull();

        // Paid again in full: completed. Then deleted: waiting again.
        paymentService.editReceipt(p.getId(), paid.id(), owner.getId(), new com.majstr.backend.dto.PaymentReceiptEditRequest(
                new BigDecimal("14500.00"), LocalDate.now(), "Повна оплата", false));
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.COMPLETED);
        paymentService.deleteReceipt(p.getId(), paid.id(), owner.getId());
        assertThat(projectRepository.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(ProjectStatus.AWAITING_PAYMENT);
    }

    // ---- fixtures ---------------------------------------------------------------

    private WorkActResponse create(Project p, User owner, WorkActKind kind) {
        return workActService.create(p.getId(),
                new WorkActCreateRequest(kind, null, LocalDate.now(), LocalDate.now().minusDays(7),
                        LocalDate.now(), null, null, null, null, null, null), owner.getId(), null);
    }

    private WorkActResponse setSingleLine(UUID actId, User owner, Estimate est, UUID itemId, String qty) {
        EstimateItem item = estimateItemRepository.findById(itemId).orElseThrow();
        return workActService.replaceItems(actId, new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(itemId, est.getId(), ItemType.WORK, item.getName(), null,
                        Unit.M2, item.getUnitPrice(), new BigDecimal(qty)))), owner.getId());
    }

    private void markSent(UUID actId) {
        WorkAct entity = workActRepository.findById(actId).orElseThrow();
        entity.setStatus(WorkActStatus.SENT);
        entity.setSentAt(java.time.Instant.now());
        workActRepository.save(entity);
    }

    private void pay(Project p, User owner, String amount) {
        paymentService.addReceipt(p.getId(), owner.getId(), new com.majstr.backend.dto.PaymentReceiptRequest(
                "Оплата", new BigDecimal(amount), LocalDate.now(), false), null);
    }

    private UUID lineOf(Estimate est) {
        return estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
    }

    private User newOwner() {
        String u = UUID.randomUUID().toString();
        return userRepository.save(User.builder()
                .email(u + "@majstr.test").emailCanonical(u + "@majstr.test").passwordHash("x")
                .fullName("Майстер").phone("+380000000000").companyName("ФОП")
                .plan(Plan.PRO).referralCode(u.substring(0, 10)).build());
    }

    private Project newProject(User owner) {
        return projectRepository.save(Project.builder()
                .owner(owner).name("Обʼєкт").address("вул. Тестова, 1")
                .status(ProjectStatus.IN_PROGRESS).build());
    }

    private Estimate signedEstimateWithLine(Project project, String name, String qty, String price) {
        Estimate est = estimateRepository.save(Estimate.builder()
                .project(project).status(EstimateStatus.SIGNED).countInEconomy(true).build());
        estimateItemRepository.save(EstimateItem.builder()
                .estimate(est).type(ItemType.WORK).name(name).unit(Unit.M2)
                .quantity(new BigDecimal(qty)).unitPrice(new BigDecimal(price))
                .lineTotal(new BigDecimal(qty).multiply(new BigDecimal(price)).setScale(2))
                .sortOrder(0).build());
        return est;
    }
}
