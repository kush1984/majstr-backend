package com.majstr.backend.integration;

import com.majstr.backend.dto.ActProgressResponse;
import com.majstr.backend.dto.WorkActCreateRequest;
import com.majstr.backend.dto.WorkActItemsRequest;
import com.majstr.backend.dto.WorkActResponse;
import com.majstr.backend.dto.WorkActSignOfflineRequest;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.entity.WorkActLineKind;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.dto.ObjectEconomyResponse;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.exception.WorkActOpenException;
import com.majstr.backend.exception.WorkActSignedException;
import com.majstr.backend.exception.WorkActValidationException;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.WorkActRepository;
import com.majstr.backend.service.WorkActService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Work acts end-to-end through the real {@link WorkActService} against real Postgres — the class of
 * test the acts core needs (numbering, the SIGNED-quantity aggregate, the UNIQUE constraint, the
 * ADDENDUM transaction all live in SQL / cross-entity logic no Mockito test can reach).
 */
class WorkActIntegrationTest extends IntegrationTestBase {

    @Autowired WorkActService workActService;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired com.majstr.backend.service.ObjectExpenseService objectExpenseService;
    @Autowired com.majstr.backend.service.EstimateService estimateService;
    @Autowired UserRepository userRepository;
    @Autowired ProjectRepository projectRepository;
    @Autowired com.majstr.backend.repository.ClientRepository clientRepository;
    @Autowired EstimateRepository estimateRepository;
    @Autowired EstimateItemRepository estimateItemRepository;
    @Autowired WorkActRepository workActRepository;
    @Autowired com.majstr.backend.service.WorkActReceiptService receiptService;
    @Autowired com.majstr.backend.service.ProjectReceiptService projectReceiptService;
    @Autowired com.majstr.backend.repository.WorkActReceiptRepository receiptRepository;
    /** `ObjectEconomyResponse.internals` is always null since review B-85 — the object's own
     *  expense total is read where it lives, not off a dead response field. */
    @Autowired com.majstr.backend.repository.ObjectExpenseRepository objectExpenseRepository;
    @Autowired com.majstr.backend.repository.ProjectPhotoRepository photoRepository;
    @Autowired com.majstr.backend.service.ProjectPortalService projectPortalService;
    @Autowired com.majstr.backend.service.PublicEstimateService publicEstimateService;
    @Autowired com.majstr.backend.repository.EstimateShareLinkRepository shareLinkRepository;

    @Test
    void numberingIsContinuousPerMaster_acrossObjects() {
        User owner = newOwner();
        Project a = newProject(owner);
        Project b = newProject(owner);
        signedEstimateWithLine(a, "Робота A", "100.000", "145.00");
        signedEstimateWithLine(b, "Робота B", "100.000", "145.00");

        // A draft act on object A does NOT block a first act on object B (one-open-act is per
        // object), and the running numbers are continuous for the master: 1, then 2.
        WorkActResponse act1 = createInterim(a.getId(), owner.getId());
        WorkActResponse act2 = createInterim(b.getId(), owner.getId());

        assertThat(act1.number()).isEqualTo("1");
        assertThat(act2.number()).isEqualTo("2");
    }

    @Test
    void oneOpenActPerObject() {
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        createInterim(p.getId(), owner.getId());

        assertThatThrownBy(() -> createInterim(p.getId(), owner.getId()))
                .isInstanceOf(WorkActOpenException.class);
    }

