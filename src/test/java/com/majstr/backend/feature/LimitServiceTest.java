package com.majstr.backend.feature;

import com.majstr.backend.config.BillingProperties;
import com.majstr.backend.dto.PlanLimitsResponse;
import com.majstr.backend.entity.PhotoSource;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.LimitExceededException;
import com.majstr.backend.exception.ObjectReadOnlyException;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.PaymentRepository;
import com.majstr.backend.repository.ProjectPhotoRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class LimitServiceTest {

    @Mock UserRepository userRepository;
    @Mock EstimateRepository estimateRepository;
    @Mock ProjectPhotoRepository projectPhotoRepository;
    @Mock ProjectRepository projectRepository;
    @Mock PaymentRepository paymentRepository;
    @Mock BillingProperties billingProperties;
    @Mock ObjectWriteGuard objectWriteGuard;
    @InjectMocks LimitService limitService;

    private final UUID userId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();

    @Test
    void reserveProjectSlot_freePlanRejectsThirdProject() {
        // The cap counts objects EVER created (lifetime), not the live row count — a FREE user who
        // already created 2 is refused a third even after deleting some.
        givenUserWithLifetime(Plan.FREE, 2);

        assertThatThrownBy(() -> limitService.reserveProjectSlot(userId))
                .isInstanceOfSatisfying(LimitExceededException.class, ex -> {
                    assertThat(ex.getMaxAllowed()).isEqualTo(2);
                    assertThat(ex.getCurrentPlan()).isEqualTo(Plan.FREE);
                    assertThat(ex.getLimit()).isEqualTo(Limit.MAX_PROJECTS);
                });
    }

    @Test
    void reserveProjectSlot_freePlanAllowsSecondProjectAndIncrementsLifetime() {
        User user = givenUserWithLifetime(Plan.FREE, 1);

        assertThatCode(() -> limitService.reserveProjectSlot(userId)).doesNotThrowAnyException();
        // The reservation is the increment — a delete never gives this slot back.
        assertThat(user.getLifetimeProjectCount()).isEqualTo(2);
    }

    @Test
    void reserveProjectSlot_proPlanIsUnlimited() {
        User user = givenUserWithLifetime(Plan.PRO, 50);

        assertThatCode(() -> limitService.reserveProjectSlot(userId)).doesNotThrowAnyException();
        assertThat(user.getLifetimeProjectCount()).isEqualTo(51); // still counted, just never capped
    }

    @Test
    void reserveProjectSlot_afterUpgradeToProPreviouslyBlockedUserCanCreate() {
        // Lifetime above the FREE cap; once PRO the limit disappears — plan looked up at check time.
        givenUserWithLifetime(Plan.PRO, 10);

        assertThatCode(() -> limitService.reserveProjectSlot(userId)).doesNotThrowAnyException();
    }

    // ---- a transferred object's slot (V230) --------------------------------

    @Test
    void takeFreeSlotIfAny_takesOneWhileTheFreeCapHasRoom_onAnyPlan() {
        User user = givenUserWithLifetime(Plan.PRO, 1);

        assertThat(limitService.takeFreeSlotIfAny(userId)).isTrue();
        assertThat(user.getLifetimeProjectCount()).isEqualTo(2);
    }

    @Test
    void takeFreeSlotIfAny_atTheCapNeitherRefusesNorSpendsACredit() {
        User user = givenUserWithLifetime(Plan.FREE, 2);
        user.setObjectCredits(1);

        assertThat(limitService.takeFreeSlotIfAny(userId)).isFalse();
        assertThat(user.getLifetimeProjectCount()).isEqualTo(2);
        assertThat(user.getObjectCredits()).isEqualTo(1);
    }

    // ---- per-project estimate limit (FREE) ---------------------------------

    @Test
    void requireCanAddEstimate_freeRejectsFourthEstimateOnProject() {
        givenUserOnPlan(Plan.FREE);
        given(estimateRepository.countByProjectId(projectId)).willReturn(3L);

        assertThatThrownBy(() -> limitService.requireCanAddEstimate(userId, projectId))
                .isInstanceOfSatisfying(LimitExceededException.class, ex -> {
                    assertThat(ex.getMaxAllowed()).isEqualTo(3);
                    assertThat(ex.getLimit()).isEqualTo(Limit.MAX_ESTIMATES_PER_PROJECT);
                    assertThat(ex.getCurrentPlan()).isEqualTo(Plan.FREE);
                });
    }

    @Test
    void requireCanAddEstimate_freeAllowsThirdEstimateOnProject() {
        givenUserOnPlan(Plan.FREE);
        given(estimateRepository.countByProjectId(projectId)).willReturn(2L);

        assertThatCode(() -> limitService.requireCanAddEstimate(userId, projectId))
                .doesNotThrowAnyException();
    }

    @Test
    void requireCanAddEstimate_proIsUnlimited_neverCounts() {
        givenUserOnPlan(Plan.PRO);
        // unlimited → early return before the count query

        assertThatCode(() -> limitService.requireCanAddEstimate(userId, projectId))
                .doesNotThrowAnyException();
    }

    @Test
    void requireCanAddEstimate_countsEstimatesEverMade_soADeleteFreesNoSlot() {
        // The delete-and-recreate door (iteration-read-only-objects): one live estimate left, but
        // three were made here — the fourth is refused.
        givenUserOnPlan(Plan.FREE);
        given(projectRepository.estimatesCreated(projectId)).willReturn(3);
        given(estimateRepository.countByProjectId(projectId)).willReturn(1L);

        assertThatThrownBy(() -> limitService.requireCanAddEstimate(userId, projectId))
                .isInstanceOf(LimitExceededException.class);
    }

    @Test
    void requireCanAddEstimate_aLiveCountAboveALaggingCounterStillCounts() {
        givenUserOnPlan(Plan.FREE);
        given(projectRepository.estimatesCreated(projectId)).willReturn(0);
        given(estimateRepository.countByProjectId(projectId)).willReturn(3L);

        assertThatThrownBy(() -> limitService.requireCanAddEstimate(userId, projectId))
                .isInstanceOf(LimitExceededException.class);
    }

    @Test
    void requireCanAddEstimate_refusesAReadOnlyObjectBeforeAnyCount() {
        willThrow(new ObjectReadOnlyException(projectId, 2)).given(objectWriteGuard).requireWritable(projectId);

        assertThatThrownBy(() -> limitService.requireCanAddEstimate(userId, projectId))
                .isInstanceOf(ObjectReadOnlyException.class);
        verifyNoInteractions(estimateRepository);
    }

    @Test
    void requireEstimateRoom_isTheCapAlone_forTheObjectATransferJustMade() {
        givenUserOnPlan(Plan.FREE);
        given(estimateRepository.countByProjectId(projectId)).willReturn(0L);

        assertThatCode(() -> limitService.requireEstimateRoom(userId, projectId)).doesNotThrowAnyException();
        verifyNoInteractions(objectWriteGuard);
    }

    // ---- per-object photo caps (separate progress / receipt budgets) -------

    @Test
    void requireCanAddPhoto_aProgressPhotoNeedsAWritableObject_aReceiptPhotoDoesNot() {
        willThrow(new ObjectReadOnlyException(projectId, 2)).given(objectWriteGuard).requireWritable(projectId);
        assertThatThrownBy(() -> limitService.requireCanAddPhoto(userId, projectId, PhotoSource.MANUAL))
                .isInstanceOf(ObjectReadOnlyException.class);

        // A receipt is the object's money, which stays recordable on a view-only object.
        givenUserOnPlan(Plan.FREE);
        given(projectPhotoRepository.countByProjectIdAndSource(projectId, PhotoSource.RECEIPT)).willReturn(0L);
        assertThatCode(() -> limitService.requireCanAddPhoto(userId, projectId, PhotoSource.RECEIPT))
                .doesNotThrowAnyException();
        verify(objectWriteGuard, times(1)).requireWritable(projectId); // the MANUAL call above, only
    }

    @Test
    void requireCanAddPhoto_freeRejectsSixthProgressPhoto() {
        givenUserOnPlan(Plan.FREE);
        given(projectPhotoRepository.countByProjectIdAndSource(projectId, PhotoSource.MANUAL)).willReturn(5L);

        assertThatThrownBy(() -> limitService.requireCanAddPhoto(userId, projectId, PhotoSource.MANUAL))
                .isInstanceOfSatisfying(LimitExceededException.class, ex -> {
                    assertThat(ex.getMaxAllowed()).isEqualTo(5);
                    assertThat(ex.getLimit()).isEqualTo(Limit.MAX_PHOTOS_PER_OBJECT);
                    assertThat(ex.getCurrentPlan()).isEqualTo(Plan.FREE);
                });
    }

    @Test
    void requireCanAddPhoto_receiptUsesItsOwnBudget() {
        givenUserOnPlan(Plan.PRO);
        // 49 receipts < 50 cap → allowed, and the progress-photo count is never consulted.
        given(projectPhotoRepository.countByProjectIdAndSource(projectId, PhotoSource.RECEIPT)).willReturn(49L);

        assertThatCode(() -> limitService.requireCanAddPhoto(userId, projectId, PhotoSource.RECEIPT))
                .doesNotThrowAnyException();
    }

    // ---- one-off paid object (V214) ----------------------------------------

    @Test
    void reserveProjectSlot_atCapSpendsABoughtObject() {
        User user = givenUserWithLifetime(Plan.FREE, 2);
        user.setObjectCredits(1);

        boolean paid = limitService.reserveProjectSlot(userId);

        assertThat(paid).isTrue();
        assertThat(user.getObjectCredits()).isZero();
        assertThat(user.getLifetimeProjectCount()).isEqualTo(3);
    }

    @Test
    void reserveProjectSlot_belowCapKeepsTheBoughtObject() {
        // The two free objects are free: a credit bought early waits for the cap.
        User user = givenUserWithLifetime(Plan.FREE, 1);
        user.setObjectCredits(1);

        assertThat(limitService.reserveProjectSlot(userId)).isFalse();
        assertThat(user.getObjectCredits()).isEqualTo(1);
    }

    @Test
    void reserveProjectSlot_proNeverSpendsABoughtObject() {
        User user = givenUserWithLifetime(Plan.PRO, 10);
        user.setObjectCredits(1);

        assertThat(limitService.reserveProjectSlot(userId)).isFalse();
        assertThat(user.getObjectCredits()).isEqualTo(1);
    }

    @Test
    void requireCanAddEstimate_paidObjectHasNoEstimateCap() {
        givenUserOnPlan(Plan.FREE);
        given(projectRepository.isPaid(projectId)).willReturn(true);

        // PRO's cap is unlimited: no count is even read.
        assertThatCode(() -> limitService.requireCanAddEstimate(userId, projectId)).doesNotThrowAnyException();
    }

    @Test
    void requireCanAddPhoto_paidObjectTakesProsCap() {
        givenUserOnPlan(Plan.FREE);
        given(projectRepository.isPaid(projectId)).willReturn(true);
        given(projectPhotoRepository.countByProjectIdAndSource(projectId, PhotoSource.MANUAL)).willReturn(50L);

        assertThatThrownBy(() -> limitService.requireCanAddPhoto(userId, projectId, PhotoSource.MANUAL))
                .isInstanceOfSatisfying(LimitExceededException.class,
                        ex -> assertThat(ex.getMaxAllowed()).isEqualTo(50));
    }

    @Test
    void limitsFor_reportsBoughtObjectsAndThePaidObjectCaps() {
        User user = User.builder().id(userId).plan(Plan.FREE).objectCredits(1).build();
        given(userRepository.findById(userId)).willReturn(Optional.of(user));
        given(billingProperties.objectPrice()).willReturn(new java.math.BigDecimal("149"));
        given(paymentRepository.countPaidObjectsSince(org.mockito.ArgumentMatchers.eq(userId),
                org.mockito.ArgumentMatchers.any())).willReturn(2L);

        PlanLimitsResponse limits = limitService.limitsFor(userId);

        assertThat(limits.objectCredits()).isEqualTo(1);
        assertThat(limits.objectPrice()).isEqualByComparingTo("149");
        assertThat(limits.objectsBoughtLastMonth()).isEqualTo(2);
        assertThat(limits.paidObject().maxEstimatesPerProject()).isNull();
        assertThat(limits.paidObject().maxPhotosPerObject()).isEqualTo(50);
    }

    @Test
    void limitsFor_reportsTheEstimatesHeMadeAcrossHisObjects() {
        givenUserOnPlanUnlocked(Plan.FREE);
        given(projectRepository.sumEstimatesCreated(userId)).willReturn(4L);

        // Read by the PWA's `first_estimate` event only (iteration-gtm-events).
        assertThat(limitService.limitsFor(userId).estimatesCreated()).isEqualTo(4);
    }

    // ---- limits-for-UI -----------------------------------------------------

    @Test
    void limitsFor_freeReturnsAllCaps() {
        givenUserOnPlanUnlocked(Plan.FREE);
        given(billingProperties.trialDays()).willReturn(21);

        PlanLimitsResponse limits = limitService.limitsFor(userId);

        assertThat(limits.plan()).isEqualTo(Plan.FREE);
        assertThat(limits.maxProjects()).isEqualTo(2);
        assertThat(limits.maxEstimatesPerProject()).isEqualTo(3);
        assertThat(limits.maxPhotosPerObject()).isEqualTo(5);
        // Same budget as progress photos: photographing a receipt calls no LLM, so there is no
        // cost reason to keep FREE at 0 — and 0 made the flows fail silently (master decision).
        assertThat(limits.maxReceiptPhotosPerObject()).isEqualTo(5);
        // The trial offer names the configured length, never a number typed in the PWA.
        assertThat(limits.trialDays()).isEqualTo(21);
    }

    @Test
    void limitsFor_proReturnsNullsForUnlimitedButRealPhotoCaps() {
        givenUserOnPlanUnlocked(Plan.PRO);

        PlanLimitsResponse limits = limitService.limitsFor(userId);

        assertThat(limits.maxProjects()).isNull();
        assertThat(limits.maxEstimatesPerProject()).isNull();
        // Photo caps are real numbers even on PRO (not unlimited).
        assertThat(limits.maxPhotosPerObject()).isEqualTo(50);
        assertThat(limits.maxReceiptPhotosPerObject()).isEqualTo(50);
    }

    /**
     * The require* checks load the user FOR UPDATE — the row lock is what makes
     * "count, then insert" atomic, so stubbing the plain finder here would let the guard
     * silently stop locking and every test still pass.
     */
    private void givenUserOnPlan(Plan plan) {
        User user = User.builder().id(userId).plan(plan).build();
        given(userRepository.findByIdForUpdate(userId)).willReturn(Optional.of(user));
    }

    /** A locked user with a preset lifetime object count — the basis of the project cap. */
    private User givenUserWithLifetime(Plan plan, int lifetime) {
        User user = User.builder().id(userId).plan(plan).lifetimeProjectCount(lifetime).build();
        given(userRepository.findByIdForUpdate(userId)).willReturn(Optional.of(user));
        return user;
    }

    /** limitsFor is a pure read — no lock, hence the plain finder. */
    private void givenUserOnPlanUnlocked(Plan plan) {
        User user = User.builder().id(userId).plan(plan).build();
        given(userRepository.findById(userId)).willReturn(Optional.of(user));
    }
}
