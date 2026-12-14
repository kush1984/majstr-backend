package com.majstr.backend.dto;

import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ObjectStage;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ProjectResponse(
        UUID id,
        String name,
        String address,
        ProjectStatus status,
        /** The ONE status vocabulary the UI shows now (object-status-unification) — the card
         *  badge, the list filter chips, and the dashboard metrics all read this instead of
         *  {@code status} or the latest estimate's own status. See {@link ObjectStage#derive}. */
        ObjectStage stage,
        String description,
        UUID clientId,
        String clientFullName,
        // Card summary: the project's latest estimate (by createdAt). Both null
        // when the project has no estimate yet.
        BigDecimal latestEstimateTotal,
        EstimateStatus estimateStatus,
        // Unread client questions on this project — drives the card's 💬 indicator.
        long unreadQuestions,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt,
        boolean sample,
        /** The client's page shows «Зведення» after the positions (V202); false = at the top. */
        boolean portalSummaryAtBottom,
        /** A one-off paid object (V214): PRO's per-object limits and the logo on its PDFs. */
        boolean paid,
        /** The master's plan leaves this object read-only (iteration-read-only-objects,
         *  {@code ObjectWriteGuard}): open, share, print and record money, but no change. */
        boolean readOnly,
        /** Estimates ever made on this object (V39) — what the FREE per-object cap counts, deleted
         *  ones included (iteration-read-only-objects). */
        int estimatesCreated,
        /** What the client still owes (V238) — set only on an object «Очікує оплату»; null otherwise. */
        BigDecimal clientOwes,
        /** The card's «Роботи N % · Оплата N %» (object-card-progress) — set only on an object «В роботі»
         *  in the list, from the economy's own works axis; null otherwise. */
        WorkProgress progress
) {
    /** The economy's works axis in three figures: «За договором», «Виконано» (acts + closed by hand)
     *  and «Отримано» for the work. The PWA turns both shares into percent the way the economy does. */
    public record WorkProgress(BigDecimal contracted, BigDecimal done, BigDecimal paid) {}

    /** This response with the debt the card shows on an object waiting for its money. */
    public ProjectResponse withClientOwes(BigDecimal owes) {
        return new ProjectResponse(id, name, address, status, stage, description, clientId, clientFullName,
                latestEstimateTotal, estimateStatus, unreadQuestions, completedAt, createdAt, updatedAt, sample,
                portalSummaryAtBottom, paid, readOnly, estimatesCreated, owes, progress);
    }

    /** This response with the progress line the card shows on an object «В роботі». */
    public ProjectResponse withProgress(WorkProgress p) {
        return new ProjectResponse(id, name, address, status, stage, description, clientId, clientFullName,
                latestEstimateTotal, estimateStatus, unreadQuestions, completedAt, createdAt, updatedAt, sample,
                portalSummaryAtBottom, paid, readOnly, estimatesCreated, clientOwes, p);
    }

    /** Use when neither the latest-estimate summary nor the stage flags are loaded (e.g. a
     *  freshly created project, which by definition has no estimates yet). */
    public static ProjectResponse from(Project project) {
        return from(project, null, null, 0L, false, false, false);
    }

    public static ProjectResponse from(Project project, BigDecimal latestEstimateTotal,
                                       EstimateStatus estimateStatus, long unreadQuestions,
                                       boolean hasSigned, boolean hasSent, boolean readOnly) {
        Client client = project.getClient();
        ObjectStage stage = ObjectStage.derive(project.getStatus(), project.getCompletedAt(), hasSigned, hasSent);
        return new ProjectResponse(
                project.getId(),
                project.getName(),
                project.getAddress(),
                project.getStatus(),
                stage,
                project.getDescription(),
                client == null ? null : client.getId(),
                client == null ? null : client.getFullName(),
                latestEstimateTotal,
                estimateStatus,
                unreadQuestions,
                project.getCompletedAt(),
                project.getCreatedAt(),
                project.getUpdatedAt(),
                project.isSample(),
                project.isPortalSummaryAtBottom(),
                project.getPaidAt() != null,
                readOnly,
                project.getEstimatesCreated(),
                null,
                null);
    }
}