    @Test
    void uniqueUserNumberConstraintIsEnforced() {
        User owner = newOwner();
        Project p = newProject(owner);
        workActRepository.saveAndFlush(rawAct(owner, p, "7", WorkActKind.INTERIM));

        assertThatThrownBy(() -> workActRepository.saveAndFlush(rawAct(owner, p, "7", WorkActKind.INTERIM)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** Review of V190: a paper signature freezes the act and mails its copy — never with an empty
     *  «Виконавець». The master with no name is asked first, and the act stays a draft. */
    @Test
    void signOffline_refusesAMasterWithNoName_andTheActStaysUnsigned() throws Exception {
        User owner = newOwner();
        owner.setFullName(null);
        owner.setCompanyName(null);
        userRepository.save(owner);
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Шпаклювання", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "40.000", "145.00");

        assertThatThrownBy(() -> workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOf(com.majstr.backend.exception.SenderNameMissingException.class);
        assertThat(workActRepository.findById(act.id()).orElseThrow().getStatus()).isNotEqualTo(WorkActStatus.SIGNED);
    }

    @Test
    void cumulativeProgressAccumulatesAcrossSignedActs_frozenPerAct() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Шпаклювання", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        // Act 1: close 40 of 100, sign it.
        WorkActResponse act1 = createInterim(p.getId(), owner.getId());
        setSingleLine(act1.id(), owner.getId(), est.getId(), lineId, "40.000", "145.00");
        workActService.signOffline(act1.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        // Progress now shows 40 done, 60 remaining.
        ActProgressResponse progress = workActService.progress(p.getId(), owner.getId());
        ActProgressResponse.Line pl = progress.lines().stream()
                .filter(l -> l.estimateItemId().equals(lineId)).findFirst().orElseThrow();
        assertThat(pl.done()).isEqualByComparingTo("40.000");
        assertThat(pl.remaining()).isEqualByComparingTo("60.000");

        // Act 2: its line freezes cumulative_before = 40, closes 30 more.
        WorkActResponse act2 = createInterim(p.getId(), owner.getId());
        WorkActResponse act2WithItems = setSingleLine(act2.id(), owner.getId(), est.getId(), lineId, "30.000", "145.00");
        assertThat(act2WithItems.items().get(0).cumulativeBefore()).isEqualByComparingTo("40.000");
        workActService.signOffline(act2.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ActProgressResponse after = workActService.progress(p.getId(), owner.getId());
        ActProgressResponse.Line pl2 = after.lines().stream()
                .filter(l -> l.estimateItemId().equals(lineId)).findFirst().orElseThrow();
        assertThat(pl2.done()).isEqualByComparingTo("70.000");
        assertThat(pl2.remaining()).isEqualByComparingTo("30.000");
    }

    @Test
    void actTitleRoundTrips_andClearsToNull() {
        // The stage name («Штукатурні роботи») — optional, editable until signed, blank → null.
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");

        WorkActResponse created = workActService.create(p.getId(),
                new WorkActCreateRequest(WorkActKind.INTERIM, "Штукатурні роботи", LocalDate.now(),
                        LocalDate.now().minusDays(7), LocalDate.now(), null, null, null, null, null, null),
                owner.getId(), null);
        assertThat(created.title()).isEqualTo("Штукатурні роботи");

        WorkActResponse updated = workActService.updateHeader(created.id(),
                new com.majstr.backend.dto.WorkActUpdateRequest(WorkActKind.INTERIM, "  ", LocalDate.now(),
                        LocalDate.now().minusDays(7), LocalDate.now(), null, null, null, null, null, null, null, null),
                owner.getId());
        assertThat(updated.title()).isNull();
    }

    @Test
    void sentAct_canBeRecalledToDraft_orMarkedRejected_andRejectedCanComeBack() throws Exception {
        // REJECTED used to be unreachable — a SENT act the client declined wedged the object
        // forever (one-open-act + SENT is neither editable in status nor deletable). Review fix:
        // the owner records the outcome himself.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00");
        markSent(act.id());

        // SENT → REJECTED: the declined act stays as history and stops blocking new acts…
        WorkActResponse rejected = workActService.changeStatus(act.id(), WorkActStatus.REJECTED, owner.getId());
        assertThat(rejected.status()).isEqualTo(WorkActStatus.REJECTED);
        assertThat(createInterim(p.getId(), owner.getId()).status()).isEqualTo(WorkActStatus.DRAFT);
    }

    @Test
    void rejectedToDraft_reentersTheOneOpenActRule() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse first = createInterim(p.getId(), owner.getId());
        setSingleLine(first.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00");
        markSent(first.id());
        workActService.changeStatus(first.id(), WorkActStatus.REJECTED, owner.getId());
        createInterim(p.getId(), owner.getId()); // a NEW open act appeared meanwhile

        // …so the rejected one cannot come back to DRAFT while another act is open.
        assertThatThrownBy(() -> workActService.changeStatus(first.id(), WorkActStatus.DRAFT, owner.getId()))
                .isInstanceOf(WorkActConflictException.class);
    }

    @Test
    void recallToDraft_clearsSentAt_andSignedActsCannotBeMoved() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00");
        markSent(act.id());

        WorkActResponse recalled = workActService.changeStatus(act.id(), WorkActStatus.DRAFT, owner.getId());
        assertThat(recalled.status()).isEqualTo(WorkActStatus.DRAFT);
        assertThat(recalled.sentAt()).isNull();

        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        assertThatThrownBy(() -> workActService.changeStatus(act.id(), WorkActStatus.DRAFT, owner.getId()))
                .isInstanceOf(WorkActConflictException.class);
    }

    @Test
    void rejectedAct_cannotComeBackOnceTheFinalActIsSigned() throws Exception {
        // B-62. A REJECTED act is not an OPEN act, so the object carries on without it: a FINAL act
        // is created, signed and paid. Bringing the rejected one back to DRAFT then produced an act
        // dated after the object's own closing act — and, before the B-56 cap, 120 м² closed on a
        // 100 м² position.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse interim = createInterim(p.getId(), owner.getId());
        setSingleLine(interim.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
        markSent(interim.id());
        workActService.changeStatus(interim.id(), WorkActStatus.REJECTED, owner.getId());

        WorkActResponse fin = workActService.create(p.getId(),
                new WorkActCreateRequest(WorkActKind.FINAL, null, LocalDate.now(), LocalDate.now().minusDays(7),
                        LocalDate.now(), null, null, null, null, null, null), owner.getId(), null);
        // A FINAL act must close everything still open (iteration-final-act) — the rejected act
        // closes nothing, so that is all 100.
        setSingleLine(fin.id(), owner.getId(), est.getId(), lineId, "100.000", "145.00");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> workActService.changeStatus(interim.id(), WorkActStatus.DRAFT, owner.getId()))
                .isInstanceOf(WorkActConflictException.class)
                .hasMessage("error.work-act.final-signed");
        // …and the second door, which never asked about the status at all: an offline signature on
        // the act that is still sitting there REJECTED.
        // With the position fully closed by the FINAL act, the remainder cap refuses it first —
        // either refusal keeps it unsigned.
        assertThatThrownBy(() -> workActService.signOffline(
                interim.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOfAny(WorkActConflictException.class, WorkActValidationException.class);
        assertThat(workActRepository.findById(interim.id()).orElseThrow().getStatus())
                .isEqualTo(WorkActStatus.REJECTED);
    }

    @Test
    void rejectedToDraft_refreezesWhatEarlierActsAlreadyClosed() throws Exception {
        // B-62, the other half: the object moved on while the act sat rejected, so «виконано
        // раніше» on every line of it is the figure from before those signatures. The reopen itself
        // is allowed — DRAFT is where the master fixes the quantity — but it must reopen onto the
        // truth, and the signature must still be refused while the numbers do not fit.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse first = createInterim(p.getId(), owner.getId());
        setSingleLine(first.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
        assertThat(cumulativeOfFirstLine(first.id(), owner.getId())).isEqualByComparingTo("0.000");
        markSent(first.id());
        workActService.changeStatus(first.id(), WorkActStatus.REJECTED, owner.getId());

        WorkActResponse second = createInterim(p.getId(), owner.getId());
        setSingleLine(second.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
        workActService.signOffline(second.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        WorkActResponse reopened = workActService.changeStatus(first.id(), WorkActStatus.DRAFT, owner.getId());
        assertThat(reopened.status()).isEqualTo(WorkActStatus.DRAFT);
        assertThat(reopened.items().get(0).cumulativeBefore()).isEqualByComparingTo("60.000");
        assertThat(reopened.items().get(0).exceedsEstimate()).isTrue();

        // 60 + 60 on a 100 м² position: reopened, visibly wrong, and unsignable until he fixes it.
        assertThatThrownBy(() -> workActService.signOffline(
                first.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOf(WorkActValidationException.class)
                .hasMessage("error.work-act.over-estimate");
    }

    private BigDecimal cumulativeOfFirstLine(UUID actId, UUID ownerId) {
        return workActService.get(actId, ownerId).items().get(0).cumulativeBefore();
    }

    @Test
    void offlineSign_leavesTheSameDocHashStampAsThePortal() throws Exception {
        // Review fix: the offline path used to leave NO tamper stamp — now both sign paths share
        // ActSignedCopyService.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00");

        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThat(workActRepository.findById(act.id()).orElseThrow().getDocHash())
                .isNotNull().hasSize(64);
    }

    @Test
    void withYearNumber_followsTheIssueYearWhileOpen() {
        // «7/2026» is display + identity split: the year part follows issuedAt while the act is
        // open (review fix); the sequence — unique across years — never changes.
        User owner = newOwner();
        owner.setActNumberFormat(com.majstr.backend.entity.ActNumberFormat.WITH_YEAR);
        userRepository.save(owner);
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        int year = LocalDate.now().getYear();
        assertThat(act.number()).isEqualTo("1/" + year);

        WorkActResponse updated = workActService.updateHeader(act.id(),
                new com.majstr.backend.dto.WorkActUpdateRequest(WorkActKind.INTERIM, null,
                        LocalDate.now().plusYears(1), LocalDate.now().minusDays(7), LocalDate.now(),
                        null, null, null, null, null, null, null, null),
                owner.getId());

        assertThat(updated.number()).isEqualTo("1/" + (year + 1));
    }

    @Test
    void legacyItemizedReceipt_stillBillsThroughItsPositions_neverTwice() throws Exception {
        // Carrying a receipt's positions into an act was removed (2026-08-28), so nothing can flip
        // this flag any more — but rows created that way exist, some frozen into a SIGNED act, and
        // they must keep reading exactly as they were signed: the positions are act lines, the
        // receipt row stays as proof, and its amount is never billed a second time — not in
        // receiptsTotal, not in the ADDENDUM, not in «Прийнято актами». The expense posting is the
        // one place it still counts. Hence the flag is set here the only way it can be now:
        // straight on the row, standing in for the historical data.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00"); // 14 500
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        // The act: 50 м² of estimate works (7 250) + the receipt's positions as additional lines
        // (2 × 241.75 = 483.50) + the itemized receipt itself (483.50, reference-only).
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(line, est.getId(), ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("50.000")),
                new WorkActItemsRequest.Line(null, null, ItemType.MATERIAL, "Клей Ceresit CM-11", null,
                        Unit.PIECE, new BigDecimal("241.75"), new BigDecimal("2.000")))), owner.getId());
        var receipt = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр",
                new BigDecimal("483.50"), null, false, null, null);
        markItemized(receipt.id());

        WorkActResponse before = workActService.get(act.id(), owner.getId());
        assertThat(before.receiptsTotal()).isEqualByComparingTo("0.00"); // itemized = reference-only
        assertThat(before.payable()).isEqualByComparingTo("7733.50");    // 7 250 + 483.50, once

        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().contracted()).isEqualByComparingTo("14983.50");    // 14 500 + позиції
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("7733.50"); // роботи + позиції
        assertThat(economy.acts().acceptedByActs()).isLessThanOrEqualTo(economy.acts().contracted());
        // The master's own spend is still real → one expense, from the receipt.
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("483.50");
    }

    @Test
    void receiptsOnlyAct_isSignable() throws Exception {
        // «Фінальний акт з матеріалами»: an act that bills nothing but re-billed receipts is
        // legitimate content (round 2 — the empty guard counts receipts too).
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр",
                new BigDecimal("2400.00"), null, false, null, null);

        WorkActResponse signed = workActService.signOffline(
                act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThat(signed.status()).isEqualTo(WorkActStatus.SIGNED);
        assertThat(signed.payable()).isEqualByComparingTo("2400.00");
    }

    @Test
    void receiptAdd_requiresAPhotoAndSaneFields() {
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        assertThatThrownBy(() -> receiptService.add(act.id(), owner.getId(), null, null, "Епіцентр",
                new BigDecimal("100.00"), null, false, null, null))
                .isInstanceOf(WorkActValidationException.class); // no photo
        assertThatThrownBy(() -> receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр",
                new BigDecimal("-5.00"), null, false, null, null))
                .isInstanceOf(WorkActValidationException.class); // negative → 400, not a DB 500
    }

    @Test
    void receiptAdd_blankLabelIsNamedByTheServer_andNumberedFromTheActsOwnCount() throws Exception {
        // The client cannot know how many receipts the act already holds, so a batch upload would
        // name every photo «Чек №1» if it defaulted locally (receipts-batch).
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        var first = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "  ",
                new BigDecimal("100.00"), LocalDate.of(2026, 8, 20), false, null, null);
        var second = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), null,
                new BigDecimal("200.00"), LocalDate.of(2026, 8, 21), false, null, null);

        assertThat(first.label()).isEqualTo("Чек №1");
        assertThat(second.label()).isEqualTo("Чек №2");
    }

    /**
     * The identity rides the CREATE, because a queued receipt makes no other call.
     *
     * <p>The printed fiscal QR is decoded on the DEVICE — the free first rung of «додати чек з
     * фото» — so a receipt photographed in a basement already knows which piece of paper it is. It
     * used to have nowhere to put that: the identity is written by the PATCH, and a queued receipt
     * replays as a create and never as a PATCH. V134's whole point is that a dropped identity is
     * how the same slip stays billed twice with nothing able to see it.</p>
     */
    @Test
    void aCreateCarriesTheFiscalIdentityTheDeviceReadOffTheQr() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        var saved = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр",
                new BigDecimal("2400.00"), LocalDate.of(2026, 9, 14), false, " 4000123456 ", "77");

        var stored = receiptRepository.findById(saved.id()).orElseThrow();
        // Normalised on the way in, the same as the PATCH does it (B-21/V136).
        assertThat(stored.getFiscalFn()).isEqualTo("4000123456");
        assertThat(stored.getFiscalId()).isEqualTo("77");
    }

