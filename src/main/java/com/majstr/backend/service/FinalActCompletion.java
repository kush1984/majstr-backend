package com.majstr.backend.service;

import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActKind;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * The object's status follows its підсумковий акт (iteration-final-act): the signature of a FINAL act
 * completes the object (or parks it in «Очікує оплату» while money is owed, V238), and turning that
 * act interim puts the object back to work. Both go through
 * {@link ProjectService#updateStatus}, the one status door (completedAt, shopping-list archive).
 *
 * <p>Called from both signature paths — the client's in the portal and the master's «підписано на
 * папері» — so neither can complete the object without the other.</p>
 */
@Component
@RequiredArgsConstructor
class FinalActCompletion {

    private final ProjectService projectService;

    /** After a signature: a FINAL act completes its object (unless it is already completed). */
    void onSigned(WorkAct act) {
        Project project = act.getProject();
        if (act.getKind() == WorkActKind.FINAL && project.getStatus() != ProjectStatus.COMPLETED
                && project.getStatus() != ProjectStatus.AWAITING_PAYMENT) {
            projectService.updateStatus(project.getId(), ProjectStatus.COMPLETED, project.getOwner().getId());
        }
    }

    /** After «Зробити проміжним»: the object the FINAL act completed is back in work. */
    void onReverted(WorkAct act) {
        Project project = act.getProject();
        if (project.getStatus() == ProjectStatus.COMPLETED || project.getStatus() == ProjectStatus.AWAITING_PAYMENT) {
            projectService.updateStatus(project.getId(), ProjectStatus.IN_PROGRESS, project.getOwner().getId());
        }
    }
}
