package com.majstr.backend.integration;

import com.majstr.backend.dto.ObjectMoneyResponse;
import com.majstr.backend.dto.ProjectReceiptRequest;
import com.majstr.backend.dto.WorkActCreateRequest;
import com.majstr.backend.dto.WorkActItemsRequest;
import com.majstr.backend.dto.WorkActResponse;
import com.majstr.backend.dto.SignRequest;
import com.majstr.backend.dto.WorkActReceiptPossibleTwin;
import com.majstr.backend.dto.WorkActReceiptResponse;
import com.majstr.backend.dto.WorkActReceiptTwinRequest;
import com.majstr.backend.dto.WorkActSignOfflineRequest;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.service.ProjectPortalService;
import com.majstr.backend.service.PublicActPortalService;
import com.majstr.backend.service.WorkActReceiptService;
import com.majstr.backend.storage.StorageService;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.CashFlowService;
import com.majstr.backend.service.ProjectReceiptService;
import com.majstr.backend.service.WorkActService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One paper WITHOUT a fiscal QR, filed both on the object («Чеки обʼєкта») and on an act («Чеки та
 * рахунки») — iteration-receipt-link. Until V235 the printed fn + id was the only thing that made the two
 * rows one paper; a market stall's slip has none, so the act billed it AND the object kept it.
 *
 * <p>A) «клієнт поверне» + the same paper on a signed act: the client was asked for it twice — once in
 * «За договором» through the act, once in «Клієнт винен за матеріал».
 * B) «моя витрата» + the same paper on a signed act: the cost sat in «Витрачено» twice, whichever way the
 * act posts its receipts.</p>
 *
 * <p>The link by id ({@code source_project_receipt_id}) is what the act's «Взяти з чеків обʼєкта» and
 * the «Так, це він» answer write; these tests set it directly to pin what it must MEAN.</p>
 */
class ReceiptLinkIntegrationTest extends IntegrationTestBase {

    private static final String PAPER = "3000.00";

    @Autowired JdbcTemplate jdbc;
    @Autowired WorkActService workActService;
    @Autowired ProjectReceiptService projectReceiptService;
    @Autowired CashFlowService cashService;
    @Autowired UserRepository userRepository;
    @Autowired ProjectRepository projectRepository;
    @Autowired EstimateRepository estimateRepository;
    @Autowired EstimateItemRepository estimateItemRepository;
    @Autowired WorkActReceiptService receiptService;
    @Autowired ProjectPortalService portalService;
    @Autowired PublicActPortalService actPortal;
    @Autowired StorageService storage;
    @Autowired com.majstr.backend.repository.WorkActRepository workActRepository;
    @Autowired com.majstr.backend.repository.ProjectShareLinkRepository linkRepository;

    private User owner;
    private Project project;
    private Estimate estimate;
    private EstimateItem line;

    @BeforeEach
    void seed() {
        String u = UUID.randomUUID().toString();
        owner = userRepository.save(User.builder()
                .email(u + "@majstr.test").emailCanonical(u + "@majstr.test").passwordHash("x")
                .fullName("Майстер").phone("+380000000000").companyName("ФОП")
                .plan(Plan.PRO).referralCode(u.substring(0, 10)).build());
        project = projectRepository.save(Project.builder()
                .owner(owner).name("Обʼєкт").address("вул. Тестова, 1")
                .status(ProjectStatus.IN_PROGRESS).build());
        estimate = estimateRepository.save(Estimate.builder()
                .project(project).status(EstimateStatus.SIGNED).countInEconomy(true).build());
        line = estimateItemRepository.save(EstimateItem.builder()
                .estimate(estimate).type(ItemType.WORK).name("Робота").unit(Unit.M2)
                .quantity(new BigDecimal("100.000")).unitPrice(new BigDecimal("100.00"))
                .lineTotal(new BigDecimal("10000.00")).sortOrder(0).build());
    }

    // ---- A: «клієнт поверне» --------------------------------------------------------------------

    @Test
    void aReimbursablePaperTakenIntoASignedAct_isNoLongerOwedOnTheObject() {
        UUID objectReceipt = objectReceipt();
        UUID act = actWithLinkedReceipt(objectReceipt, true);

        sign(act);

        ObjectMoneyResponse money = cashService.objectMoney(owner.getId(), project.getId());
        // The act billed it into «За договором»; the object must stop asking for it as well.
        assertThat(money.materials().outstanding()).isEqualByComparingTo("0");
        assertThat(billedOn(objectReceipt)).isEqualTo(act);
    }

    // ---- B: «моя витрата» ----------------------------------------------------------------------

    @Test
    void anOwnCostPaperOnAnActThatPostsExpenses_isSpentOnce() {
        UUID objectReceipt = ownCost(objectReceipt());
        UUID act = actWithLinkedReceipt(objectReceipt, true);

        sign(act);

        assertSpentOnce();
    }