    /** HALF an identity is not one: a blank pair would key as «|» and twin two codeless papers. */
    @Test
    void aCreateRefusesHalfAnIdentityRatherThanStoringIt() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        var onlyFn = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Тільки fn",
                new BigDecimal("100.00"), null, false, "4000123456", "   ");
        var neither = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Без коду",
                new BigDecimal("100.00"), null, false, null, null);

        assertThat(receiptRepository.findById(onlyFn.id()).orElseThrow().getFiscalFn()).isNull();
        assertThat(receiptRepository.findById(onlyFn.id()).orElseThrow().getFiscalId()).isNull();
        assertThat(receiptRepository.findById(neither.id()).orElseThrow().getFiscalFn()).isNull();
    }

    @Test
    void receiptsAreListedNewestFirst_withUndatedOnTop() throws Exception {
        // One ordering for the editor list, the PDF, the portal and the ADDENDUM rollup — an
        // undated receipt is one the master still has to look at, so it lands where he does.
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Старий",
                new BigDecimal("100.00"), LocalDate.of(2026, 8, 1), false, null, null);
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Новий",
                new BigDecimal("200.00"), LocalDate.of(2026, 8, 20), false, null, null);
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Без дати",
                new BigDecimal("300.00"), null, false, null, null);

        assertThat(receiptService.list(act.id(), owner.getId()))
                .extracting(r -> r.label())
                .containsExactly("Без дати", "Новий", "Старий");
    }

    @Test
    void receiptAdd_isIdempotentOnTheClientUuid() throws Exception {
        // A batch over a weak connection retries for exactly the reason an offline queue replays,
        // and a duplicated receipt is duplicated MONEY — in the act and in its ADDENDUM rollup.
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        UUID clientId = UUID.randomUUID();

        var first = receiptService.add(act.id(), owner.getId(), clientId, receiptPhoto(), "Епіцентр",
                new BigDecimal("483.50"), null, false, null, null);
        var replay = receiptService.add(act.id(), owner.getId(), clientId, receiptPhoto(), "Епіцентр",
                new BigDecimal("483.50"), null, false, null, null);

        assertThat(first.id()).isEqualTo(clientId);
        assertThat(replay.id()).isEqualTo(clientId);
        assertThat(receiptService.list(act.id(), owner.getId())).hasSize(1);
        assertThat(workActService.get(act.id(), owner.getId()).receiptsTotal())
                .isEqualByComparingTo("483.50");
    }

    /**
     * The SAME replay, arriving after the act was signed — which is the ordinary case, not an edge
     * one: the master uploads his receipts and signs, and the queued create drains when the phone
     * finds signal. The immutability guard used to refuse it 409 WORK_ACT_SIGNED, a permanent error
     * the outbox retried forever, and the receipt he photographed was never on the act at all.
     *
     * <p>A receipt that already landed is not a write, so the replay lookup goes FIRST. What must
     * still hold is that nothing is ADDED to a signed act: the money in the act and in the SIGNED
     * ADDENDUM it rolled up is unchanged.</p>
     */
    @Test
    void receiptReplay_afterTheActWasSigned_answersWithTheLandedReceipt() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        UUID clientId = UUID.randomUUID();
        var landed = receiptService.add(act.id(), owner.getId(), clientId, receiptPhoto(), "Епіцентр",
                new BigDecimal("483.50"), null, false, null, null);
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        var replay = receiptService.add(act.id(), owner.getId(), clientId, receiptPhoto(), "Епіцентр",
                new BigDecimal("483.50"), null, false, null, null);

        assertThat(replay.id()).isEqualTo(landed.id());
        assertThat(receiptService.list(act.id(), owner.getId())).hasSize(1);
        assertThat(workActService.get(act.id(), owner.getId()).receiptsTotal())
                .isEqualByComparingTo("483.50");
    }

    /** The guard itself is intact: a receipt the signed act has never seen is still refused. */
    @Test
    void aGenuinelyNewReceipt_isStillRefusedOnASignedAct() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId())
                .get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "40.000", "145.00");
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> receiptService.add(act.id(), owner.getId(), UUID.randomUUID(),
                receiptPhoto(), "Епіцентр", new BigDecimal("100.00"), null, false, null, null))
                .isInstanceOf(WorkActSignedException.class);
    }

    @Test
    void anUnpricedReceipt_isSavedButBlocksSharingAndSigning() throws Exception {
        // The photo is stored before anything reads it — that is the answer to «з недостатньою
        // швидкістю інтернету довго думає і додавати чек не хоче». What must never happen is that
        // a 0 ₴ receipt reaches a document: SENT is signable, and SIGNED is immutable, hashed, and
        // rolls its receipts into a SIGNED ADDENDUM estimate.
        User owner = newOwner();
        owner.setEmailVerified(true); // the publish path is gated on it, and that is not what we test
        userRepository.save(owner);
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00");
        var saved = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), null,
                BigDecimal.ZERO, null, false, null, null);

        assertThat(saved.amount()).isEqualByComparingTo("0.00");
        assertThatThrownBy(() -> projectPortalService.updateAct(act.id(), owner.getId()))
                .isInstanceOf(WorkActValidationException.class)
                .satisfies(e -> assertThat(((WorkActValidationException) e).getCode())
                        .isEqualTo("WORK_ACT_RECEIPT_UNPRICED"));
        assertThatThrownBy(() -> workActService.signOffline(
                act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOf(WorkActValidationException.class);

        // Priced, both doors open again.
        receiptService.update(act.id(), saved.id(), owner.getId(),
                new com.majstr.backend.dto.WorkActReceiptRequest("Епіцентр", new BigDecimal("483.50"), null, null, null, null));
        assertThat(workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"),
                owner.getId()).status()).isEqualTo(WorkActStatus.SIGNED);
    }

    @Test
    void addendumEstimate_cannotBeExcludedFromTheEconomy() throws Exception {
        // The rollup's being counted is one half of «Прийнято ⊆ За договором» — unticking it would
        // push the ratio past 100 % (economy review). 409.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(line, est.getId(), ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("10.000")),
                new WorkActItemsRequest.Line(null, null, ItemType.WORK, "Демонтаж", null,
                        Unit.M2, new BigDecimal("500.00"), new BigDecimal("2.000")))), owner.getId());
        WorkActResponse signed = workActService.signOffline(
                act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> estimateService.setCountInEconomy(
                signed.addendumEstimateId(), false, owner.getId()))
                .isInstanceOf(WorkActConflictException.class);
    }

    @Test
    void saveToPhotos_filesACopyIntoTheReceiptsFolder() throws Exception {
        // The act keeps ITS frozen copy; the gallery gets an independent one in «Чеки» — deleting
        // or re-filing the gallery copy can never touch the signed document (photo-folders).
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр",
                new BigDecimal("483.50"), null, true, null, null);

        var photos = photoRepository.findByProjectIdOrderByCreatedAtDesc(p.getId());
        assertThat(photos).singleElement().satisfies(photo -> {
            assertThat(photo.getFolder()).isEqualTo(com.majstr.backend.entity.ProjectPhoto.FOLDER_RECEIPTS);
            assertThat(photo.getSource()).isEqualTo(com.majstr.backend.entity.PhotoSource.RECEIPT);
            assertThat(photo.getCaption()).isEqualTo("Епіцентр");
        });
    }

    /** A minimal valid JPEG upload — the photo became mandatory in round 2. */
    private static org.springframework.mock.web.MockMultipartFile receiptPhoto() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0, 0, 0};
        return new org.springframework.mock.web.MockMultipartFile("file", "receipt.jpg", "image/jpeg", jpeg);
    }

    /** Arrange helper: DRAFT → SENT without dragging the share/portal machinery into these tests. */
    private void markSent(UUID actId) {
        WorkAct entity = workActRepository.findById(actId).orElseThrow();
        entity.setStatus(WorkActStatus.SENT);
        entity.setSentAt(java.time.Instant.now());
        workActRepository.save(entity);
    }

    @Test
    void exceedsEstimateFlaggedWhenTheEstimateShrinksUnderASavedAct() {
        // The write path refuses an over-quantity line outright since B-56, so the live flag is
        // left with the one case that can still produce it: the master edited the кошторис DOWN
        // after the act was saved. The act keeps its frozen quantity; the flag says why it no
        // longer fits.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        EstimateItem line = estimateItemRepository
                .findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0);

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line.getId(), "80.000", "145.00");
        line.setQuantity(new BigDecimal("50.000"));
        estimateItemRepository.saveAndFlush(line);

        assertThat(workActService.get(act.id(), owner.getId()).items().get(0).exceedsEstimate()).isTrue();
    }

    @Test
    void linkedLine_priceUnitAndNameTakenFromTheEstimate_notTheRequest() {
        // B-56: an act line naming an estimate position is a copy OF that position. The request may
        // choose the quantity and nothing else — anything else bills the client a figure he never
        // signed while the line still claims to close his кошторис.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Шпаклювання стін", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        WorkActResponse withItems = workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(lineId, null, ItemType.MATERIAL, "Зовсім інша робота",
                        "Вигадана категорія", Unit.PIECE,
                        new BigDecimal("900.00"), new BigDecimal("10.000")))), owner.getId());

        assertThat(withItems.items()).singleElement().satisfies(i -> {
            assertThat(i.name()).isEqualTo("Шпаклювання стін");
            assertThat(i.type()).isEqualTo(ItemType.WORK);
            assertThat(i.unit()).isEqualTo(Unit.M2);
            assertThat(i.unitPrice()).isEqualByComparingTo("145.00");
            assertThat(i.quantity()).isEqualByComparingTo("10.000"); // the one field he owns
            assertThat(i.lineTotal()).isEqualByComparingTo("1450.00");
        });
    }

    @Test
    void linkedLine_overRemaining_refused() throws Exception {
        // 100 м² in the кошторис, 40 already closed by a SIGNED act: 61 more would put «Прийнято
        // актами» above «За договором». The excess belongs on an ADDITIONAL line, where the
        // ADDENDUM absorbs it into the contract (the PWA offers exactly that).
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse first = createInterim(p.getId(), owner.getId());
        setSingleLine(first.id(), owner.getId(), est.getId(), lineId, "40.000", "145.00");
        workActService.signOffline(first.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        WorkActResponse second = createInterim(p.getId(), owner.getId());
        assertThatThrownBy(() ->
                setSingleLine(second.id(), owner.getId(), est.getId(), lineId, "61.000", "145.00"))
                .isInstanceOf(WorkActValidationException.class)
                .extracting(e -> ((WorkActValidationException) e).getCode())
                .isEqualTo("WORK_ACT_OVER_ESTIMATE");

        // Exactly what remains still passes.
        setSingleLine(second.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
    }

    @Test
    void linkedLine_splitAcrossTwoRowsOfOneRequest_isCappedTogether() {
        // The cap is aggregated per estimate item: two 60 м² rows each pass alone and close 120
        // between them.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        assertThatThrownBy(() -> workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(lineId, est.getId(), ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("60.000")),
                new WorkActItemsRequest.Line(lineId, est.getId(), ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("60.000")))), owner.getId()))
                .isInstanceOf(WorkActValidationException.class)
                .extracting(e -> ((WorkActValidationException) e).getCode())
                .isEqualTo("WORK_ACT_OVER_ESTIMATE");
    }

    @Test
    void linkedLine_toPercentOrAddendumItem_refused() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");

        // (a) a «%» position of a кошторис: it has no quantity to close, and the act would compute
        //     unitPrice × quantity where the ADDENDUM rollup reads a percentage — a factor of 100.
        EstimateItem percent = estimateItemRepository.save(EstimateItem.builder()
                .estimate(est).type(ItemType.WORK).name("Транспортні").unit(Unit.PERCENT)
                .quantity(new BigDecimal("10.000")).unitPrice(new BigDecimal("0.00"))
                .lineTotal(new BigDecimal("1450.00")).sortOrder(1).build());
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        assertThatThrownBy(() ->
                setSingleLine(act.id(), owner.getId(), est.getId(), percent.getId(), "1.000", "145.00"))
                .isInstanceOf(WorkActValidationException.class)
                .extracting(e -> ((WorkActValidationException) e).getCode())
                .isEqualTo("WORK_ACT_PERCENT_LINE");

        // (b) the ADDENDUM a signed act just wrote: closing it with a second act bills it twice.
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(null, null, ItemType.WORK, "Демонтаж", null,
                        Unit.M2, new BigDecimal("500.00"), new BigDecimal("2.000")))), owner.getId());
        WorkActResponse signed = workActService.signOffline(
                act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        UUID addendumLine = estimateItemRepository
                .findByEstimateIdOrderBySortOrderAscIdAsc(signed.addendumEstimateId()).get(0).getId();

        WorkActResponse next = createInterim(p.getId(), owner.getId());
        assertThatThrownBy(() -> setSingleLine(
                next.id(), owner.getId(), signed.addendumEstimateId(), addendumLine, "1.000", "500.00"))
                .isInstanceOf(WorkActValidationException.class)
                .extracting(e -> ((WorkActValidationException) e).getCode())
                .isEqualTo("WORK_ACT_ADDENDUM_LINE");
    }

    @Test
    void additionalLineInPercent_refused() {
        // B-57. An off-estimate «%» line looks harmless in the act's own total and is rolled into
        // the ADDENDUM as a PERCENT estimate item, where EstimateMath reads it as a share of a
        // hand-typed sum — the rollup then lands at a hundredth of what the act billed, and
        // «Прийнято актами» outgrows «За договором» by the difference.
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        assertThatThrownBy(() -> workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(null, null, ItemType.WORK, "Непередбачені", null,
                        Unit.PERCENT, new BigDecimal("5000.00"), new BigDecimal("10.000")))), owner.getId()))
                .isInstanceOf(WorkActValidationException.class)
                .extracting(e -> ((WorkActValidationException) e).getCode())
                .isEqualTo("WORK_ACT_PERCENT_LINE");
    }

    @Test
    void signRefusesAnActWhoseEstimateWasReopenedUnderIt() {
        // The structural half runs again at sign time (B-56): between the save and the signature the
        // кошторис can be reopened, excluded from the economy or deleted, and an act closing a line
        // that is no longer part of «За договором» is exactly the drift the acts chain forbids.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "50.000", "145.00");

        Estimate stored = estimateRepository.findById(est.getId()).orElseThrow();
        stored.setStatus(EstimateStatus.DRAFT);
        estimateRepository.saveAndFlush(stored);

        assertThatThrownBy(() -> workActService.signOffline(
                act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOf(WorkActValidationException.class)
                .extracting(e -> ((WorkActValidationException) e).getCode())
                .isEqualTo("WORK_ACT_ESTIMATE_EXCLUDED");
    }

    @Test
    void signedActIsImmutable_andOnlyDraftOrRejectedDeletable() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "50.000", "145.00");
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00"))
                .isInstanceOf(WorkActSignedException.class);
        assertThatThrownBy(() -> workActService.delete(act.id(), owner.getId()))
                .isInstanceOf(WorkActConflictException.class);
    }

    @Test
    void signingWithAdditionalWorks_createsSignedAddendumEstimate() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        // A line with NO estimateItemId = additional work not in any estimate.
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(null, null, ItemType.WORK, "Демонтаж стіни", null,
                        Unit.M2, new BigDecimal("500.00"), new BigDecimal("3.000")))), owner.getId());
        WorkActResponse signed = workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThat(signed.addendumEstimateId()).isNotNull();
        Estimate addendum = estimateRepository.findById(signed.addendumEstimateId()).orElseThrow();
        assertThat(addendum.getKind()).isEqualTo(EstimateKind.ADDENDUM);
        assertThat(addendum.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        assertThat(addendum.isCountInEconomy()).isTrue();
        assertThat(addendum.isPortalVisible()).isFalse();
        assertThat(estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(addendum.getId()))
                .singleElement()
                .satisfies(i -> assertThat(i.getLineTotal()).isEqualByComparingTo("1500.00")); // 500 × 3

        // The economy panel for the rollup carries its kind (economy-review) — the PWA badges it
        // so it doesn't read as a кошторис the master forgot creating.
        assertThat(objectExpenseService.economy(p.getId(), owner.getId()).estimates())
                .anySatisfy(panel -> {
                    assertThat(panel.kind()).isEqualTo(EstimateKind.ADDENDUM);
                    assertThat(panel.total()).isEqualByComparingTo("1500.00");
                });
    }

    @Test
    void finalActClosesTheObject() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse fin = workActService.create(p.getId(),
                new WorkActCreateRequest(WorkActKind.FINAL, null, LocalDate.now(), LocalDate.now().minusDays(7),
                        LocalDate.now(), null, null, null, null, null, null), owner.getId(), null);
        setSingleLine(fin.id(), owner.getId(), est.getId(), lineId, "100.000", "145.00");
        workActService.signOffline(fin.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> createInterim(p.getId(), owner.getId()))
                .isInstanceOf(WorkActConflictException.class);
    }

    @Test
    void economyPortal_showsTheAddendumSoTheClientsRemainingIsHonest() throws Exception {
        // B-66. An ADDENDUM is SIGNED, counted, and never shared — so extras the client accepted ON
        // AN ACT sat in «Отримано» but not in «За договором», and a client still owing for them read
        // «Залишок 0». Nothing is disclosed by showing it: it is the record of lines printed on the
        // act he signed, and it already names itself for him.
        User owner = newOwner();
        owner.setEmailVerified(true); // sharing is gated on a verified email
        userRepository.saveAndFlush(owner);
        Project p = newProject(owner);
        Estimate base = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(base.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(lineId, base.getId(), ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("100.000")),
                new WorkActItemsRequest.Line(null, null, ItemType.WORK, "Демонтаж стіни", null,
                        Unit.M2, new BigDecimal("500.00"), new BigDecimal("3.000")))), owner.getId());
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        var state = projectPortalService.updateEconomy(p.getId(), true, owner.getId());
        String token = state.url().substring(state.url().indexOf("?e=") + 3);
        var view = publicEstimateService.viewEconomyPortal(token);

        // The base кошторис plus the addendum — «Додаткові роботи до акта № N» on the client's page.
        assertThat(view.estimates()).hasSize(2);
        assertThat(view.estimates()).anySatisfy(sec ->
                assertThat(sec.name()).contains("акта №"));
        // …and «За договором» is the pair (14 500 + 1 500), which is what the master's own
        // sumIncomeCounted says too — the whole point of B-66.
        assertThat(view.payments().contractedTotal()).isEqualByComparingTo("16000.00");
        assertThat(view.payments().contractedTotal())
                .isEqualByComparingTo(estimateRepository.sumIncomeCounted(p.getId()));
    }

    @Test
    void theEconomyPortalIsTheWholeDeal_withNoPicker() throws Exception {
        // B-103, owner decision 2026-10-09. A sheet the master signed on paper and never ticked used
        // to stay off the page, and the client read «Залишок 0» while he still owed for it. Now the
        // page is every SIGNED ∧ counted estimate — the master's own «За договором» — and a sheet
        // that stops counting leaves it with nothing to untick.
        User owner = newOwner();
        owner.setEmailVerified(true);
        userRepository.saveAndFlush(owner);
        Project p = newProject(owner);
        Estimate first = signedEstimateWithLine(p, "Робота", "100.000", "145.00");     // 14 500
        Estimate onPaper = signedEstimateWithLine(p, "Плитка", "10.000", "500.00");    //  5 000
        var state = projectPortalService.updateEconomy(p.getId(), true, owner.getId());
        String token = state.url().substring(state.url().indexOf("?e=") + 3);

        var view = publicEstimateService.viewEconomyPortal(token);
        assertThat(view.estimates()).hasSize(2);
        assertThat(view.payments().contractedTotal()).isEqualByComparingTo("19500.00")
                .isEqualByComparingTo(estimateRepository.sumIncomeCounted(p.getId()));

        estimateService.setCountInEconomy(onPaper.getId(), false, owner.getId());

        var after = publicEstimateService.viewEconomyPortal(token);
        assertThat(after.estimates()).extracting(sec -> sec.id()).containsExactly(first.getId());
        assertThat(after.payments().contractedTotal()).isEqualByComparingTo("14500.00");

        // «Сховати все» has nothing to untick any more: closing the link is how the page goes away.
        projectPortalService.revokeEconomy(p.getId(), owner.getId());
        assertThatThrownBy(() -> publicEstimateService.viewEconomyPortal(token))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void reopeningTheParentEstimate_isBlockedOnceActsAreSigned() throws Exception {
        // Supersedes the earlier "reopen leaves the act intact" contract (review fix): the act's
        // frozen lines DID survive, but the economy did not — a reopened estimate drops out of «За
        // договором» (SIGNED-only) while its act lines keep counting in «Прийнято актами», and once
        // DRAFT it can even be deleted. So reopen is refused outright while SIGNED acts reference
        // the estimate; the master creates a separate estimate for new positions instead.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> estimateService.reopen(est.getId(), owner.getId()))
                .isInstanceOf(WorkActConflictException.class);

        // The signed act (and the estimate's signature) are exactly as they were.
        WorkActResponse reloaded = workActService.get(act.id(), owner.getId());
        assertThat(reloaded.status()).isEqualTo(WorkActStatus.SIGNED);
        assertThat(estimateRepository.findById(est.getId()).orElseThrow().getStatus())
                .isEqualTo(EstimateStatus.SIGNED);
    }

    @Test
    void reopeningWithOnlyAnOpenAct_isAlsoRefused() {
        // B-59 closed what looked like a safe exception. An open act is editable, yes — but the
        // reopen does not edit the ACT, it takes the ESTIMATE out of «За договором», and no edit
        // to a DRAFT act can put it back. Worse for a SENT one: it is already on the client's
        // phone, so the signature can land a second after the reopen and «Прийнято актами» outgrows
        // a contract of 0. The act has to be rejected or emptied first.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");

        // A DRAFT act the master can delete himself — the refusal says so (owner, 2026-11-23).
        assertThatThrownBy(() -> estimateService.reopen(est.getId(), owner.getId()))
                .isInstanceOf(WorkActConflictException.class)
                .extracting(e -> ((WorkActConflictException) e).getCode())
                .isEqualTo("ESTIMATE_HAS_DRAFT_ACT");
        assertThat(estimateRepository.findById(est.getId()).orElseThrow().getStatus())
                .isEqualTo(EstimateStatus.SIGNED);

        // Deleted, the draft no longer stands in the way.
        workActService.delete(act.id(), owner.getId());
        estimateService.reopen(est.getId(), owner.getId());
        assertThat(estimateRepository.findById(est.getId()).orElseThrow().getStatus())
                .isEqualTo(EstimateStatus.DRAFT);
    }

    /**
     * A SENT act is on the client's phone: reopening is refused, and (owner, 2026-11-24) the estimate
     * and its economy panel say so BEFORE the tap, naming the act — back to draft, delete, reopen.
     */
    @Test
    void reopeningWithASentAct_isRefusedAndNamedUpFront_untilItIsBackInDraftAndDeleted() {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
        markSent(act.id());

        var expected = new com.majstr.backend.dto.ReopenBlock(
                com.majstr.backend.dto.ReopenBlock.Reason.SENT_ACT, java.util.List.of(act.number()));
        assertThat(estimateService.get(est.getId(), owner.getId()).reopenBlock()).isEqualTo(expected);
        assertThat(objectExpenseService.economy(p.getId(), owner.getId()).estimates())
                .singleElement()
                .extracting(com.majstr.backend.dto.SignedEstimatePanelResponse::reopenBlock)
                .isEqualTo(expected);
        assertThatThrownBy(() -> estimateService.reopen(est.getId(), owner.getId()))
                .isInstanceOf(WorkActConflictException.class)
                .extracting(e -> ((WorkActConflictException) e).getCode())
                .isEqualTo("ESTIMATE_HAS_SENT_ACT");
        assertThat(estimateRepository.findById(est.getId()).orElseThrow().getStatus())
                .isEqualTo(EstimateStatus.SIGNED);

        // What the message tells him to do works: back to draft, delete, reopen.
        workActService.changeStatus(act.id(), WorkActStatus.DRAFT, owner.getId());
        assertThat(estimateService.get(est.getId(), owner.getId()).reopenBlock().reason())
                .isEqualTo(com.majstr.backend.dto.ReopenBlock.Reason.DRAFT_ACT);
        workActService.delete(act.id(), owner.getId());
        assertThat(estimateService.get(est.getId(), owner.getId()).reopenBlock()).isNull();
        estimateService.reopen(est.getId(), owner.getId());
        assertThat(estimateRepository.findById(est.getId()).orElseThrow().getStatus())
                .isEqualTo(EstimateStatus.DRAFT);
    }

    /**
     * Reopening with a deposit already paid (owner, 2026-11-23: «якщо вже є якісь завдатки… а він
     * перевідкритий, то що тоді?»). Money belongs to the object: it stays exactly as recorded. The
     * estimate leaves «За договором» until the client signs again — the panel shows the deposit as
     * an advance meanwhile — and comes back when he does. Deleting it instead keeps the money too.
     */
    @Test
    void reopeningWithAPaymentKeepsTheMoney_andTheContractComesBackOnTheNewSignature() {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");   // 14 500
        jdbc.update("""
                INSERT INTO payment_receipt (id, project_id, amount, received_at, label)
                VALUES (?, ?, 5000.00, now(), 'Завдаток')
                """, UUID.randomUUID(), p.getId());

        var before = objectExpenseService.economy(p.getId(), owner.getId()).payments();
        assertThat(before.contractedTotal()).isEqualByComparingTo("14500.00");
        assertThat(before.received()).isEqualByComparingTo("5000.00");

        estimateService.reopen(est.getId(), owner.getId());

        var reopened = objectExpenseService.economy(p.getId(), owner.getId()).payments();
        assertThat(reopened.received()).as("the deposit stays on the object").isEqualByComparingTo("5000.00");
        assertThat(reopened.contractedTotal()).isEqualByComparingTo("0");

        Estimate resigned = estimateRepository.findById(est.getId()).orElseThrow();
        resigned.setStatus(EstimateStatus.SIGNED);
        resigned.setSignedAt(java.time.Instant.now());
        estimateRepository.saveAndFlush(resigned);

        var after = objectExpenseService.economy(p.getId(), owner.getId()).payments();
        assertThat(after.contractedTotal()).isEqualByComparingTo("14500.00");
        assertThat(after.received()).isEqualByComparingTo("5000.00");

        estimateService.reopen(est.getId(), owner.getId());
        estimateService.delete(est.getId(), owner.getId());
        assertThat(estimateRepository.findById(est.getId())).isEmpty();
        assertThat(objectExpenseService.economy(p.getId(), owner.getId()).payments().received())
                .as("deleting the estimate never deletes the money")
                .isEqualByComparingTo("5000.00");
    }

    @Test
    void reopeningWithOnlyAREJECTEDact_isStillAllowed() {
        // Dead paper holds nothing back: a REJECTED act bills nothing and can never be signed
        // again without passing the guard afresh, so it must not wedge the estimate forever.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
        // Straight to SENT: publishing goes through the share door, which wants a verified email,
        // and this test is about the estimate guard, not about sharing.
        WorkAct sent = workActRepository.findById(act.id()).orElseThrow();
        sent.setStatus(WorkActStatus.SENT);
        sent.setSentAt(java.time.Instant.now());
        workActRepository.saveAndFlush(sent);
        workActService.changeStatus(act.id(), WorkActStatus.REJECTED, owner.getId());

        estimateService.reopen(est.getId(), owner.getId());

        assertThat(estimateRepository.findById(est.getId()).orElseThrow().getStatus())
                .isEqualTo(EstimateStatus.DRAFT);
    }

    @Test
    void aRejectedActComingBack_followsTheContractTheClientSignedLast() throws Exception {
        // B-88. Dead paper does not hold the estimate back, so the estimate under a REJECTED act can
        // be reopened, re-priced and signed again. Brought back unchanged, the act signed at the OLD
        // price: 20 000 «Прийнято актами» against a 15 000 contract.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "200.00");
        EstimateItem position = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0);
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), position.getId(), "100.000", "200.00");
        markSent(act.id());
        workActService.changeStatus(act.id(), WorkActStatus.REJECTED, owner.getId());

        // Re-priced and re-signed — as the master's reopen → edit → client signature would leave it.
        position.setUnitPrice(new BigDecimal("150.00"));
        position.setLineTotal(new BigDecimal("15000.00"));
        estimateItemRepository.saveAndFlush(position);

        WorkActResponse back = workActService.changeStatus(act.id(), WorkActStatus.DRAFT, owner.getId());

        assertThat(back.items()).singleElement().satisfies(line -> {
            assertThat(line.unitPrice()).isEqualByComparingTo("150.00");
            assertThat(line.lineTotal()).isEqualByComparingTo("15000.00");
        });
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().acceptedByActs()).isLessThanOrEqualTo(economy.acts().contracted());
    }

    @Test
    void aLineWhosePositionWasDeleted_cannotBeSigned() {
        // B-89. The estimate went under a REJECTED act; its lines' FK fell to NULL. Signed, the line
        // billed the client money no economy figure counted — no position, so no «За договором»,
        // and no ADDENDUM either, because it is an ESTIMATE line, not an additional one.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "50.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "50.000", "145.00");
        markSent(act.id());
        workActService.changeStatus(act.id(), WorkActStatus.REJECTED, owner.getId());
        estimateItemRepository.deleteById(lineId);
        estimateItemRepository.flush();
        workActService.changeStatus(act.id(), WorkActStatus.DRAFT, owner.getId());

        assertThatThrownBy(() -> workActService.signOffline(act.id(),
                new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOf(com.majstr.backend.exception.WorkActValidationException.class)
                .extracting(e -> ((com.majstr.backend.exception.WorkActValidationException) e).getCode())
                .isEqualTo("WORK_ACT_ESTIMATE_LINE_GONE");
    }

    @Test
    void duplicatingAnEstimate_isBlockedOnceActsAreSigned() throws Exception {
        // duplicate() excludes the SOURCE from the economy on the spot — with signed acts against
        // it, «Прийнято актами» would silently lose those works and the picker would forget them
        // (the copy's lines are new ids with done=0). Same family as the reopen guard.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        assertThatThrownBy(() -> estimateService.duplicate(est.getId(),
                new com.majstr.backend.dto.EstimateDuplicateRequest(null, new BigDecimal("10"), false, null),
                owner.getId()))
                .isInstanceOf(WorkActConflictException.class);

        // The source stayed in the economy — the failed duplicate must not have flipped it.
        assertThat(estimateRepository.findById(est.getId()).orElseThrow().isCountInEconomy()).isTrue();
    }

    @Test
    void duplicatingWithOnlyAnOpenAct_isAlsoRefused() {
        // Mirrors the reopen rule, and for the same B-59 reason: an open act can absorb an edit to
        // the estimate, never the estimate leaving «За договором».
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "60.000", "145.00");

        assertThatThrownBy(() -> estimateService.duplicate(est.getId(),
                new com.majstr.backend.dto.EstimateDuplicateRequest(null, new BigDecimal("10"), false, null),
                owner.getId()))
                .isInstanceOf(WorkActConflictException.class);
    }

    @Test
    void theClientSigningACopy_isRefusedWhileASentActStandsOnTheParent() {
        // B-90. The master's doors refused uncounting an estimate under ANY live act since B-59, but
        // the portal's own supersede still asked only about SIGNED ones — so the client could sign
        // the copy, the parent stopped counting, and the SENT act on his phone could never be signed
        // again (WORK_ACT_ESTIMATE_EXCLUDED).
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate parent = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(parent.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), parent.getId(), lineId, "60.000", "145.00");
        markSent(act.id());

        Estimate copy = estimateRepository.save(Estimate.builder()
                .project(p).status(EstimateStatus.DRAFT).countInEconomy(true)
                .duplicatedFromId(parent.getId()).build());
        estimateItemRepository.save(EstimateItem.builder()
                .estimate(copy).type(ItemType.WORK).name("Робота").unit(Unit.M2)
                .quantity(new BigDecimal("100.000")).unitPrice(new BigDecimal("150.00"))
                .lineTotal(new BigDecimal("15000.00")).sortOrder(0).build());
        var link = shareLinkRepository.save(com.majstr.backend.entity.EstimateShareLink.builder()
                .estimate(copy).token("tok-" + UUID.randomUUID()).build());

        assertThatThrownBy(() -> publicEstimateService.sign(link.getToken(),
                new com.majstr.backend.dto.SignRequest("Марія Петренко", "+380672222222",
                        estimateRepository.findById(copy.getId()).orElseThrow().getVersion()),
                "203.0.113.42"))
                .isInstanceOf(WorkActConflictException.class);

        assertThat(estimateRepository.findById(parent.getId()).orElseThrow().isCountInEconomy()).isTrue();
        assertThat(estimateRepository.findById(copy.getId()).orElseThrow().getStatus())
                .isEqualTo(EstimateStatus.DRAFT);
    }

    @Test
    void duplicatingASIGNEDestimate_leavesItCountingUntilTheCopyIsSignedToo() {
        // B-63. The master prices a renegotiation; the client has agreed to nothing yet. Uncounting
        // the source on the spot read «За договором 0» on a live job — and since the progress
        // picker hides an uncounted estimate, no act could be written against the work underway.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");

        estimateService.duplicate(est.getId(),
                new com.majstr.backend.dto.EstimateDuplicateRequest(null, new BigDecimal("5"), true, null),
                owner.getId());

        Estimate reloaded = estimateRepository.findById(est.getId()).orElseThrow();
        assertThat(reloaded.isCountInEconomy()).isTrue();
        assertThat(reloaded.getStatus()).isEqualTo(EstimateStatus.SIGNED);
    }

    @Test
    void emptyActCannotBeSignedOffline() throws Exception {
        // A SIGNED act is immutable and undeletable — an empty one (worse: an empty FINAL) would be
        // permanent junk that also blocks future acts, so signing requires at least one line.
        User owner = newOwner();
        Project p = newProject(owner);
        signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        assertThatThrownBy(() ->
                workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId()))
                .isInstanceOf(WorkActValidationException.class);
    }

    @Test
    void lineFromAnotherProjectsEstimate_rejected() {
        // The project pin (review fix): SIGNED+counted alone is not enough — the referenced item
        // must belong to THIS act's object, or any known item UUID would pass the write path.
        User owner = newOwner();
        Project mine = newProject(owner);
        Project other = newProject(owner);
        signedEstimateWithLine(mine, "Робота", "100.000", "145.00");
        Estimate foreign = signedEstimateWithLine(other, "Чужа робота", "50.000", "200.00");
        UUID foreignLine = estimateItemRepository
                .findByEstimateIdOrderBySortOrderAscIdAsc(foreign.getId()).get(0).getId();

        WorkActResponse act = createInterim(mine.getId(), owner.getId());
        assertThatThrownBy(() ->
                setSingleLine(act.id(), owner.getId(), foreign.getId(), foreignLine, "10.000", "200.00"))
                .isInstanceOf(WorkActValidationException.class);
    }

    @Test
    void estimateIdOnActLines_isDerivedFromTheItem_notTheRequest() {
        // A null (or wrong) client-sent estimateId must not land the line in the unconditional
        // «IS NULL» branch of sumSignedActLineTotals (review fix) — the server re-derives it.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());

        WorkActResponse withItems = workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(lineId, null, ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("10.000")))), owner.getId());

        assertThat(withItems.items()).singleElement()
                .satisfies(i -> assertThat(i.estimateId()).isEqualTo(est.getId()));
    }

    @Test
    void idempotentReplay_requiresTheActsOwner() {
        // The X-Entity-Uuid replay path must be as owner-scoped as the create it stands in for
        // (review fix): replaying another master's act UUID + project UUID returns nothing.
        User victim = newOwner();
        Project victimProject = newProject(victim);
        signedEstimateWithLine(victimProject, "Робота", "100.000", "145.00");
        UUID actId = UUID.randomUUID();
        workActService.create(victimProject.getId(),
                new WorkActCreateRequest(WorkActKind.INTERIM, null, LocalDate.now(), LocalDate.now().minusDays(7),
                        LocalDate.now(), null, null, null, null, null, null), victim.getId(), actId);
        User attacker = newOwner();

        assertThatThrownBy(() -> workActService.create(victimProject.getId(),
                new WorkActCreateRequest(WorkActKind.INTERIM, null, LocalDate.now(), LocalDate.now().minusDays(7),
                        LocalDate.now(), null, null, null, null, null, null), attacker.getId(), actId))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void excludedEstimate_isNotOfferedInThePicker_andCannotBeClosedByAnAct() {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate counted = signedEstimateWithLine(p, "Лічена", "100.000", "145.00", true);
        Estimate excluded = signedEstimateWithLine(p, "Виключена", "50.000", "200.00", false);
        UUID excludedLine = estimateItemRepository
                .findByEstimateIdOrderBySortOrderAscIdAsc(excluded.getId()).get(0).getId();

        // The picker offers only the counted estimate's lines.
        ActProgressResponse progress = workActService.progress(p.getId(), owner.getId());
        assertThat(progress.lines()).isNotEmpty()
                .allSatisfy(l -> assertThat(l.estimateId()).isEqualTo(counted.getId()));

        // Defense-in-depth: the write path rejects a line from the excluded estimate.
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        assertThatThrownBy(() ->
                setSingleLine(act.id(), owner.getId(), excluded.getId(), excludedLine, "10.000", "200.00"))
                .isInstanceOf(WorkActValidationException.class);
    }

    @Test
    void acceptedByActs_countsCountedAndAdditionalOnly_neverExceedingContracted() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate counted = signedEstimateWithLine(p, "Лічена", "100.000", "145.00", true); // 14 500
        signedEstimateWithLine(p, "Виключена", "50.000", "200.00", false); // 10 000, excluded from economy
        UUID countedLine = estimateItemRepository
                .findByEstimateIdOrderBySortOrderAscIdAsc(counted.getId()).get(0).getId();

        // Act closes 50 of the counted line (7 250) + an additional work (500 × 2 = 1 000).
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(countedLine, counted.getId(), ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("50.000")),
                new WorkActItemsRequest.Line(null, null, ItemType.WORK, "Демонтаж", null,
                        Unit.M2, new BigDecimal("500.00"), new BigDecimal("2.000")))), owner.getId());
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        // contracted = counted estimate (14 500) + the additional-works ADDENDUM (1 000) = 15 500;
        // the excluded estimate (10 000) is in NEITHER axis.
        assertThat(economy.acts().contracted()).isEqualByComparingTo("15500.00");
        // acceptedByActs = counted line 7 250 + additional 1 000 = 8 250 — the excluded estimate's
        // work never enters the numerator, so the numerator stays within the denominator.
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("8250.00");
        assertThat(economy.acts().acceptedByActs()).isLessThanOrEqualTo(economy.acts().contracted());
    }

    // ---- receipts & invoices («Чеки та рахунки») ---------------------------------

    @Test
    void receipts_areBilledOnTopOfTheWorks_andFrozenOnceSigned() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00"); // 14 500
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "50.000", "145.00"); // 7 250
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр, клей",
                new BigDecimal("2400.00"), LocalDate.now().minusDays(2), false, null, null);
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Нова Пошта",
                new BigDecimal("600.00"), null, false, null, null);

        WorkActResponse withReceipts = workActService.get(act.id(), owner.getId());
        assertThat(withReceipts.receipts()).hasSize(2);
        assertThat(withReceipts.receiptsTotal()).isEqualByComparingTo("3000.00");
        assertThat(withReceipts.total()).isEqualByComparingTo("7250.00");   // works only
        assertThat(withReceipts.payable()).isEqualByComparingTo("10250.00"); // works + receipts

        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        // Signed = immutable, receipts included — they are part of the hashed document.
        assertThatThrownBy(() -> receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Пізній чек",
                new BigDecimal("100.00"), null, false, null, null)).isInstanceOf(WorkActSignedException.class);
        assertThatThrownBy(() -> receiptService.delete(act.id(),
                withReceipts.receipts().getFirst().id(), owner.getId()))
                .isInstanceOf(WorkActSignedException.class);
    }

    @Test
    void signedReceipts_landInBothEconomyAxes_soAcceptedNeverExceedsContracted() throws Exception {
        // The invariant with receipts in play: ActAddendumCreator puts them into «За договором» and
        // sumSignedActReceipts adds them to «Прийнято актами» — both halves or the axis lies.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00"); // 14 500
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "50.000", "145.00"); // 7 250
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр", new BigDecimal("2400.00"), null, false, null, null);
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().contracted()).isEqualByComparingTo("16900.00");     // 14 500 + 2 400
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("9650.00");  // 7 250 + 2 400
        assertThat(economy.acts().acceptedByActs()).isLessThanOrEqualTo(economy.acts().contracted());
        // receiptsToExpenses defaults on: the pass-through money is booked so profit stays honest.
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("2400.00");
    }

    @Test
    void receiptsToExpensesOff_stillBillsTheClientButPostsNoExpense() throws Exception {
        // A master who already logs his receipts in the expense journal turns this off — otherwise
        // the same 2 400 would be subtracted from profit twice.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "50.000", "145.00");
        receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Епіцентр", new BigDecimal("2400.00"), null, false, null, null);
        workActService.updateHeader(act.id(), new com.majstr.backend.dto.WorkActUpdateRequest(
                WorkActKind.INTERIM, null, LocalDate.now(), LocalDate.now().minusDays(7), LocalDate.now(),
                null, null, null, null, null, false, null, null), owner.getId());
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("9650.00");
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("0.00");
    }

    @Test
    void partialReturn_isNettedOffEveryConsumerOfTheReceipt() throws Exception {
        // «Купив цвяхів на 2000, залишилось на 500, відніс назад у магазин» (V115). One number on
        // the purchase, and every consumer of that receipt must read the SAME netted figure: the
        // client's bill, the ADDENDUM behind «За договором», «Прийнято актами» and the expense.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00"); // 14 500
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "50.000", "145.00"); // 7 250
        var receipt = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Цвяхи",
                new BigDecimal("2000.00"), null, false, null, null);
        receiptService.update(act.id(), receipt.id(), owner.getId(), new com.majstr.backend.dto.WorkActReceiptRequest(
                "Цвяхи", new BigDecimal("2000.00"), new BigDecimal("500.00"), null, null, null));

        WorkActResponse withReturn = workActService.get(act.id(), owner.getId());
        // The receipt still says what the paper says — the client can open the photo and check it.
        assertThat(withReturn.receipts().getFirst().amount()).isEqualByComparingTo("2000.00");
        assertThat(withReturn.receipts().getFirst().returnedAmount()).isEqualByComparingTo("500.00");
        assertThat(withReturn.receiptsTotal()).isEqualByComparingTo("1500.00");
        assertThat(withReturn.payable()).isEqualByComparingTo("8750.00"); // 7 250 + 1 500

        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().contracted()).isEqualByComparingTo("16000.00");     // 14 500 + 1 500
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("8750.00");  // 7 250 + 1 500
        assertThat(economy.acts().acceptedByActs()).isLessThanOrEqualTo(economy.acts().contracted());
        // The master is only out of pocket for what he kept, so the expense is netted too.
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("1500.00");
    }

    @Test
    void fullyReturnedReceipt_billsNothingAndCostsNothing_butKeepsItsPaper() throws Exception {
        // Everything went back to the shop. The row and its photo stay (the master may want the
        // history), but it must produce neither an ADDENDUM line nor an expense — and it is
        // «priced», so it does not block signing the way an unpriced receipt does.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "50.000", "145.00"); // 7 250
        var receipt = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Цвяхи",
                new BigDecimal("800.00"), null, false, null, null);
        receiptService.update(act.id(), receipt.id(), owner.getId(), new com.majstr.backend.dto.WorkActReceiptRequest(
                "Цвяхи", new BigDecimal("800.00"), new BigDecimal("800.00"), null, null, null));

        assertThat(workActService.get(act.id(), owner.getId()).receiptsTotal()).isEqualByComparingTo("0.00");
        assertThat(workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"),
                owner.getId()).status()).isEqualTo(WorkActStatus.SIGNED);

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().contracted()).isEqualByComparingTo("14500.00");    // no ADDENDUM
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("7250.00"); // works only
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("0.00");
        assertThat(receiptService.list(act.id(), owner.getId())).hasSize(1); // the paper is kept
    }

    @Test
    void returnOverTheReceiptAmount_isRefusedWithItsOwnCode() throws Exception {
        // The cap is what keeps every downstream figure non-negative, so it is enforced in the
        // service and not left to the DB CHECK (which would surface as a 500). It is reachable by
        // lowering the AMOUNT under an existing return too, hence a code of its own.
        User owner = newOwner();
        Project p = newProject(owner);
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        var receipt = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Цвяхи",
                new BigDecimal("2000.00"), null, false, null, null);

        assertThatThrownBy(() -> receiptService.update(act.id(), receipt.id(), owner.getId(),
                new com.majstr.backend.dto.WorkActReceiptRequest(
                        "Цвяхи", new BigDecimal("2000.00"), new BigDecimal("2000.01"), null, null, null)))
                .isInstanceOf(WorkActValidationException.class)
                .satisfies(e -> assertThat(((WorkActValidationException) e).getCode())
                        .isEqualTo("WORK_ACT_RECEIPT_RETURN_TOO_BIG"));

        receiptService.update(act.id(), receipt.id(), owner.getId(), new com.majstr.backend.dto.WorkActReceiptRequest(
                "Цвяхи", new BigDecimal("2000.00"), new BigDecimal("500.00"), null, null, null));
        assertThatThrownBy(() -> receiptService.update(act.id(), receipt.id(), owner.getId(),
                new com.majstr.backend.dto.WorkActReceiptRequest(
                        "Цвяхи", new BigDecimal("400.00"), new BigDecimal("500.00"), null, null, null)))
                .isInstanceOf(WorkActValidationException.class);
    }

    /**
     * The double count B-04 is named after, end to end.
     *
     * <p>The master photographs a slip at the till (it lands in {@code project_receipt}, V129) and
     * later attaches the SAME paper to an act ({@code work_act_receipt}, V110). Before V134 the two
     * tables had no comparable key, so signing the act billed the client for that material in «За
     * договором» while the object still listed it as «клієнт відшкодовує» — the same debt on two
     * screens — and, with {@code receipts_to_expenses} on, posted a SECOND MATERIALS expense for a
     * cost the object receipt already carried, understating «Прибуток» by the whole receipt.</p>
     *
     * <p>Nothing here is guessed: the two rows carry the same printed fiscal code, which is one slip
     * from one till.</p>
     */
    @Test
    void theSamePaperOnTheObjectAndOnTheActIsBilledAndCostedOnce() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00"); // 14 500
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        // At the till: photographed, priced, and identified by its QR. «Моя витрата», so it posts
        // its own MATERIALS expense — the half that used to be counted twice.
        var atTheTill = projectReceiptService.add(p.getId(), owner.getId(), null, receiptPhoto(),
                "Епіцентр", new BigDecimal("2000.00"), null);
        projectReceiptService.update(p.getId(), atTheTill.id(), owner.getId(),
                new com.majstr.backend.dto.ProjectReceiptRequest("Епіцентр", new BigDecimal("2000.00"),
                        LocalDate.of(2026, 9, 8), false, "4000123456", "77"));
        assertThat(objectExpenseRepository.sumAll(p.getId()))
                .isEqualByComparingTo("2000.00");

        // On the act: the same paper, re-billed to the client.
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "50.000", "145.00"); // 7 250
        var onTheAct = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Цвяхи",
                new BigDecimal("2000.00"), null, false, null, null);
        receiptService.update(act.id(), onTheAct.id(), owner.getId(),
                new com.majstr.backend.dto.WorkActReceiptRequest("Цвяхи", new BigDecimal("2000.00"),
                        null, null, "4000123456", "77"));

        // The warning is live before anything is signed — both screens name the other's copy. Read
        // off the ACT RESPONSE, not the list endpoint: that is what the editor's receipts panel
        // renders, so a twin resolved only in `WorkActReceiptService.list` would be invisible.
        assertThat(workActService.get(act.id(), owner.getId()).receipts().getFirst().duplicateOf())
                .isNotNull()
                .extracting(com.majstr.backend.dto.ReceiptDuplicateRef::kind)
                .isEqualTo(com.majstr.backend.dto.ReceiptKind.OBJECT);
        assertThat(projectReceiptService.list(p.getId(), owner.getId()).items().getFirst().duplicateOf())
                .isNotNull()
                .extracting(com.majstr.backend.dto.ReceiptDuplicateRef::kind)
                .isEqualTo(com.majstr.backend.dto.ReceiptKind.ACT);

        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        // ONE cost, not two: the act posted the material as an expense, so the object receipt gave
        // up the one it had posted. Without that, this reads 4 000 and profit is 2 000 short.
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("2000.00");
        assertThat(economy.acts().contracted()).isEqualByComparingTo("16500.00");    // 14 500 + 2 000
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("9250.00"); // 7 250 + 2 000
        assertThat(economy.acts().acceptedByActs()).isLessThanOrEqualTo(economy.acts().contracted());
        // …and ONE receivable: the client owes this material under a signed act now, so the
        // materials axis lets go of it. The ROW stays, saying which act took it.
        assertThat(economy.materials().reimbursable()).isEqualByComparingTo("0.00");
        var listed = projectReceiptService.list(p.getId(), owner.getId()).items().getFirst();
        assertThat(listed.billedOnActId()).isEqualTo(act.id());
        assertThat(listed.billedOnActNumber()).isEqualTo(act.number());
        assertThat(listed.hasExpense()).isFalse();

        // B-91: an ordinary save from a screen that knows the answer re-sends `reimbursable:false`
        // — with and without the identity. Neither may post the dropped cost a second time.
        projectReceiptService.update(p.getId(), atTheTill.id(), owner.getId(),
                new com.majstr.backend.dto.ProjectReceiptRequest("Епіцентр, цвяхи", new BigDecimal("2000.00"),
                        LocalDate.of(2026, 9, 8), false, null, null));
        projectReceiptService.update(p.getId(), atTheTill.id(), owner.getId(),
                new com.majstr.backend.dto.ProjectReceiptRequest("Епіцентр, цвяхи", new BigDecimal("2000.00"),
                        LocalDate.of(2026, 9, 8), false, "4000123456", "77"));
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("2000.00");
    }

    /**
     * The same pair, but the act is NOT posting its receipts as expenses. The object receipt is then
     * the ONLY record of that cost, so dropping it would INFLATE profit by the whole receipt — the
     * mirror-image bug of the one above, and the reason «they're duplicates, flip it» is wrong.
     */
    @Test
    void withReceiptsToExpensesOff_theObjectReceiptKeepsBeingTheCost() throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = signedEstimateWithLine(p, "Робота", "100.000", "145.00");
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();

        var atTheTill = projectReceiptService.add(p.getId(), owner.getId(), null, receiptPhoto(),
                "Епіцентр", new BigDecimal("2000.00"), null);
        projectReceiptService.update(p.getId(), atTheTill.id(), owner.getId(),
                new com.majstr.backend.dto.ProjectReceiptRequest("Епіцентр", new BigDecimal("2000.00"),
                        LocalDate.of(2026, 9, 8), false, "4000123456", "77"));

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "50.000", "145.00");
        var onTheAct = receiptService.add(act.id(), owner.getId(), null, receiptPhoto(), "Цвяхи",
                new BigDecimal("2000.00"), null, false, null, null);
        receiptService.update(act.id(), onTheAct.id(), owner.getId(),
                new com.majstr.backend.dto.WorkActReceiptRequest("Цвяхи", new BigDecimal("2000.00"),
                        null, null, "4000123456", "77"));
        // Through the service (review B-96): flipping the flag on a detached entity wrote nothing,
        // the act kept `true`, and the assertions below held either way.
        workActService.updateHeader(act.id(), new com.majstr.backend.dto.WorkActUpdateRequest(
                WorkActKind.INTERIM, null, LocalDate.now(), LocalDate.now().minusDays(7), LocalDate.now(),
                null, null, null, null, null, false, null, null), owner.getId());
        assertThat(workActRepository.findById(act.id()).orElseThrow().isReceiptsToExpenses()).isFalse();

        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("2000.00");
        // The stamp is unconditional either way — the receivable moved into «За договором».
        assertThat(projectReceiptService.list(p.getId(), owner.getId()).items().getFirst()
                .billedOnActId()).isEqualTo(act.id());
        assertThat(economy.materials().reimbursable()).isEqualByComparingTo("0.00");

        // B-91, the other half: here the receipt's own expense IS the cost, so a later save keeps
        // it — once, mirrored, never doubled.
        projectReceiptService.update(p.getId(), atTheTill.id(), owner.getId(),
                new com.majstr.backend.dto.ProjectReceiptRequest("Епіцентр, цвяхи", new BigDecimal("2000.00"),
                        LocalDate.of(2026, 9, 8), false, "4000123456", "77"));
        assertThat(objectExpenseRepository.sumAll(p.getId())).isEqualByComparingTo("2000.00");
    }

    @Test
    void actsCloseAnEstimateWithADiscountLine_acceptedEqualsContracted() throws Exception {
        // B-55. The client signed 13 050, not 14 500 — the discount is part of the contract. But an
        // act closes POSITIONS, and a percentage has no quantity to close, so acts billed the gross
        // 14 500 and «Прийнято актами» passed «За договором» by the whole discount, in the direction
        // that costs the client money.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = estimateWithTotalPercent(p, "-10.000");
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId())
                .get(0).getId();

        // Act 1 closes 40 of 100 м²: 40 % of the discount travels with it, never the whole 1 450.
        WorkActResponse act1 = createInterim(p.getId(), owner.getId());
        setSingleLine(act1.id(), owner.getId(), est.getId(), line, "40.000", "145.00");
        WorkActResponse saved = workActService.get(act1.id(), owner.getId());
        assertThat(saved.total()).isEqualByComparingTo("5220.00"); // 5 800 − 580
        assertThat(saved.items()).anySatisfy(i -> {
            assertThat(i.lineKind()).isEqualTo(WorkActLineKind.ADJUSTMENT);
            assertThat(i.estimateItemId()).isNull();
            assertThat(i.estimateId()).isEqualTo(est.getId());
            assertThat(i.lineTotal()).isEqualByComparingTo("-580.00");
        });
        workActService.signOffline(act1.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        // Act 2 closes the remaining 60 — and the two together carry exactly the 1 450.
        WorkActResponse act2 = createInterim(p.getId(), owner.getId());
        setSingleLine(act2.id(), owner.getId(), est.getId(), line, "60.000", "145.00");
        workActService.signOffline(act2.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().contracted()).isEqualByComparingTo("13050.00");
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("13050.00");
        assertThat(economy.acts().acceptedByActs()).isLessThanOrEqualTo(economy.acts().contracted());
        // And no ADDENDUM was invented along the way: an adjustment is not an additional work, and
        // rolling it up would put the estimate's own discount into «За договором» a second time.
        assertThat(estimateRepository.findByProjectIdOrderByCreatedAtDesc(p.getId()))
                .noneMatch(e -> e.getKind() == EstimateKind.ADDENDUM);
    }

    // ---- B-87: indivisible numbers ---------------------------------------------------------------
    // The B-55 tests close 40 + 60 of 100 at 10 %, where every share is a whole kopeck. These are the
    // closures that drifted: rounded per act, a third of them missed the contract by a kopeck, half
    // of those ABOVE it. Cumulative shares and an exact last unit must land on the contract itself.

    @Test
    void aSurchargeSplitOverOneAndNine_carriesExactlyItsOwnPercentage() throws Exception {
        assertClosingInActsMeetsTheContract("10.000", "187.50", "5.000",
                List.of("1.000", "9.000"), "1968.75"); // 1 875 + 93.75 — per act it was 93.76
    }

    @Test
    void aDiscountSplitOverOneAndNine_carriesExactlyItsOwnPercentage() throws Exception {
        assertClosingInActsMeetsTheContract("10.000", "187.50", "-5.000",
                List.of("1.000", "9.000"), "1781.25"); // per act it was 1 781.24
    }

    @Test
    void aPositionSplitInThirds_billsItsTotalToTheKopeck() throws Exception {
        assertClosingInActsMeetsTheContract("100.000", "145.00", null,
                List.of("33.333", "33.333", "33.334"), "14500.00"); // price × quantity gave 14 500.01
    }

    private void assertClosingInActsMeetsTheContract(String qty, String price, String percent,
                                                     List<String> parts, String contract) throws Exception {
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = estimateRepository.save(Estimate.builder()
                .project(p).status(EstimateStatus.SIGNED).countInEconomy(true).build());
        BigDecimal subtotal = new BigDecimal(qty).multiply(new BigDecimal(price)).setScale(2, RoundingMode.HALF_UP);
        EstimateItem position = estimateItemRepository.save(EstimateItem.builder()
                .estimate(est).type(ItemType.WORK).name("Робота").unit(Unit.M2)
                .quantity(new BigDecimal(qty)).unitPrice(new BigDecimal(price))
                .lineTotal(subtotal).sortOrder(0).build());
        if (percent != null) {
            estimateItemRepository.save(EstimateItem.builder()
                    .estimate(est).type(ItemType.WORK).name(percent.startsWith("-") ? "Знижка" : "Транспортні")
                    .unit(Unit.PERCENT).percentBaseKind(PercentBaseKind.TOTAL)
                    .quantity(new BigDecimal(percent)).unitPrice(new BigDecimal("0.00"))
                    .lineTotal(subtotal.multiply(new BigDecimal(percent))
                            .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP))
                    .sortOrder(1).build());
        }

        for (String part : parts) {
            WorkActResponse act = createInterim(p.getId(), owner.getId());
            setSingleLine(act.id(), owner.getId(), est.getId(), position.getId(), part, price);
            workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        }

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().contracted()).isEqualByComparingTo(contract);
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo(contract);
    }

    @Test
    void actsCloseAnEstimateWithASurchargeLine_acceptedEqualsContracted() throws Exception {
        // The mirror failure: «Транспортні +10 %» could never be closed at all, so «Прийнято
        // актами» stopped 1 450 short of a fully delivered contract and the master looked unpaid on
        // his own screen. Billing it as an additional line would have counted it twice instead.
        User owner = newOwner();
        Project p = newProject(owner);
        Estimate est = estimateWithTotalPercent(p, "10.000");
        UUID line = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId())
                .get(0).getId();

        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), line, "100.000", "145.00");
        assertThat(workActService.get(act.id(), owner.getId()).total())
                .isEqualByComparingTo("15950.00"); // 14 500 + 1 450
        workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Клієнт"), owner.getId());

        ObjectEconomyResponse economy = objectExpenseService.economy(p.getId(), owner.getId());
        assertThat(economy.acts().contracted()).isEqualByComparingTo("15950.00");
        assertThat(economy.acts().acceptedByActs()).isEqualByComparingTo("15950.00");
    }

    @Test
    void anUnverifiedMastersOfflineSignature_landsButSaysTheClientCopyWasNotSent() throws Exception {
        // The copy is OUR letter (share-without-verification); the paper is signed, so only it waits.
        User owner = newOwner();
        Project p = newProject(owner);
        p.setClient(clientRepository.save(com.majstr.backend.entity.Client.builder()
                .owner(owner).fullName("Олена").phone("+380671112233").email("olena@example.com").build()));
        projectRepository.save(p);
        Estimate est = signedEstimateWithLine(p, "Шпаклювання", "10.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00");

        WorkActResponse signed = workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Олена"), owner.getId());

        assertThat(signed.status()).isEqualTo(WorkActStatus.SIGNED);
        assertThat(signed.clientCopyWithheld()).isTrue();
    }

    @Test
    void aVerifiedMastersOfflineSignature_carriesNoWithheldFlag() throws Exception {
        User owner = newOwner();
        owner.setEmailVerified(true);
        userRepository.save(owner);
        Project p = newProject(owner);
        p.setClient(clientRepository.save(com.majstr.backend.entity.Client.builder()
                .owner(owner).fullName("Олена").phone("+380671112233").email("olena@example.com").build()));
        projectRepository.save(p);
        Estimate est = signedEstimateWithLine(p, "Шпаклювання", "10.000", "145.00");
        UUID lineId = estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(est.getId()).get(0).getId();
        WorkActResponse act = createInterim(p.getId(), owner.getId());
        setSingleLine(act.id(), owner.getId(), est.getId(), lineId, "10.000", "145.00");

        WorkActResponse signed = workActService.signOffline(act.id(), new WorkActSignOfflineRequest("Олена"), owner.getId());

        assertThat(signed.clientCopyWithheld()).isNull();
    }

    // ---- fixtures ---------------------------------------------------------------

    private WorkActResponse createInterim(UUID projectId, UUID ownerId) {
        return workActService.create(projectId,
                new WorkActCreateRequest(WorkActKind.INTERIM, null, LocalDate.now(), LocalDate.now().minusDays(7),
                        LocalDate.now(), null, null, null, null, null, null), ownerId, null);
    }

    private WorkActResponse setSingleLine(UUID actId, UUID ownerId, UUID estimateId, UUID estimateItemId,
                                          String qty, String price) {
        return workActService.replaceItems(actId, new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(estimateItemId, estimateId, ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal(price), new BigDecimal(qty)))), ownerId);
    }

    /**
     * A signed estimate: one 100 м² × 145 ₴ work line plus one «% від кошторису» of {@code percent}
     * (a minus is a discount). {@code lineTotal} is written by hand, as every fixture here does —
     * these bypass the service, which is the only thing that writes it in production (V88).
     */
    private Estimate estimateWithTotalPercent(Project project, String percent) {
        Estimate est = estimateRepository.save(Estimate.builder()
                .project(project).status(EstimateStatus.SIGNED).countInEconomy(true).build());
        estimateItemRepository.save(EstimateItem.builder()
                .estimate(est).type(ItemType.WORK).name("Робота").unit(Unit.M2)
                .quantity(new BigDecimal("100.000")).unitPrice(new BigDecimal("145.00"))
                .lineTotal(new BigDecimal("14500.00")).sortOrder(0).build());
        estimateItemRepository.save(EstimateItem.builder()
                .estimate(est).type(ItemType.WORK)
                .name(percent.startsWith("-") ? "Знижка" : "Транспортні")
                .unit(Unit.PERCENT).percentBaseKind(PercentBaseKind.TOTAL)
                .quantity(new BigDecimal(percent)).unitPrice(new BigDecimal("0.00"))
                .lineTotal(new BigDecimal("14500.00").multiply(new BigDecimal(percent))
                        .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP))
                .sortOrder(1).build());
        return est;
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
        return signedEstimateWithLine(project, name, qty, price, true);
    }

    private Estimate signedEstimateWithLine(Project project, String name, String qty, String price, boolean counted) {
        Estimate est = estimateRepository.save(Estimate.builder()
                .project(project).status(EstimateStatus.SIGNED).countInEconomy(counted).build());
        estimateItemRepository.save(EstimateItem.builder()
                .estimate(est).type(ItemType.WORK).name(name).unit(Unit.M2)
                .quantity(new BigDecimal(qty)).unitPrice(new BigDecimal(price))
                .lineTotal(new BigDecimal(qty).multiply(new BigDecimal(price)).setScale(2))
                .sortOrder(0).build());
        return est;
    }

    /** Stands in for a receipt created before the item transfer was removed — nothing in the API
     *  can set this flag any more, and the queries that honour it must still be exercised. */
    private void markItemized(UUID receiptId) {
        var receipt = receiptRepository.findById(receiptId).orElseThrow();
        receipt.setItemized(true);
        receiptRepository.saveAndFlush(receipt);
    }

    private WorkAct rawAct(User owner, Project project, String number, WorkActKind kind) {
        return WorkAct.builder()
                .userId(owner.getId()).project(project).number(number).kind(kind)
                .status(WorkActStatus.DRAFT).issuedAt(LocalDate.now())
                .periodFrom(LocalDate.now().minusDays(1)).periodTo(LocalDate.now()).build();
    }
}
