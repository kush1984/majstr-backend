package com.majstr.backend.service;

import com.majstr.backend.dto.ObjectEconomyActsResponse;
import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.dto.ProjectResponse;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ObjectStage;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectPhoto;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.ObjectUnlockException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.feature.Limit;
import com.majstr.backend.feature.LimitService;
import com.majstr.backend.feature.ObjectWriteGuard;
import com.majstr.backend.feature.PlanConfig;
import com.majstr.backend.repository.PhotoMarkupRepository;
import com.majstr.backend.repository.SignedDocumentRepository;
import com.majstr.backend.repository.ProjectMessageRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectPhotoRepository;
import com.majstr.backend.repository.ProjectMessageFileRepository;
import com.majstr.backend.repository.ProjectReceiptRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.ShoppingListItemRepository;
import com.majstr.backend.repository.ShoppingListRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.WorkActReceiptRepository;
import com.majstr.backend.repository.WorkActRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectService {

    private final ProjectRepository projectRepository;
    private final EstimateRepository estimateRepository;
    private final ProjectMessageRepository messageRepository;
    private final UserRepository userRepository;
    private final ClientService clientService;
    private final LimitService limitService;
    private final ObjectWriteGuard objectWriteGuard;
    private final ProjectPhotoRepository photoRepository;
    private final ProjectReceiptRepository projectReceiptRepository;
    private final ProjectMessageFileRepository messageFileRepository;
    private final WorkActReceiptRepository workActReceiptRepository;
    private final WorkActRepository workActRepository;
    private final ClientDebtCalculator debtCalculator;
    private final WorksAxis worksAxis;
    private final ProjectDeleteGuard deleteGuard;
    private final StorageCleanup cleanup;
    private final SignedDocumentRepository signedDocumentRepository;
    private final PhotoMarkupRepository photoMarkupRepository;
    private final ShoppingListRepository shoppingListRepository;
    /** Bulk queries only, like {@link ShoppingListRepository#updateArchivedAt}: this service must
     *  not depend on {@code ShoppingListService}, which depends on it back. */
    private final ShoppingListItemRepository shoppingListItemRepository;

    @Transactional
    public ProjectResponse create(ProjectRequest req, UUID ownerId) {
        return create(req, ownerId, null);
    }

    /**
     * Create a project, optionally with a CLIENT-PROVIDED id (offline authoring). The id makes the
     * create idempotent: a replayed offline create returns the existing project (never a duplicate,
     * and never a second hit on the FREE limit); a foreign id is rejected. The idempotency check
     * runs BEFORE the limit check so a replay of an already-counted project can't spuriously fail.
     */
    @Transactional
    public ProjectResponse create(ProjectRequest req, UUID ownerId, UUID requestedId) {
        if (requestedId != null) {
            var existing = projectRepository.findById(requestedId);
            if (existing.isPresent()) {
                Project p = existing.get();
                if (!p.getOwner().getId().equals(ownerId)) {
                    throw new AccessDeniedException("Project does not belong to the current user");
                }
                return ProjectResponse.from(p); // idempotent replay
            }
        }
        boolean paid = limitService.reserveProjectSlot(ownerId);
        User owner = userRepository.getReferenceById(ownerId);
        Client client = req.clientId() == null ? null : clientService.loadOwned(req.clientId(), ownerId);
        Project project = Project.builder()
                .id(requestedId)
                .owner(owner)
                .client(client)
                .name(req.name().trim())
                .address(normalize(req.address()))
                .description(normalize(req.description()))
                .status(ProjectStatus.DRAFT)
                .paidAt(paid ? Instant.now() : null)
                .countsInCap(!paid)
                .build();
        // A brand-new project has no estimate yet, so the card summary is null.
        return ProjectResponse.from(projectRepository.save(project));
    }

    /**
     * An object «Перенести в Majstr» creates (V201): the master's EXISTING job moving in. It takes a FREE
     * slot while one is free (V230, owner 2026-11-30: «перші 2 будь-якого походження»), so a newcomer's
     * first moved-in jobs stay workable on FREE; past that it is made outside the cap — never refused, no
     * credit spent — and {@code TransferService} bounds how many there may be.
     */
    @Transactional
    public Project createTransferred(String name, String address, UUID clientId, UUID ownerId) {
        boolean slot = limitService.takeFreeSlotIfAny(ownerId);
        User owner = userRepository.getReferenceById(ownerId);
        Client client = clientId == null ? null : clientService.loadOwned(clientId, ownerId);
        return projectRepository.save(Project.builder()
                .owner(owner)
                .client(client)
                .name(name.trim())
                .address(normalize(address))
                .status(ProjectStatus.DRAFT)
                .transferredAt(java.time.Instant.now())
                .countsInCap(slot)
                .build());
    }

    /** {@code stage} filters on the DERIVED {@link ObjectStage}, not the raw {@link ProjectStatus}
     *  column (object-status-unification) — fetches the owner's whole list and filters in memory
     *  after computing each project's stage, rather than translating the priority chain into SQL.
     *  Simple, and cheap enough at a solo master's object count (same trade-off the admin
     *  {@code MetricsService} already accepts at larger scale — see open-questions.md). */
    @Transactional(readOnly = true)
    public List<ProjectResponse> listForOwner(UUID ownerId, ObjectStage stage) {
        List<Project> projects = projectRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId);
        if (projects.isEmpty()) {
            return List.of();
        }
        // One aggregate query each for the latest-estimate summary, the unread question count,
        // and the SIGNED/SENT stage flags across the whole list — no N+1.
        List<UUID> projectIds = projects.stream().map(Project::getId).toList();
        Map<UUID, EstimateSummary> summaries = loadLatestEstimateSummaries(projectIds);
        Map<UUID, Long> unread = loadUnreadCounts(projectIds);
        Map<UUID, StageFlags> flags = loadStageFlags(projectIds);
        Predicate<Project> writable = objectWriteGuard.writableIn(projects.get(0).getOwner());
        List<ProjectResponse> all = projects.stream()
                .map(p -> withProgress(withDebt(p, toResponse(p, summaries.get(p.getId()),
                        unread.getOrDefault(p.getId(), 0L), flags.get(p.getId()), !writable.test(p)))))
                .toList();
        return stage == null ? all : all.stream().filter(r -> r.stage() == stage).toList();
    }

    @Transactional(readOnly = true)
    public ProjectResponse get(UUID id, UUID ownerId) {
        return withSummary(loadOwned(id, ownerId));
    }

    @Transactional
    public ProjectResponse update(UUID id, ProjectRequest req, UUID ownerId) {
        Project project = loadOwned(id, ownerId);
        objectWriteGuard.requireWritable(project);
        project.setName(req.name().trim());
        // Blank clears it (V192): an address typed by mistake can be taken back on edit.
        project.setAddress(normalize(req.address()));
        project.setDescription(normalize(req.description()));
        project.setClient(req.clientId() == null ? null : clientService.loadOwned(req.clientId(), ownerId));
        // Editing a project never touches status, so completedAt is preserved.
        return withSummary(project);
    }

    @Transactional
    public ProjectResponse updateStatus(UUID id, ProjectStatus status, UUID ownerId) {
        Project project = loadOwned(id, ownerId);
        // Completing with money still owed parks the object in «Очікує оплату» (V238); the payment that
        // clears the debt completes it (settleIfPaid). The answer carries the new status and the sum.
        if (status == ProjectStatus.COMPLETED && debtCalculator.owes(id).signum() > 0) {
            status = ProjectStatus.AWAITING_PAYMENT;
        }
        applyFinalActRevert(project, status);
        applyCompletedAt(project, status);
        project.setStatus(status);
        applyShoppingListArchive(project, status);
        return withSummary(project);
    }

    /**
     * Deletes an object and everything under it. <b>Idempotent</b> — an object that is already
     * gone is a no-op, not a 404, so a replayed offline delete (one whose response was lost)
     * does not come back to the master as "not saved to cloud". Ownership is still enforced
     * whenever the row exists.
     */
    @Transactional
    public void delete(UUID id, UUID ownerId) {
        Project project = projectRepository.findById(id).orElse(null);
        if (project == null) {
            return;
        }
        if (!project.getOwner().getId().equals(ownerId)) {
            throw new AccessDeniedException("Project does not belong to the current user");
        }
        // …and an object holding a signature or money is not deletable at all (B-70): every other
        // door refuses this one row at a time, and this cascade walked past all of them at once.
        // The training sample (V197) is the exception: no figure ever read its signature or money,
        // so taking them with it rewrites nothing the master has seen.
        if (!project.isSample()) {
            deleteGuard.requireNoSignedMoney(id);
        }
        List<String> blobKeys = blobKeysOf(id);

        // The shopping rows go first. They hang off the list (CASCADE) and off `estimates` (SET
        // NULL) — two SIBLING branches of this one cascade, and Postgres does not define which
        // fires first, so the SET NULL can reach a row whose list is still there and fail
        // shopping_list_item_calculated_source_check. The object is going anyway.
        shoppingListItemRepository.deleteByProjectId(id);

        projectRepository.delete(project);
        // Estimates and items are cascaded by the FK ON DELETE CASCADE.

        // Fail-soft and AFTER the commit (B-25): a storage hiccup must not roll back a delete the
        // master already confirmed — a leftover object is recoverable, a half-deleted project is
        // not — and files must not go while the rows that point at them might still come back.
        cleanup.afterCommit(blobKeys);
    }

    /**
     * Every stored file this object's rows point at — collected BEFORE a delete, since the cascade
     * takes the only pointer to them. Shared with the admin's whole-account delete.
     */
    public List<String> blobKeysOf(UUID id) {
        // The photo ROWS cascade with the FK, but the stored objects behind them do not:
        // every project delete used to leak all its files on R2/local storage forever. That
        // is cost creep, and — since receipt photos are financial personal data — a deletion
        // that quietly keeps the data. Collect the keys BEFORE the rows disappear.
        // Three tables hold files, not one (B-26): the gallery, the object's own till receipts
        // (V129) and the receipts frozen into this object's acts (V110). The last two are the ones
        // that matter most — a photographed receipt is financial personal data, and it used to
        // survive the object it belonged to.
        // FOUR tables, not three (review B-48): the client's own message attachments were the one
        // B-26 missed, and the worst to miss — `MessageFileRetentionService` finds files THROUGH
        // their rows, so a key orphaned here could never be cleaned by anything afterwards.
        return Stream.of(
                        photoRepository.findByProjectIdOrderByCreatedAtDesc(id).stream()
                                .map(ProjectPhoto::getStorageKey),
                        projectReceiptRepository.findStorageKeysByProjectId(id).stream(),
                        workActReceiptRepository.findStorageKeysByProjectId(id).stream(),
                        messageFileRepository.findStorageKeysByProjectId(id).stream(),
                        // A signature's stored PDF and logo copy (B-76): an object holding a live
                        // signature is never deleted, but a REOPENED estimate keeps its snapshots.
                        signedDocumentRepository.findStorageKeysByProjectId(id).stream(),
                        // A photo's markup composite (V233) — its row cascades with the photo.
                        photoMarkupRepository.findCompositeKeysByProjectId(id).stream())
                .flatMap(s -> s)
                .filter(k -> k != null && !k.isBlank())
                .toList();
    }

    /** Load a project or throw — existence (404) + ownership (403). Public so
     *  services in sub-packages (e.g. measurements) can reuse the same owner guard. */
    public Project loadOwned(UUID id, UUID ownerId) {
        Project project = projectRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + id));
        if (!project.getOwner().getId().equals(ownerId)) {
            throw new AccessDeniedException("Project does not belong to the current user");
        }
        return project;
    }

    /** {@link #loadOwned} for a change to the object's content: the object must also be one the
     *  master's plan still lets him change ({@link ObjectWriteGuard}, iteration-read-only-objects). */
    public Project loadWritable(UUID id, UUID ownerId) {
        Project project = loadOwned(id, ownerId);
        objectWriteGuard.requireWritable(project);
        return project;
    }

    /**
     * The object checkout may carry «pay for THIS object» only for one of his objects the payment changes
     * something for — checked before he pays, so 149 ₴ is never spent on nothing. A view-only object
     * becomes writable (iteration-read-only-objects); a writable one on FREE loses its per-object caps, the
     * estimate cap first (iteration-warm-masters, C: «Тільки цей обʼєкт» at the estimate limit).
     */
    @Transactional(readOnly = true)
    public void requireUnlockable(UUID id, UUID ownerId) {
        requireUnpaidCapped(loadOwned(id, ownerId));
    }

    /**
     * Spend one bought object credit (V214) on an EXISTING object: it becomes a paid object for good —
     * writable on FREE, PRO's per-object caps, the logo. The user row is locked first, the same lock
     * {@code LimitService.reserveProjectSlot} spends a credit under, so one credit is never spent twice.
     * An object the payment would change nothing for is refused rather than charged.
     */
    @Transactional
    public ProjectResponse unlock(UUID id, UUID ownerId) {
        User owner = userRepository.findByIdForUpdate(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + ownerId));
        Project project = loadOwned(id, ownerId);
        requireUnpaidCapped(project);
        if (owner.getObjectCredits() <= 0) {
            throw new ObjectUnlockException("error.object.unlock.no-credit", "NO_OBJECT_CREDIT");
        }
        owner.setObjectCredits(owner.getObjectCredits() - 1);
        project.setPaidAt(Instant.now());
        return withSummary(project);
    }

    /** Already paid, the training sample, or a plan with no per-object caps: 149 ₴ would buy nothing. */
    private void requireUnpaidCapped(Project project) {
        boolean capped = PlanConfig.limit(project.getOwner().getPlan(), Limit.MAX_ESTIMATES_PER_PROJECT) >= 0;
        if (project.getPaidAt() != null || project.isSample() || !capped) {
            throw new ObjectUnlockException("error.object.unlock.not-locked", "OBJECT_NOT_LOCKED");
        }
    }

    /** Stamp completedAt when entering COMPLETED (only if unset), clear it when leaving. */
    /**
     * A finished or cancelled object archives its shopping list; reopening it brings the list back.
     * The list is never deleted — the project rule is to limit what gets CREATED, never to take
     * away access to what already exists. Archiving only removes the home-screen card; the content
     * stays reachable from the object.
     *
     * <p>The repository is used directly rather than {@code ShoppingListService} because that
     * service depends on this one for ownership, and a bean cycle for one bulk update is not worth
     * it. This is the single object-status hook — nothing else may set {@code archived_at}.</p>
     */
    private void applyShoppingListArchive(Project project, ProjectStatus newStatus) {
        boolean terminal = newStatus == ProjectStatus.COMPLETED || newStatus == ProjectStatus.CANCELLED
                || newStatus == ProjectStatus.AWAITING_PAYMENT;
        shoppingListRepository.updateArchivedAt(project.getId(), terminal ? Instant.now() : null);
    }

    /**
     * An object taken back to work out of «Завершено» stops being closed by its підсумковий акт
     * (iteration-final-act, owner 2026-12-09): forgotten work or an extra job needs new acts, and a
     * SIGNED FINAL act refuses every one. The act becomes interim exactly as «Зробити проміжним» does
     * it — the signed snapshot, doc_hash and stamped PDF stay what the client signed. The PWA says so
     * in the confirmation before the tap.
     */
    private void applyFinalActRevert(Project project, ProjectStatus newStatus) {
        boolean closed = project.getStatus() == ProjectStatus.COMPLETED
                || project.getStatus() == ProjectStatus.AWAITING_PAYMENT;
        if (!closed || newStatus == ProjectStatus.COMPLETED || newStatus == ProjectStatus.AWAITING_PAYMENT) {
            return;
        }
        Instant now = Instant.now();
        for (WorkAct act : workActRepository.findByProjectIdAndKindAndStatus(
                project.getId(), WorkActKind.FINAL, WorkActStatus.SIGNED)) {
            act.setKind(WorkActKind.INTERIM);
            act.setFinalRevertedAt(now);
        }
    }

    /**
     * After a payment is recorded, edited or deleted: an object waiting for its money completes as soon
     * as nothing is owed (V238) — an overpayment included; a completed one whose payment was taken back waits
     * again (deep review C1). Owner-checked by the caller.
     */
    @Transactional
    public void settleIfPaid(UUID projectId) {
        projectRepository.findById(projectId).ifPresent(project -> {
            if (project.getStatus() == ProjectStatus.AWAITING_PAYMENT && debtCalculator.owes(projectId).signum() <= 0) {
                applyCompletedAt(project, ProjectStatus.COMPLETED);
                project.setStatus(ProjectStatus.COMPLETED);
            } else if (project.getStatus() == ProjectStatus.COMPLETED && debtCalculator.owes(projectId).signum() > 0) {
                // A payment taken back — deleted or made smaller (deep review C1): the debt is open again, so the
                // object waits for it again instead of staying «Завершено» with money owed.
                applyCompletedAt(project, ProjectStatus.AWAITING_PAYMENT);
                project.setStatus(ProjectStatus.AWAITING_PAYMENT);
            }
        });
    }

    private static void applyCompletedAt(Project project, ProjectStatus newStatus) {
        if (newStatus == ProjectStatus.COMPLETED) {
            if (project.getCompletedAt() == null) {
                project.setCompletedAt(Instant.now());
            }
        } else {
            project.setCompletedAt(null);
        }
    }

    private ProjectResponse withSummary(Project project) {
        EstimateSummary summary = loadLatestEstimateSummaries(List.of(project.getId())).get(project.getId());
        long unread = messageRepository.countByProjectIdAndReadFalse(project.getId());
        StageFlags flags = loadStageFlags(List.of(project.getId())).get(project.getId());
        return withDebt(project, toResponse(project, summary, unread, flags, !objectWriteGuard.isWritable(project)));
    }

    /** The debt, read only for an object «Очікує оплату» (V238) — a handful per master, not every card. */
    private ProjectResponse withDebt(Project project, ProjectResponse response) {
        return project.getStatus() == ProjectStatus.AWAITING_PAYMENT
                ? response.withClientOwes(debtCalculator.owes(project.getId()))
                : response;
    }

    /**
     * The card's progress line (object-card-progress), read only for an object «В роботі» — the
     * economy's own works axis ({@link WorksAxis}), so the card and the economy never disagree. An
     * object whose signed estimates are all left out of the economy has no contract to measure: none.
     */
    private ProjectResponse withProgress(ProjectResponse response) {
        if (response.stage() != ObjectStage.IN_PROGRESS) {
            return response;
        }
        ObjectEconomyActsResponse axis = worksAxis.of(response.id());
        if (axis.contracted().signum() <= 0) {
            return response;
        }
        BigDecimal manual = axis.acceptedManually() == null ? BigDecimal.ZERO : axis.acceptedManually();
        return response.withProgress(new ProjectResponse.WorkProgress(
                axis.contracted(), axis.acceptedByActs().add(manual), axis.received()));
    }

    private static ProjectResponse toResponse(Project project, EstimateSummary summary, long unreadQuestions,
                                              StageFlags flags, boolean readOnly) {
        boolean hasSigned = flags != null && flags.hasSigned();
        boolean hasSent = flags != null && flags.hasSent();
        return summary == null
                ? ProjectResponse.from(project, null, null, unreadQuestions, hasSigned, hasSent, readOnly)
                : ProjectResponse.from(project, summary.total(), summary.status(), unreadQuestions, hasSigned, hasSent,
                        readOnly);
    }

    private Map<UUID, Long> loadUnreadCounts(Collection<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Long> result = new HashMap<>();
        for (Object[] row : messageRepository.countUnreadByProjectIds(projectIds)) {
            result.put((UUID) row[0], (Long) row[1]);
        }
        return result;
    }

    private Map<UUID, EstimateSummary> loadLatestEstimateSummaries(Collection<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, EstimateSummary> result = new HashMap<>();
        for (Object[] row : estimateRepository.findLatestEstimateSummaries(projectIds)) {
            UUID projectId = (UUID) row[0];
            EstimateStatus status = EstimateStatus.valueOf((String) row[1]);
            BigDecimal total = toBigDecimal(row[2]).setScale(2, RoundingMode.HALF_UP);
            result.put(projectId, new EstimateSummary(total, status));
        }
        return result;
    }

    /** Native SUM can come back as BigDecimal (Postgres numeric); stay robust to other numerics. */
    private static BigDecimal toBigDecimal(Object value) {
        return value instanceof BigDecimal bd ? bd : new BigDecimal(value.toString());
    }

    private Map<UUID, StageFlags> loadStageFlags(Collection<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, StageFlags> result = new HashMap<>();
        for (Object[] row : projectRepository.findStageFlags(projectIds)) {
            UUID projectId = (UUID) row[0];
            boolean hasSigned = Boolean.TRUE.equals(row[1]);
            boolean hasSent = Boolean.TRUE.equals(row[2]);
            result.put(projectId, new StageFlags(hasSigned, hasSent));
        }
        return result;
    }

    private record EstimateSummary(BigDecimal total, EstimateStatus status) {}

    /** The two facts {@link ObjectStage#derive} needs beyond the {@code Project} row itself. A
     *  project absent from {@link #loadStageFlags}' result (no estimates at all) has neither. */
    private record StageFlags(boolean hasSigned, boolean hasSent) {}

    private static String normalize(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