    @Test
    void anOwnCostPaperOnAnActThatDoesNotPostExpenses_isSpentOnce() {
        UUID objectReceipt = ownCost(objectReceipt());
        UUID act = actWithLinkedReceipt(objectReceipt, false);

        sign(act);

        assertSpentOnce();
    }

    private void assertSpentOnce() {
        ObjectMoneyResponse money = cashService.objectMoney(owner.getId(), project.getId());
        assertThat(money.expense()).isEqualByComparingTo(PAPER);
        // «Мої гроші» reads the same feed: the two screens must agree.
        LocalDate today = LocalDate.now(com.majstr.backend.config.LocalizationConfig.ZONE);
        assertThat(cashService.flow(owner.getId(), today.minusDays(1), today.plusDays(1), false).expense())
                .isEqualByComparingTo(PAPER);
    }

    // ---- «Взяти з чеків обʼєкта»: the real door --------------------------------------------------

    @Test
    void takingAnObjectReceipt_copiesItByValue_withItsOwnPhoto_andSettlesAtTheSignature() throws Exception {
        UUID objectReceipt = objectReceiptWithPhoto(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3});
        UUID act = draftAct(true);

        WorkActReceiptResponse taken = receiptService.addFromObject(act, owner.getId(), null, objectReceipt);

        assertThat(taken.sourceProjectReceiptId()).isEqualTo(objectReceipt);
        assertThat(taken.label()).isEqualTo("Ринок");
        assertThat(taken.amount()).isEqualByComparingTo(PAPER);
        assertThat(taken.hasPhoto()).isTrue();
        String actKey = jdbc.queryForObject("SELECT storage_key FROM work_act_receipt WHERE id = ?", String.class, taken.id());
        String objectKey = jdbc.queryForObject("SELECT storage_key FROM project_receipt WHERE id = ?", String.class, objectReceipt);
        assertThat(actKey).isNotEqualTo(objectKey); // never one key under two rows
        // The object's list says where it went, before the signature.
        assertThat(projectReceiptService.list(project.getId(), owner.getId()).items().getFirst().inOpenActNumber())
                .isNotNull();
        // A linked pair is a known twin, not a «duplicate» warning.
        assertThat(receiptService.list(act, owner.getId()).getFirst().duplicateOf()).isNull();

