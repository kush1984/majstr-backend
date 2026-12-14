package com.majstr.backend.service;

import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.dto.ProjectResponse;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ObjectStage;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.ProjectMessageRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class ProjectServiceTest {

    @Mock ProjectRepository projectRepository;
    @Mock EstimateRepository estimateRepository;
    @Mock ProjectMessageRepository messageRepository;
    @Mock UserRepository userRepository;
    @Mock ClientService clientService;
    @Mock com.majstr.backend.feature.LimitService limitService;
    // Needed since delete() also cleans up the project's stored photos — without these
    // @InjectMocks would leave them null and delete would NPE.
    @Mock com.majstr.backend.repository.ProjectPhotoRepository photoRepository;
    @Mock com.majstr.backend.repository.ProjectReceiptRepository projectReceiptRepository;
    @Mock com.majstr.backend.repository.WorkActReceiptRepository workActReceiptRepository;
    @Mock com.majstr.backend.repository.ProjectMessageFileRepository messageFileRepository;
    @Mock ProjectDeleteGuard deleteGuard;
    @Mock StorageCleanup cleanup;
    @Mock com.majstr.backend.repository.SignedDocumentRepository signedDocumentRepository;
    @Mock com.majstr.backend.repository.PhotoMarkupRepository photoMarkupRepository; // V233
    // updateStatus archives/unarchives the object's shopping list, so this one must not be null.
    @Mock com.majstr.backend.repository.ShoppingListRepository shoppingListRepository;
    @Mock com.majstr.backend.repository.ShoppingListItemRepository shoppingListItemRepository;
    @Mock com.majstr.backend.feature.ObjectWriteGuard objectWriteGuard;
    // Leaving COMPLETED turns a SIGNED FINAL act interim (iteration-final-act).
    @Mock com.majstr.backend.repository.WorkActRepository workActRepository;
    // Completing asks what the client still owes (V238); nothing, unless a test says otherwise.
    @Mock ClientDebtCalculator debtCalculator;
    // An object «В роботі» on the list carries its works axis (object-card-progress); empty unless a test says.
    @Mock WorksAxis worksAxis;

    @org.junit.jupiter.api.BeforeEach
    void noContract() {
        java.math.BigDecimal z = java.math.BigDecimal.ZERO;
        org.mockito.Mockito.lenient().when(worksAxis.of(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new com.majstr.backend.dto.ObjectEconomyActsResponse(z, z, z, z));
    }

    @org.junit.jupiter.api.BeforeEach
    void nothingOwed() {
        org.mockito.Mockito.lenient().when(debtCalculator.owes(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.math.BigDecimal.ZERO);
    }
    @InjectMocks ProjectService projectService;

    /** Every object writable unless a test says otherwise — the rule itself is ObjectWriteGuardTest's. */
    @org.junit.jupiter.api.BeforeEach
    void everyObjectWritable() {
        org.mockito.Mockito.lenient().when(objectWriteGuard.isWritable(any())).thenReturn(true);
        org.mockito.Mockito.lenient().when(objectWriteGuard.writableIn(any())).thenReturn(p -> true);
    }

    private final UUID ownerId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();

    private Project owned(ProjectStatus status, Instant completedAt) {
        return Project.builder()
                .id(projectId)
                .owner(User.builder().id(ownerId).build())
                .name("P").address("A")
                .status(status)
                .completedAt(completedAt)
                .build();
    }

    @Test
    void updateStatus_toCompleted_stampsCompletedAt() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());

        ProjectResponse r = projectService.updateStatus(projectId, ProjectStatus.COMPLETED, ownerId);

        assertThat(p.getCompletedAt()).isNotNull();
        assertThat(p.getStatus()).isEqualTo(ProjectStatus.COMPLETED);
        assertThat(r.completedAt()).isNotNull();
        assertThat(r.latestEstimateTotal()).isNull();
        assertThat(r.estimateStatus()).isNull();
    }

    @Test
    void updateStatus_toCompletedWithMoneyOwed_waitsForPayment_thenThePaymentCompletesIt() {
        // V238: a completion with money still owed parks the object; the clearing payment completes it.
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(debtCalculator.owes(projectId)).willReturn(new java.math.BigDecimal("12500.00"));

        ProjectResponse r = projectService.updateStatus(projectId, ProjectStatus.COMPLETED, ownerId);

        assertThat(p.getStatus()).isEqualTo(ProjectStatus.AWAITING_PAYMENT);
        assertThat(p.getCompletedAt()).isNull();
        assertThat(r.stage()).isEqualTo(com.majstr.backend.entity.ObjectStage.AWAITING_PAYMENT);
        assertThat(r.clientOwes()).isEqualByComparingTo("12500.00");

        given(debtCalculator.owes(projectId)).willReturn(java.math.BigDecimal.ZERO);
        projectService.settleIfPaid(projectId);

        assertThat(p.getStatus()).isEqualTo(ProjectStatus.COMPLETED);
        assertThat(p.getCompletedAt()).isNotNull();
    }

    @Test
    void updateStatus_completedToCompleted_keepsOriginalStamp() {
        Instant original = Instant.parse("2026-01-15T10:00:00Z");
        Project p = owned(ProjectStatus.COMPLETED, original);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());

        projectService.updateStatus(projectId, ProjectStatus.COMPLETED, ownerId);

        assertThat(p.getCompletedAt()).isEqualTo(original);
    }

    @Test
    void updateStatus_leavingCompleted_turnsSignedFinalActInterim() {
        // iteration-final-act: an object taken back to work must be able to take new acts, and a
        // SIGNED FINAL act refuses every one — so it becomes interim, stamped.
        Project p = owned(ProjectStatus.COMPLETED, Instant.parse("2026-01-15T10:00:00Z"));
        com.majstr.backend.entity.WorkAct fin = com.majstr.backend.entity.WorkAct.builder()
                .kind(com.majstr.backend.entity.WorkActKind.FINAL)
                .status(com.majstr.backend.entity.WorkActStatus.SIGNED).build();
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(workActRepository.findByProjectIdAndKindAndStatus(projectId,
                com.majstr.backend.entity.WorkActKind.FINAL, com.majstr.backend.entity.WorkActStatus.SIGNED))
                .willReturn(List.of(fin));

        projectService.updateStatus(projectId, ProjectStatus.IN_PROGRESS, ownerId);

        assertThat(fin.getKind()).isEqualTo(com.majstr.backend.entity.WorkActKind.INTERIM);
        assertThat(fin.getFinalRevertedAt()).isNotNull();
    }

    @Test
    void updateStatus_leavingCompleted_clearsStamp() {
        Project p = owned(ProjectStatus.COMPLETED, Instant.parse("2026-01-15T10:00:00Z"));
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());

        projectService.updateStatus(projectId, ProjectStatus.IN_PROGRESS, ownerId);

        assertThat(p.getCompletedAt()).isNull();
    }

    @Test
    void update_doesNotShiftCompletedAt() {
        Instant original = Instant.parse("2026-01-15T10:00:00Z");
        Project p = owned(ProjectStatus.COMPLETED, original);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());

        projectService.update(projectId, new ProjectRequest("New name", "New addr", null, null), ownerId);

        assertThat(p.getCompletedAt()).isEqualTo(original);
        assertThat(p.getStatus()).isEqualTo(ProjectStatus.COMPLETED);
    }

    /** V192: the address is optional, and an edit can add it, change it or take it back. */
    @Test
    void update_addsChangesAndClearsTheAddress() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());

        projectService.update(projectId, new ProjectRequest("Хата", "  вул. Нова 3 ", null, null), ownerId);
        assertThat(p.getAddress()).isEqualTo("вул. Нова 3");

        projectService.update(projectId, new ProjectRequest("Хата", "   ", null, null), ownerId);
        assertThat(p.getAddress()).isNull();
        assertThat(p.getName()).isEqualTo("Хата");
    }

    @Test
    void create_withoutAnAddress_storesNone() {
        UUID requestedId = UUID.randomUUID();
        given(projectRepository.findById(requestedId)).willReturn(Optional.empty());
        given(userRepository.getReferenceById(ownerId)).willReturn(User.builder().id(ownerId).build());
        given(projectRepository.save(any(Project.class))).willAnswer(inv -> inv.getArgument(0));

        ProjectResponse r = projectService.create(new ProjectRequest("Хата", null, null, null), ownerId, requestedId);

        assertThat(r.address()).isNull();
        assertThat(r.name()).isEqualTo("Хата");
    }

    @Test
    void get_populatesLatestEstimateSummary() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.<Object[]>of(
                new Object[]{projectId, "SENT", new BigDecimal("1500.00")}
        ));

        ProjectResponse r = projectService.get(projectId, ownerId);

        assertThat(r.latestEstimateTotal()).isEqualByComparingTo("1500.00");
        assertThat(r.estimateStatus()).isEqualTo(EstimateStatus.SENT);
    }

    @Test
    void get_noEstimate_leavesSummaryNull() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());

        ProjectResponse r = projectService.get(projectId, ownerId);

        assertThat(r.latestEstimateTotal()).isNull();
        assertThat(r.estimateStatus()).isNull();
    }

    @Test
    void list_includesUnreadQuestionCounts() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)).willReturn(List.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(messageRepository.countUnreadByProjectIds(anyCollection())).willReturn(List.<Object[]>of(
                new Object[]{projectId, 3L}
        ));

        List<ProjectResponse> list = projectService.listForOwner(ownerId, null);

        assertThat(list).hasSize(1);
        assertThat(list.get(0).unreadQuestions()).isEqualTo(3L);
    }

    @Test
    void list_noUnreadQuestions_defaultsToZero() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)).willReturn(List.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(messageRepository.countUnreadByProjectIds(anyCollection())).willReturn(List.of());

        List<ProjectResponse> list = projectService.listForOwner(ownerId, null);

        assertThat(list.get(0).unreadQuestions()).isZero();
    }

    // ---- object-status-unification: derived stage --------------------------------------------

    @Test
    void get_computesStageFromTheSignedFlag() {
        Project p = owned(ProjectStatus.ESTIMATING, null); // raw status no longer drives display
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(projectRepository.findStageFlags(anyCollection())).willReturn(List.<Object[]>of(
                new Object[]{projectId, true, false} // has a SIGNED estimate
        ));

        ProjectResponse r = projectService.get(projectId, ownerId);

        assertThat(r.stage()).isEqualTo(ObjectStage.IN_PROGRESS);
    }

    @Test
    void get_noEstimatesAtAll_isAssessment() {
        Project p = owned(ProjectStatus.DRAFT, null);
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(projectRepository.findStageFlags(anyCollection())).willReturn(List.of()); // no row at all

        ProjectResponse r = projectService.get(projectId, ownerId);

        assertThat(r.stage()).isEqualTo(ObjectStage.ASSESSMENT);
    }

    @Test
    void list_filtersByTheDerivedStage_notTheRawProjectStatus() {
        UUID inProgressId = projectId;
        UUID assessmentId = UUID.randomUUID();
        Project inProgress = owned(ProjectStatus.ESTIMATING, null); // raw status intentionally "wrong"
        Project assessment = Project.builder()
                .id(assessmentId).owner(User.builder().id(ownerId).build())
                .name("P2").address("A").status(ProjectStatus.DRAFT).build();
        given(projectRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId))
                .willReturn(List.of(inProgress, assessment));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(messageRepository.countUnreadByProjectIds(anyCollection())).willReturn(List.of());
        given(projectRepository.findStageFlags(anyCollection())).willReturn(List.<Object[]>of(
                new Object[]{inProgressId, true, false}
        ));

        List<ProjectResponse> shown = projectService.listForOwner(ownerId, ObjectStage.IN_PROGRESS);

        assertThat(shown).extracting(ProjectResponse::id).containsExactly(inProgressId);
    }

    // ---- object-card-progress: «Роботи N % · Оплата N %» on an object «В роботі» -------------------

    @Test
    void list_inProgress_carriesTheEconomysWorksAxis_manualClosesCountAsDone() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)).willReturn(List.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(projectRepository.findStageFlags(anyCollection())).willReturn(List.<Object[]>of(
                new Object[]{projectId, true, false}));
        given(worksAxis.of(projectId)).willReturn(new com.majstr.backend.dto.ObjectEconomyActsResponse(
                new java.math.BigDecimal("10000"), new java.math.BigDecimal("4000"),
                new java.math.BigDecimal("10000"), new java.math.BigDecimal("2000")));

        ProjectResponse.WorkProgress progress = projectService.listForOwner(ownerId, null).get(0).progress();

        assertThat(progress).isNotNull();
        assertThat(progress.contracted()).isEqualByComparingTo("10000");
        assertThat(progress.done()).isEqualByComparingTo("6000");   // acts 4 000 + closed by hand 2 000
        assertThat(progress.paid()).isEqualByComparingTo("10000");  // fully paid, still «В роботі»
    }

    @Test
    void list_inProgress_withNothingCountedInTheEconomy_hasNoProgress() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null);
        given(projectRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)).willReturn(List.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(projectRepository.findStageFlags(anyCollection())).willReturn(List.<Object[]>of(
                new Object[]{projectId, true, false}));

        assertThat(projectService.listForOwner(ownerId, null).get(0).progress()).isNull();
    }

    @Test
    void list_notInProgress_neverReadsTheWorksAxis() {
        Project p = owned(ProjectStatus.DRAFT, null);
        given(projectRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)).willReturn(List.of(p));
        given(estimateRepository.findLatestEstimateSummaries(anyCollection())).willReturn(List.of());
        given(projectRepository.findStageFlags(anyCollection())).willReturn(List.of());

        assertThat(projectService.listForOwner(ownerId, null).get(0).progress()).isNull();
        org.mockito.Mockito.verifyNoInteractions(worksAxis);
    }

    @Test
    void updateStatus_foreignProject_throwsAccessDenied() {
        Project p = owned(ProjectStatus.IN_PROGRESS, null); // owned by ownerId
        given(projectRepository.findById(projectId)).willReturn(Optional.of(p));

        UUID stranger = UUID.randomUUID();
        assertThatThrownBy(() -> projectService.updateStatus(projectId, ProjectStatus.COMPLETED, stranger))
                .isInstanceOf(AccessDeniedException.class);
    }

    // ---- offline authoring: client-provided UUID makes create idempotent -----------------------

    @Test
    void create_withRequestedId_persistsThatId() {
        UUID requestedId = UUID.randomUUID();
        given(projectRepository.findById(requestedId)).willReturn(Optional.empty());
        given(userRepository.getReferenceById(ownerId)).willReturn(User.builder().id(ownerId).build());
        given(projectRepository.save(any(Project.class))).willAnswer(inv -> inv.getArgument(0));

        ProjectResponse r = projectService.create(
                new ProjectRequest("Хата", "вул. 1", null, null), ownerId, requestedId);

        assertThat(r.id()).isEqualTo(requestedId);
    }

    @Test
    void create_withRequestedId_alreadyExistsAndOwned_isIdempotentAndSkipsLimit() {
        UUID requestedId = UUID.randomUUID();
        Project existing = Project.builder()
                .id(requestedId)
                .owner(User.builder().id(ownerId).build())
                .name("Вже є").address("A").status(ProjectStatus.DRAFT)
                .build();
        given(projectRepository.findById(requestedId)).willReturn(Optional.of(existing));

        ProjectResponse r = projectService.create(
                new ProjectRequest("Дубль", "вул. 2", null, null), ownerId, requestedId);

        assertThat(r.id()).isEqualTo(requestedId);
        assertThat(r.name()).isEqualTo("Вже є");
        // A replay must NOT insert again and must NOT re-reserve a lifetime slot.
        org.mockito.Mockito.verify(projectRepository, org.mockito.Mockito.never()).save(any(Project.class));
        org.mockito.Mockito.verify(limitService, org.mockito.Mockito.never())
                .reserveProjectSlot(any());
    }

    @Test
    void create_withRequestedId_belongsToAnotherUser_throwsAccessDenied() {
        UUID requestedId = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        Project existing = Project.builder()
                .id(requestedId)
                .owner(User.builder().id(stranger).build())
                .name("Чужий").address("A").status(ProjectStatus.DRAFT)
                .build();
        given(projectRepository.findById(requestedId)).willReturn(Optional.of(existing));

        assertThatThrownBy(() -> projectService.create(
                new ProjectRequest("Викрадач", "вул. 3", null, null), ownerId, requestedId))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void delete_alreadyGoneIsANoOp_notA404() {
        // Idempotent: the outbox replays a delete whose response was lost, and a 404 on replay
        // is classified as a permanent rejection — the master would be told their delete
        // "wasn't saved to the cloud" when it had been.
        UUID projectId = UUID.randomUUID();
        given(projectRepository.findById(projectId)).willReturn(Optional.empty());

        assertThatCode(() -> projectService.delete(projectId, ownerId)).doesNotThrowAnyException();

        org.mockito.Mockito.verify(projectRepository, org.mockito.Mockito.never()).delete(any(Project.class));
    }

    @Test
    void delete_alsoRemovesEveryStoredFileTheObjectHeld() {
        // The ROWS cascade with the FK, but the objects in storage do not — every project delete
        // leaked its files forever. FOUR tables hold them, not one: the gallery, the object's own
        // till receipts (V129), the receipts frozen into its acts (V110) — those three from review
        // B-26 — and the client's own message attachments (V76), which review B-48 found missing.
        // That last one is the worst to miss: MessageFileRetentionService finds files THROUGH their
        // rows, so a key orphaned here can never be cleaned by anything afterwards.
        UUID projectId = UUID.randomUUID();
        Project project = Project.builder()
                .id(projectId).owner(User.builder().id(ownerId).build())
                .name("Обʼєкт").address("вул. 1").status(ProjectStatus.DRAFT).build();
        given(projectRepository.findById(projectId)).willReturn(Optional.of(project));
        given(photoRepository.findByProjectIdOrderByCreatedAtDesc(projectId)).willReturn(List.of(
                com.majstr.backend.entity.ProjectPhoto.builder().storageKey("photos/a.jpg").build(),
                com.majstr.backend.entity.ProjectPhoto.builder().storageKey("photos/b.jpg").build()));
        given(projectReceiptRepository.findStorageKeysByProjectId(projectId))
                .willReturn(List.of("receipts/c.jpg"));
        given(workActReceiptRepository.findStorageKeysByProjectId(projectId))
                .willReturn(List.of("act-receipts/d.jpg"));
        given(messageFileRepository.findStorageKeysByProjectId(projectId))
                .willReturn(List.of("message-files/e.pdf"));

        projectService.delete(projectId, ownerId);

        // The shopping rows go FIRST. They hang off the list (CASCADE) and off `estimates` (SET
        // NULL) — sibling branches of one cascade, and Postgres does not define which fires first,
        // so the SET NULL can reach a row whose list is still there and fail
        // shopping_list_item_calculated_source_check, failing the whole delete.
        var order = org.mockito.Mockito.inOrder(shoppingListItemRepository, projectRepository);
        order.verify(shoppingListItemRepository).deleteByProjectId(projectId);
        order.verify(projectRepository).delete(project);
        // Handed to the cleanup, which deletes AFTER the commit (B-25) — never inline, where a
        // rollback would leave rows pointing at files already gone.
        org.mockito.Mockito.verify(cleanup).afterCommit(List.of(
                "photos/a.jpg", "photos/b.jpg", "receipts/c.jpg", "act-receipts/d.jpg",
                "message-files/e.pdf"));
    }
}