        sign(act);
        assertThat(cashService.objectMoney(owner.getId(), project.getId()).materials().outstanding())
                .isEqualByComparingTo("0");
    }

    @Test
    void oneObjectReceipt_cannotBeTakenTwice_butARejectedActFreesIt() throws Exception {
        UUID objectReceipt = objectReceipt();
        UUID first = draftAct(true);
        receiptService.addFromObject(first, owner.getId(), null, objectReceipt);

        assertThatThrownBy(() -> receiptService.addFromObject(first, owner.getId(), null, objectReceipt))
                .isInstanceOfSatisfying(WorkActConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WORK_ACT_RECEIPT_ALREADY_TAKEN"));

        // The client declined that act: it bills nothing, so the paper may go on the next one.
        jdbc.update("UPDATE work_act SET status = 'REJECTED' WHERE id = ?", first);
        UUID next = draftAct(true);
        assertThat(receiptService.addFromObject(next, owner.getId(), null, objectReceipt).sourceProjectReceiptId())
                .isEqualTo(objectReceipt);
    }

    @Test
    void anObjectReceiptOfAnotherObject_isNotFound() {
        Project other = projectRepository.save(Project.builder()
                .owner(owner).name("Інший").address("вул. 2").status(ProjectStatus.IN_PROGRESS).build());
        UUID foreign = UUID.randomUUID();
        jdbc.update("INSERT INTO project_receipt (id, project_id, label, amount, sort_order) VALUES (?, ?, 'Х', 10, 0)",
                foreign, other.getId());
        UUID act = draftAct(true);

        assertThatThrownBy(() -> receiptService.addFromObject(act, owner.getId(), null, foreign))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    /** One paper — one act, by link too: the publish, the master's signature and the client's refuse. */
    @Test
    void aLinkAlreadyBilledOnASignedAct_isRefusedAtEveryDoor() throws Exception {
        UUID objectReceipt = objectReceipt();
        UUID first = actWithLinkedReceipt(objectReceipt, true);
        sign(first);
        UUID second = actWithLinkedReceipt(objectReceipt, true); // written past the take check on purpose

        assertThatThrownBy(() -> portalService.updateAct(second, owner.getId()))
                .isInstanceOfSatisfying(WorkActConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WORK_ACT_RECEIPT_ALREADY_BILLED"));
        assertThatThrownBy(() -> workActService.signOffline(second, new WorkActSignOfflineRequest("К"), owner.getId()))
                .isInstanceOfSatisfying(WorkActConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WORK_ACT_RECEIPT_ALREADY_BILLED"));
        jdbc.update("UPDATE work_act SET status = 'SENT', sent_at = now() WHERE id = ?", second);
        String token = actLink(second);
        long version = jdbc.queryForObject("SELECT version FROM work_act WHERE id = ?", Long.class, second);
        assertThatThrownBy(() -> actPortal.sign(token, new SignRequest("Клієнт", null, version), "127.0.0.1", "t"))
                .isInstanceOfSatisfying(WorkActConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("WORK_ACT_RECEIPT_ALREADY_BILLED"));
    }

    @Test
    void deletingEitherRow_leavesTheOtherRowsPhoto() throws Exception {
        UUID objectReceipt = objectReceiptWithPhoto(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 9});
        UUID act = draftAct(true);
        WorkActReceiptResponse taken = receiptService.addFromObject(act, owner.getId(), null, objectReceipt);
        String actKey = jdbc.queryForObject("SELECT storage_key FROM work_act_receipt WHERE id = ?", String.class, taken.id());
        String objectKey = jdbc.queryForObject("SELECT storage_key FROM project_receipt WHERE id = ?", String.class, objectReceipt);

        projectReceiptService.delete(project.getId(), objectReceipt, owner.getId());
        assertThat(stored(actKey)).isTrue();
        assertThat(jdbc.queryForObject("SELECT source_project_receipt_id FROM work_act_receipt WHERE id = ?",
                UUID.class, taken.id())).isNull(); // ON DELETE SET NULL — the act's copy stays whole

        UUID again = objectReceiptWithPhoto(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 8});
        String againKey = jdbc.queryForObject("SELECT storage_key FROM project_receipt WHERE id = ?", String.class, again);
        WorkActReceiptResponse second = receiptService.addFromObject(act, owner.getId(), null, again);
        receiptService.delete(act, second.id(), owner.getId());
        assertThat(stored(againKey)).isTrue();
        assertThat(objectKey).isNotNull();
    }

    @Test
    void deletingADraftActWithReceipts_freesTheObjectReceipt_andKeepsItsPhoto() throws Exception {
        UUID objectReceipt = objectReceiptWithPhoto(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 7});
        String objectKey = jdbc.queryForObject("SELECT storage_key FROM project_receipt WHERE id = ?", String.class, objectReceipt);
        UUID act = draftAct(true);
        receiptService.addFromObject(act, owner.getId(), null, objectReceipt);
        actReceipt(act, "500.00"); // and a paper photographed on the act itself

        // It used to load the receipt rows to collect their photo keys, and the flush then refused a
        // row pointing at the removed act — a 500 on every act with a receipt.
        workActService.delete(act, owner.getId());

        assertThat(workActRepository.existsById(act)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_act_receipt WHERE work_act_id = ?",
                Integer.class, act)).isZero();
        assertThat(projectReceiptService.list(project.getId(), owner.getId()).items().getFirst().inOpenActNumber())
                .isNull();
        assertThat(stored(objectKey)).isTrue();
    }

    // ---- the safety net: a paper photographed twice anyway --------------------------------------

    @Test
    void aSameSumPaperWithinThreeDays_isAsked_andTheAnswerSticks() {
        UUID objectReceipt = objectReceipt();
        jdbc.update("UPDATE project_receipt SET issued_at = CURRENT_DATE - 2 WHERE id = ?", objectReceipt);
        UUID act = draftAct(true);
        UUID again = actReceipt(act, PAPER);

        WorkActReceiptResponse asked = receiptService.list(act, owner.getId()).getFirst();
        assertThat(asked.possibleTwins()).extracting(WorkActReceiptPossibleTwin::projectReceiptId)
                .containsExactly(objectReceipt);

        // «Ні, інший» — never asked again.
        receiptService.answerTwin(act, again, owner.getId(), new WorkActReceiptTwinRequest(null));
        assertThat(receiptService.list(act, owner.getId()).getFirst().possibleTwins()).isEmpty();

        // Another paper on the same act, «Так, це він» — linked, and the object receipt is no longer free.
        UUID third = actReceipt(act, PAPER);
        jdbc.update("UPDATE work_act_receipt SET twin_dismissed = false WHERE id = ?", again);
        WorkActReceiptResponse linked = receiptService.answerTwin(act, third, owner.getId(),
                new WorkActReceiptTwinRequest(objectReceipt));
        assertThat(linked.sourceProjectReceiptId()).isEqualTo(objectReceipt);
        assertThat(receiptService.list(act, owner.getId()))
                .allSatisfy(r -> assertThat(r.possibleTwins()).isEmpty());
    }

    @Test
    void aDifferentSum_orAPaperWithACode_isNeverAsked() {
        UUID objectReceipt = objectReceipt();
        UUID act = draftAct(true);
        actReceipt(act, "2999.99");
        UUID coded = actReceipt(act, PAPER);
        jdbc.update("UPDATE work_act_receipt SET fiscal_fn = '4000', fiscal_id = '1' WHERE id = ?", coded);
        jdbc.update("UPDATE project_receipt SET issued_at = CURRENT_DATE WHERE id = ?", objectReceipt);

        assertThat(receiptService.list(act, owner.getId())).allSatisfy(r -> assertThat(r.possibleTwins()).isEmpty());
    }

    // ---- fixtures ------------------------------------------------------------------------------

    /** An object receipt without a fiscal QR — the market stall's slip. */
    private UUID objectReceipt() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO project_receipt (id, project_id, label, amount, issued_at, storage_key, sort_order)
                VALUES (?, ?, 'Ринок', ?::numeric, CURRENT_DATE, 'object-receipts/' || ?, 0)
                """, id, project.getId(), PAPER, id);
        return id;
    }

    /** «моя витрата»: posts its own MATERIALS expense, as the screen does. */
    private UUID ownCost(UUID receiptId) {
        projectReceiptService.update(project.getId(), receiptId, owner.getId(), new ProjectReceiptRequest(
                "Ринок", new BigDecimal(PAPER), LocalDate.now(), false, null, null));
        return receiptId;
    }

    /** A draft act with one line and the same paper as an act receipt, linked to the object's row. */
    private UUID actWithLinkedReceipt(UUID objectReceiptId, boolean receiptsToExpenses) {
        UUID actId = draftAct(receiptsToExpenses);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO work_act_receipt (id, work_act_id, label, amount, returned_amount, issued_at,
                                              storage_key, sort_order, itemized, created_at, version,
                                              source_project_receipt_id)
                VALUES (?, ?, 'Ринок', ?::numeric, 0, CURRENT_DATE, 'act-receipts/' || ?, 0, false, now(), 0, ?)
                """, id, actId, PAPER, id, objectReceiptId);
        return actId;
    }

    /** A draft act with one line; an earlier act of the object is signed or rejected by the tests first. */
    private UUID draftAct(boolean receiptsToExpenses) {
        WorkActResponse act = workActService.create(project.getId(),
                new WorkActCreateRequest(WorkActKind.INTERIM, null, LocalDate.now(),
                        LocalDate.now().minusDays(7), LocalDate.now(), null, null, null, null, null, null),
                owner.getId(), null);
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(line.getId(), estimate.getId(), ItemType.WORK, "Робота", null,
                        Unit.M2, new BigDecimal("100.00"), new BigDecimal("10")))), owner.getId());
        jdbc.update("UPDATE work_act SET receipts_to_expenses = ? WHERE id = ?", receiptsToExpenses, act.id());
        return act.id();
    }

    /** An act receipt photographed again — no code, no link. */
    private UUID actReceipt(UUID actId, String amount) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO work_act_receipt (id, work_act_id, label, amount, returned_amount, issued_at,
                                              storage_key, sort_order, itemized, created_at, version)
                VALUES (?, ?, 'Ринок', ?::numeric, 0, CURRENT_DATE, 'act-receipts/' || ?, 0, false, now(), 0)
                """, id, actId, amount, id);
        return id;
    }

    private UUID objectReceiptWithPhoto(byte[] jpeg) throws java.io.IOException {
        UUID id = objectReceipt();
        String key = storage.store(new java.io.ByteArrayInputStream(jpeg), jpeg.length, "object-receipts", "jpg",
                "image/jpeg").key();
        jdbc.update("UPDATE project_receipt SET storage_key = ? WHERE id = ?", key, id);
        return id;
    }

    private boolean stored(String key) throws java.io.IOException {
        try (var in = storage.open(key).orElse(null)) {
            return in != null;
        }
    }

    private String actLink(UUID actId) {
        com.majstr.backend.entity.WorkAct act = workActRepository.findById(actId).orElseThrow();
        return linkRepository.save(com.majstr.backend.entity.ProjectShareLink.builder()
                .project(projectRepository.findById(project.getId()).orElseThrow())
                .token("act-" + UUID.randomUUID())
                .kind(com.majstr.backend.entity.ShareLinkKind.ACT)
                .workAct(act)
                .revoked(false)
                .build()).getToken();
    }

    private void sign(UUID actId) {
        try {
            workActService.signOffline(actId, new WorkActSignOfflineRequest("Клієнт"), owner.getId());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private UUID billedOn(UUID objectReceiptId) {
        return jdbc.queryForObject("SELECT billed_on_act_id FROM project_receipt WHERE id = ?", UUID.class,
                objectReceiptId);
    }
}
