package com.majstr.backend.service;

import com.majstr.backend.config.JwtProperties;
import com.majstr.backend.dto.PublicEstimateView;
import com.majstr.backend.dto.PublicPortalView;
import com.majstr.backend.dto.QuestionRequest;
import com.majstr.backend.dto.QuestionResponse;
import com.majstr.backend.dto.SignRequest;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.ProjectMessage;
import com.majstr.backend.entity.EstimateShareLink;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ShareLinkKind;
import com.majstr.backend.entity.ProjectShareLink;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.DocumentChangedException;
import com.majstr.backend.exception.EstimateSignedException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.push.PushService;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.ProjectMessageRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.EstimateShareLinkRepository;
import com.majstr.backend.repository.PaymentReceiptRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.ProjectShareLinkRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class PublicEstimateServiceTest {

    @Mock private EstimateShareLinkRepository shareLinkRepository;
    @Mock private ProjectShareLinkRepository projectShareLinkRepository;
    @Mock private PaymentReceiptRepository paymentReceiptRepository;
    @Mock private EstimateRepository estimateRepository;
    @Mock private EstimateItemRepository itemRepository;
    @Mock private ProjectMessageRepository messageRepository;
    @Mock private EstimateService estimateService;
    @Mock private ProjectPhotoService projectPhotoService;
    @Mock private FeatureGuard featureGuard;
    @Mock private PushService pushService;
    @org.mockito.Mock com.majstr.backend.telegram.TelegramNotifier telegramNotifier;
    @Mock private WorkActItemRepository workActItemRepository;
    @Mock private SignedDocumentService signedDocuments;
    @Mock private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private PublicEstimateService publicService;

    private final String token = "valid-token-xyz-1234567890";

    @Mock MaterialRefundCalculator refundCalculator;
    @Mock private ProjectRepository projectRepository;
    private final PortalPreviewTokens previewTokens = new PortalPreviewTokens(
            new JwtProperties("preview-test-secret-of-at-least-32-bytes", 15, 30, 30, "majstr"));

    @BeforeEach
    void setUp() {
        // Real bundle (not a mock) so push texts come out as the contractor sees them.
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        publicService = new PublicEstimateService(shareLinkRepository, projectShareLinkRepository,
                paymentReceiptRepository, estimateRepository, itemRepository,
                messageRepository, estimateService, projectPhotoService, featureGuard,
                new MasterNotifier(pushService, telegramNotifier, new AfterCommit()),
                workActItemRepository, refundCalculator, messages, signedDocuments,
                transactionManager, previewTokens, projectRepository, org.mockito.Mockito.mock(ClientViews.class));
    }

    @Test
    void preview_rendersTheSameViewAsTheLink_forAPassTheServerIssued() {
        Estimate estimate = sampleEstimate();
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.of(estimate));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()))
                .willReturn(List.of(workItem(estimate), materialItem(estimate)));

        PublicEstimateView view = publicService.viewPreview(previewTokens.issue(estimate.getId()));

        assertThat(view.project().name()).isEqualTo("Квартира на Хрещатику");
        assertThat(view.total()).isEqualByComparingTo("6810.00");
        // A preview reads; it never touches a share link.
        verifyNoInteractions(shareLinkRepository, projectShareLinkRepository, pushService);
    }

    @Test
    void preview_aForgedOrUnknownPass_isTheSameNeutral404() {
        Estimate estimate = sampleEstimate();
        String pass = previewTokens.issue(estimate.getId());
        String forged = pass.substring(0, pass.length() - 2) + (pass.endsWith("A") ? "BB" : "AA");

        assertThatThrownBy(() -> publicService.viewPreview(forged)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> publicService.viewPreview("nonsense")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> publicService.viewPreview(null)).isInstanceOf(ResourceNotFoundException.class);
        // The estimate is gone since the pass was issued.
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.empty());
        assertThatThrownBy(() -> publicService.viewPreview(pass)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void preview_neverOpensAnAddendum() {
        Estimate estimate = sampleEstimate();
        estimate.setKind(EstimateKind.ADDENDUM);
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.of(estimate));

        assertThatThrownBy(() -> publicService.viewPreview(previewTokens.issue(estimate.getId())))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void view_returnsSanitizedSnapshotForValidToken() {
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()))
                .willReturn(List.of(workItem(estimate), materialItem(estimate)));

        PublicEstimateView view = publicService.view(token);

        // Public payload — verify no internal IDs surface
        assertThat(view.contractor().companyName()).isEqualTo("Іван-Електрик ФОП");
        assertThat(view.contractor().phone()).isEqualTo("+380501112233");
        // No email field exists at all on the public view — type-level guarantee
        assertThat(view.project().name()).isEqualTo("Квартира на Хрещатику");
        assertThat(view.items()).hasSize(2);
        assertThat(view.worksSubtotal()).isEqualByComparingTo("4590.00");
        assertThat(view.materialsSubtotal()).isEqualByComparingTo("2220.00");
        assertThat(view.total()).isEqualByComparingTo("6810.00");
        // The client page groups by this, so losing it from the public view would silently flatten
        // the portal back into one long list while every test still passed.
        assertThat(view.items().getFirst().category()).isEqualTo("Штукатурка стін");
        assertThat(view.items().getFirst().sortOrder()).isZero();
    }

    @Test
    void view_exposesPercentBaseKindOnlyForPercentLines_forTheClientPageToBackTheAdjustmentOut() {
        // The page needs to tell a TOTAL-kind percent line (already baked into its type's
        // subtotal — back it out to show a pre-adjustment "base" figure) from an ordinary line
        // (nothing to back out). A non-percent line must not carry a stray percentBaseKind.
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId())).willReturn(List.of(
                workItem(estimate),
                totalPercentItem(estimate, "-15.00", "-688.50")));

        PublicEstimateView view = publicService.view(token);

        var ordinary = view.items().stream().filter(i -> i.unit() != Unit.PERCENT).findFirst().orElseThrow();
        var percent = view.items().stream().filter(i -> i.unit() == Unit.PERCENT).findFirst().orElseThrow();
        assertThat(ordinary.percentBaseKind()).isNull();
        assertThat(percent.percentBaseKind()).isEqualTo(PercentBaseKind.TOTAL);
        assertThat(percent.baseOriginLabel()).isNull(); // not a frozen/consolidated line
    }

    @Test
    void view_namesAPercentWhenExactlyOneLiveTotalLineExplainsIt() {
        // Mirrors TypeBreakdown's own rule (EstimateEditorPage.tsx): a % is shown only when a single
        // live TOTAL-kind line accounts for the whole markup/discount figure.
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId())).willReturn(List.of(
                workItem(estimate),
                totalPercentItem(estimate, "12.00", "550.80"),
                totalPercentItem(estimate, "-5.00", "-229.50")));

        PublicEstimateView view = publicService.view(token);

        assertThat(view.markupAmount()).isEqualByComparingTo("550.80");
        assertThat(view.markupPercent()).isEqualByComparingTo("12.00");
        assertThat(view.discountAmount()).isEqualByComparingTo("-229.50");
        assertThat(view.discountPercent()).isEqualByComparingTo("5.00");
    }

    @Test
    void view_fallsBackToSumOnlyWhenSeveralLinesShareTheSameDirection() {
        // Two markup lines: no single % explains the total, so the % must not be fabricated.
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId())).willReturn(List.of(
                workItem(estimate),
                totalPercentItem(estimate, "10.00", "459.00"),
                totalPercentItem(estimate, "2.00", "91.80")));

        PublicEstimateView view = publicService.view(token);

        assertThat(view.markupAmount()).isEqualByComparingTo("550.80");
        assertThat(view.markupPercent()).isNull();
    }

    @Test
    void view_fallsBackToSumOnlyWhenAFrozenLineSharesTheDirection() {
        // A frozen (carried-over) percent line has no "live" quantity worth showing as a %, so its
        // presence in a bucket blocks naming a single percent for that bucket, same as several lines.
        Estimate estimate = sampleEstimate();
        EstimateItem frozenMarkup = totalPercentItem(estimate, "8.00", "367.20");
        frozenMarkup.setBaseOriginLabel("10% від робіт · кошторис «Економ»");
        frozenMarkup.setPercentBaseKind(null);
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId())).willReturn(List.of(
                workItem(estimate),
                totalPercentItem(estimate, "12.00", "550.80"),
                frozenMarkup));

        PublicEstimateView view = publicService.view(token);

        assertThat(view.markupAmount()).isEqualByComparingTo("918.00");
        assertThat(view.markupPercent()).isNull();
    }

    @Test
    void view_throws404OnUnknownToken() {
        given(shareLinkRepository.findByToken("nope")).willReturn(Optional.empty());

        assertThatThrownBy(() -> publicService.view("nope"))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Share link not found");
    }

    @Test
    void view_throws404OnRevokedToken() {
        Estimate estimate = sampleEstimate();
        EstimateShareLink revoked = usableLink(estimate);
        revoked.setRevoked(true);
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(revoked));

        // Same 404 — does not reveal that token existed at all
        assertThatThrownBy(() -> publicService.view(token))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Share link not found");
    }

    @Test
    void view_throws404OnExpiredToken() {
        Estimate estimate = sampleEstimate();
        EstimateShareLink expired = usableLink(estimate);
        expired.setExpiresAt(Instant.now().minusSeconds(3600));
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(expired));

        assertThatThrownBy(() -> publicService.view(token))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void sign_setsSignedStatusAndStampsClientFields() {
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()))
                .willReturn(List.of(workItem(estimate)));

        SignRequest req = new SignRequest("Олена Іваненко", "+380671234567", 0L);

        PublicEstimateView view = publicService.sign(token, req, "203.0.113.42");

        assertThat(estimate.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        assertThat(estimate.getSignedAt()).isNotNull();
        assertThat(estimate.getSignerName()).isEqualTo("Олена Іваненко");
        assertThat(estimate.getSignerPhone()).isEqualTo("+380671234567");
        assertThat(estimate.getSignerIp()).isEqualTo("203.0.113.42");
        // Signing activates the project so it counts in "active projects".
        assertThat(estimate.getProject().getStatus()).isEqualTo(ProjectStatus.IN_PROGRESS);
        // Economy counting is default-on (not sign-triggered) and stays on through sign.
        assertThat(estimate.isCountInEconomy()).isTrue();
        assertThat(view.signature()).isNotNull();
        assertThat(view.signature().signerName()).isEqualTo("Олена Іваненко");
        // Contractor is pushed a real-time signing notification.
        // Both open the estimate itself (iteration-master-contact).
        verify(pushService).sendToUser(
                eq(estimate.getProject().getOwner()),
                contains("підписав(ла) кошторис"),
                eq("Квартира на Хрещатику"),
                eq("/estimates/" + estimate.getId()));
        // The bot says what happened and where — never who signed or for how much.
        verify(telegramNotifier).send(eq(estimate.getProject().getOwner().getId()),
                org.mockito.ArgumentMatchers.argThat(text -> text.startsWith("✍️ Клієнт підписав кошторис")
                        && text.contains("Квартира на Хрещатику") && !text.contains("Олена") && !text.contains("₴")),
                eq("/estimates/" + estimate.getId()));
    }

    /** A Telegram that throws (a full pool, an outage) costs the master the message, never the signature. */
    @Test
    void sign_aFailingTelegram_neverFailsTheSignature() {
        org.mockito.BDDMockito.willThrow(new IllegalStateException("telegram down"))
                .given(telegramNotifier).send(any(), any(), any());
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()))
                .willReturn(List.of(workItem(estimate)));

        PublicEstimateView view = publicService.sign(token,
                new SignRequest("Олена Іваненко", "+380671234567", 0L), "203.0.113.42");

        assertThat(estimate.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        assertThat(view.signature()).isNotNull();
    }

    /** The phone is optional (2026-10-15): the name signs, a blank phone is stored as no phone. */
    @Test
    void sign_withoutAPhoneSignsAndStoresNone() {
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()))
                .willReturn(List.of(workItem(estimate)));

        publicService.sign(token, new SignRequest("Олена Іваненко", "  ", 0L), "203.0.113.42");

        assertThat(estimate.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        assertThat(estimate.getSignerName()).isEqualTo("Олена Іваненко");
        assertThat(estimate.getSignerPhone()).isNull();
    }

    @Test
    void sign_rejectsAlreadySignedEstimateWith409Semantics() {
        Estimate estimate = sampleEstimate();
        estimate.setStatus(EstimateStatus.SIGNED);
        estimate.setSignedAt(Instant.now());
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));

        assertThatThrownBy(() -> publicService.sign(
                token, new SignRequest("Друга Особа", "+380670000000", 0L), "203.0.113.43"))
                .isInstanceOf(EstimateSignedException.class);
        // The original signature is untouched.
        assertThat(estimate.getSignerName()).isNull();
    }

    @Test
    void portalSign_withStaleVersion_409() {
        // B-61, the estimate half: an unsigned estimate is fully editable, so a price the client
        // read can be retyped while he reads it. The signature names the version he saw; anything
        // else is a signature on figures nobody showed him.
        Estimate estimate = sampleEstimate();
        estimate.setVersion(2);
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));

        assertThatThrownBy(() -> publicService.sign(
                token, new SignRequest("Олена", "+380671234567", 1L), "203.0.113.42"))
                .isInstanceOf(DocumentChangedException.class)
                .extracting(e -> ((DocumentChangedException) e).getCode())
                .isEqualTo("ESTIMATE_CHANGED");
        assertThat(estimate.getStatus()).isEqualTo(EstimateStatus.DRAFT);
        assertThat(estimate.getSignerName()).isNull();
    }

    @Test
    void sign_doesNotOverrideAlreadyCompletedProject() {
        Estimate estimate = sampleEstimate();
        estimate.getProject().setStatus(ProjectStatus.COMPLETED);
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()))
                .willReturn(List.of());

        publicService.sign(token, new SignRequest("Олена", "+380671234567", 0L), "203.0.113.42");

        assertThat(estimate.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        assertThat(estimate.getProject().getStatus()).isEqualTo(ProjectStatus.COMPLETED);
    }

    @Test
    void sign_ofADuplicate_stopsCountingTheSupersededParent_butKeepsItsSignature() {
        // Acts iteration: A was signed first, the master duplicated it with a discount → B, and now
        // the client signs B too. A must NOT be reopened — its signature is a historical fact and
        // (once acts reference it) reopening could pull it out from under an act already sent. The
        // only correction is that the object's economy stops counting the same deal twice:
        // countInEconomy → false, and A is stamped with which duplicate superseded it.
        Estimate parent = sampleEstimate();
        parent.setStatus(EstimateStatus.SIGNED);
        parent.setSignedAt(Instant.now());
        parent.setSignerName("Олена Іваненко");
        parent.setCountInEconomy(true);
        Estimate duplicate = Estimate.builder()
                .id(UUID.randomUUID())
                .project(parent.getProject())
                .status(EstimateStatus.DRAFT)
                .duplicatedFromId(parent.getId())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(duplicate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(duplicate.getId()))
                .willReturn(List.of(workItem(duplicate)));
        given(estimateRepository.findById(parent.getId())).willReturn(Optional.of(parent));

        publicService.sign(token, new SignRequest("Марія Петренко", "+380671234567", 0L), "203.0.113.42");

        assertThat(duplicate.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        // The parent keeps its signature and status — nothing rewritten.
        verify(estimateService, never()).applyReopen(any(), any());
        assertThat(parent.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        assertThat(parent.getSignedAt()).isNotNull();
        assertThat(parent.getSignerName()).isEqualTo("Олена Іваненко");
        // …but it stops counting in the economy, and records which duplicate replaced it.
        assertThat(parent.isCountInEconomy()).isFalse();
        assertThat(parent.getSupersededByEstimateId()).isEqualTo(duplicate.getId());
    }

    @Test
    void sign_ofADuplicateWhoseParentIsAlreadyClosedByActs_is409_andChangesNothing() {
        // B-64. The supersede above is only safe while the parent is paper: uncounting an estimate
        // that acts have already closed work against takes 20 000 of ACCEPTED work out of «За
        // договором» while the acts go on counting it, and the copy's positions are new ids with
        // done = 0, so the same wall can be acted a second time. Nothing here can decide what the
        // two documents mean together, so the client is told to call the master instead of being
        // handed a signature that quietly breaks the object's money.
        Estimate parent = sampleEstimate();
        parent.setStatus(EstimateStatus.SIGNED);
        parent.setSignedAt(Instant.now());
        parent.setCountInEconomy(true);
        Estimate duplicate = Estimate.builder()
                .id(UUID.randomUUID())
                .project(parent.getProject())
                .status(EstimateStatus.DRAFT)
                .duplicatedFromId(parent.getId())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(duplicate)));
        given(estimateRepository.findById(parent.getId())).willReturn(Optional.of(parent));
        given(workActItemRepository.existsLiveActLineForEstimate(parent.getId())).willReturn(true);

        assertThatThrownBy(() -> publicService.sign(token,
                new SignRequest("Марія Петренко", "+380671234567", 0L), "203.0.113.42"))
                .isInstanceOf(WorkActConflictException.class)
                .extracting(e -> ((WorkActConflictException) e).getCode())
                .isEqualTo("ESTIMATE_HAS_SIGNED_ACTS");

        assertThat(duplicate.getStatus()).isEqualTo(EstimateStatus.DRAFT);
        assertThat(parent.isCountInEconomy()).isTrue();
        assertThat(parent.getSupersededByEstimateId()).isNull();
    }

    @Test
    void sign_ofADuplicateWhoseParentIsStillDraft_leavesTheParentAlone() {
        // The auto-reopen only fires when the parent was ITSELF a live signed deal — an ordinary
        // "duplicate a draft, sign the copy" flow (the everyday markup/бригадир case) must not
        // touch the still-DRAFT parent at all.
        Estimate parent = sampleEstimate(); // DRAFT by default
        Estimate duplicate = Estimate.builder()
                .id(UUID.randomUUID())
                .project(parent.getProject())
                .status(EstimateStatus.DRAFT)
                .duplicatedFromId(parent.getId())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(duplicate)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(duplicate.getId()))
                .willReturn(List.of(workItem(duplicate)));
        given(estimateRepository.findById(parent.getId())).willReturn(Optional.of(parent));

        publicService.sign(token, new SignRequest("Олена Іваненко", "+380671234567", 0L), "203.0.113.42");

        verify(estimateService, never()).applyReopen(any(), any());
        assertThat(parent.getSupersededByEstimateId()).isNull();
        assertThat(parent.isCountInEconomy()).isTrue(); // untouched — nothing to correct
    }

    @Test
    void askQuestion_persistsAndReturnsSummary() {
        Estimate estimate = sampleEstimate();
        given(shareLinkRepository.findByToken(token)).willReturn(Optional.of(usableLink(estimate)));
        given(messageRepository.save(any(ProjectMessage.class))).willAnswer(inv -> {
            ProjectMessage q = inv.getArgument(0);
            q.setId(UUID.randomUUID());
            q.setCreatedAt(Instant.now());
            return q;
        });

        QuestionResponse resp = publicService.askQuestion(
                token,
                new QuestionRequest("Олена", "+380671234567", "Чи можна перенести початок на тиждень?"),
                "203.0.113.42");

        assertThat(resp.id()).isNotNull();
        assertThat(resp.createdAt()).isNotNull();
        // Contractor is pushed a real-time question notification.
        verify(pushService).sendToUser(
                eq(estimate.getProject().getOwner()),
                eq("Нове питання від клієнта"),
                contains("перенести"),
                contains("/projects/"));
    }

    // ---- project portal (?p=) --------------------------------------------

    @Test
    void viewPortal_rendersOneSectionPerVisibleEstimate() {
        Estimate first = sampleEstimate();
        first.setName("Економ");
        Estimate second = Estimate.builder()
                .id(UUID.randomUUID())
                .project(first.getProject())
                .name("Преміум")
                .status(EstimateStatus.SENT)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(usablePortalLink(first.getProject())));
        given(estimateRepository.findByProjectIdAndPortalVisibleTrueOrderByCreatedAtAsc(first.getProject().getId()))
                .willReturn(List.of(first, second));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(first.getId()))
                .willReturn(List.of(workItem(first)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(second.getId()))
                .willReturn(List.of(materialItem(second)));

        PublicPortalView view = publicService.viewPortal(token);

        assertThat(view.mode()).isEqualTo(PublicPortalView.Mode.SIGNATURE);
        assertThat(view.estimates()).hasSize(2);
        assertThat(view.estimates().get(0).name()).isEqualTo("Економ");
        assertThat(view.estimates().get(0).total()).isEqualByComparingTo("4590.00");
        assertThat(view.estimates().get(1).name()).isEqualTo("Преміум");
        assertThat(view.estimates().get(1).total()).isEqualByComparingTo("2220.00");
        assertThat(view.contractor().companyName()).isEqualTo("Іван-Електрик ФОП");
        assertThat(view.payments()).isNull(); // SIGNATURE never has a payments card
    }

    /**
     * B-74. A markup copy used to be named «… +20%» by default, and the portal prints that name:
     * the client divides by 1,2 and has the crew's prices off his own estimate. New copies are
     * named differently, but the ones already created are out there, so the rate is stripped on the
     * way out. Nothing else about the name is touched.
     */
    @Test
    void viewPortal_neverPrintsTheMarkupRateInAnEstimateName() {
        Estimate copy = sampleEstimate();
        copy.setName("Санвузол +20%");
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(usablePortalLink(copy.getProject())));
        given(estimateRepository.findByProjectIdAndPortalVisibleTrueOrderByCreatedAtAsc(copy.getProject().getId()))
                .willReturn(List.of(copy));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(copy.getId()))
                .willReturn(List.of(workItem(copy)));

        PublicPortalView view = publicService.viewPortal(token);

        assertThat(view.estimates().get(0).name()).isEqualTo("Санвузол");
    }

    @Test
    void viewPortal_stillRendersASignedEstimate_soTheJustSignedConfirmationBannerCanShow() {
        // Regression guard: viewPortal must NOT filter by status. signPortal returns this exact
        // view immediately after signing (see signPortal_signsAVisibleEstimateOfTheTokensProject)
        // — the client needs to see their own estimate re-render with the «✓ Підписано» banner,
        // not vanish. Cleanup of a genuinely STALE portalVisible flag (signed a while ago,
        // unrelated to this request) belongs to ProjectPortalService.state's masking instead,
        // which is what the share-sheet's ticked-set — and so every future re-publish — reads.
        Estimate signed = sampleEstimate();
        signed.setStatus(EstimateStatus.SIGNED);
        signed.setPortalVisible(true);
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(usablePortalLink(signed.getProject())));
        given(estimateRepository.findByProjectIdAndPortalVisibleTrueOrderByCreatedAtAsc(signed.getProject().getId()))
                .willReturn(List.of(signed));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(signed.getId()))
                .willReturn(List.of(workItem(signed)));

        PublicPortalView view = publicService.viewPortal(token);

        assertThat(view.estimates()).hasSize(1);
    }

    @Test
    void viewPortal_neverBuildsAPaymentsCard_evenIfTheLinkTogglesPaymentsVisible() {
        // payments_visible is an ECONOMY-only concept now — a stale/legacy true value on a
        // PORTAL link must never leak a payments card into the signing portal.
        Estimate shared = sampleEstimate();
        ProjectShareLink link = ProjectShareLink.builder()
                .id(UUID.randomUUID()).project(shared.getProject()).token(token)
                .createdAt(Instant.now()).revoked(false).paymentsVisible(true).build();
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(link));
        given(estimateRepository.findByProjectIdAndPortalVisibleTrueOrderByCreatedAtAsc(shared.getProject().getId()))
                .willReturn(List.of(shared));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(shared.getId()))
                .willReturn(List.of(workItem(shared)));

        PublicPortalView view = publicService.viewPortal(token);

        assertThat(view.payments()).isNull();
        verify(paymentReceiptRepository, never()).findByProjectIdOrderByReceivedAtAscCreatedAtAsc(any());
    }

    @Test
    void viewEconomyPortal_rendersOnlySignedActs_withSignatureModeAndPaymentsCardHidden() {
        Estimate act = economyEstimate();
        act.setName("Підписаний акт");
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.ECONOMY))
                .willReturn(Optional.of(usableEconomyLink(act.getProject())));
        given(estimateRepository.findByProjectIdOrderByCreatedAtDesc(act.getProject().getId()))
                .willReturn(List.of(act));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(act.getId()))
                .willReturn(List.of(workItem(act)));

        PublicPortalView view = publicService.viewEconomyPortal(token);

        assertThat(view.mode()).isEqualTo(PublicPortalView.Mode.ECONOMY);
        assertThat(view.estimates()).hasSize(1);
        assertThat(view.estimates().get(0).name()).isEqualTo("Підписаний акт");
        assertThat(view.payments()).isNull(); // toggle off by default
    }

    @Test
    void viewEconomyPortal_neverShowsAnUnsignedEstimate() {
        // The ECONOMY portal is the settled deal: a draft or a reopened sheet is not on it.
        Estimate reopened = economyEstimate();
        reopened.setStatus(EstimateStatus.DRAFT);
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.ECONOMY))
                .willReturn(Optional.of(usableEconomyLink(reopened.getProject())));
        given(estimateRepository.findByProjectIdOrderByCreatedAtDesc(reopened.getProject().getId()))
                .willReturn(List.of(reopened));

        PublicPortalView view = publicService.viewEconomyPortal(token);

        assertThat(view.estimates()).isEmpty();
    }

    @Test
    void viewEconomyPortal_paymentsVisible_cardSumsTheWholeDeal_andNothingSuperseded() {
        // B-103, owner decision 2026-10-09: no picker. Every SIGNED and counted estimate is on the
        // page and in «За договором» — a sheet signed on paper and never ticked used to leave the
        // client reading «Залишок 0» while he still owed for it. A superseded parent stays SIGNED
        // but uncounted, and stays OFF: one job is never shown twice.
        Estimate shared = economyEstimate();
        shared.setName("Економ");
        Estimate onPaper = economyEstimate();
        onPaper.setProject(shared.getProject());
        onPaper.setName("Підписаний на папері");
        Estimate superseded = economyEstimate();
        superseded.setProject(shared.getProject());
        superseded.setCountInEconomy(false);
        ProjectShareLink link = ProjectShareLink.builder()
                .id(UUID.randomUUID()).project(shared.getProject()).token(token)
                .createdAt(Instant.now()).revoked(false).paymentsVisible(true).build();
        com.majstr.backend.entity.ProjectPayment stage = com.majstr.backend.entity.ProjectPayment.builder()
                .id(UUID.randomUUID()).project(shared.getProject()).purpose("Аванс").build();
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.ECONOMY))
                .willReturn(Optional.of(link));
        given(estimateRepository.findByProjectIdOrderByCreatedAtDesc(shared.getProject().getId()))
                .willReturn(List.of(superseded, onPaper, shared));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(shared.getId()))
                .willReturn(List.of(workItem(shared)));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(onPaper.getId()))
                .willReturn(List.of(workItem(onPaper)));
        noRefunds(shared.getProject().getId());
        given(paymentReceiptRepository.findByProjectIdOrderByReceivedAtAscCreatedAtAsc(shared.getProject().getId()))
                .willReturn(List.of(com.majstr.backend.entity.PaymentReceipt.builder()
                        .id(UUID.randomUUID()).project(shared.getProject()).planPayment(stage)
                        .amount(new BigDecimal("1000.00")).receivedAt(java.time.LocalDate.now())
                        .build()));

        PublicPortalView view = publicService.viewEconomyPortal(token);

        assertThat(view.payments()).isNotNull();
        assertThat(view.estimates()).extracting(PublicPortalView.Section::name)
                .containsExactlyInAnyOrder("Економ", "Підписаний на папері");
        assertThat(view.payments().contractedTotal()).isEqualByComparingTo("9180.00"); // both, never the superseded one
        assertThat(view.payments().received()).isEqualByComparingTo("1000.00");
        assertThat(view.payments().remaining()).isEqualByComparingTo("8180.00");
        // The stage itself is not shown — only the money that landed, named after the stage.
        assertThat(view.payments().receipts()).singleElement().satisfies(r -> {
            assertThat(r.label()).isEqualTo(stage.getPurpose());
            assertThat(r.amount()).isEqualByComparingTo("1000.00");
        });
    }

    @Test
    void viewEconomyPortal_aReceiptWithoutAStage_appearsAsItsOwnLineItem() {
        // Regression: `received` already includes unplanned receipts (no matching plan stage),
        // but without their own row the client sees a total the itemized rows don't add up to.
        Estimate shared = economyEstimate();
        shared.setName("Економ");
        ProjectShareLink link = ProjectShareLink.builder()
                .id(UUID.randomUUID()).project(shared.getProject()).token(token)
                .createdAt(Instant.now()).revoked(false).paymentsVisible(true).build();
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.ECONOMY))
                .willReturn(Optional.of(link));
        given(estimateRepository.findByProjectIdOrderByCreatedAtDesc(shared.getProject().getId()))
                .willReturn(List.of(shared));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(shared.getId()))
                .willReturn(List.of(workItem(shared)));
        noRefunds(shared.getProject().getId());
        given(paymentReceiptRepository.findByProjectIdOrderByReceivedAtAscCreatedAtAsc(shared.getProject().getId()))
                .willReturn(List.of(com.majstr.backend.entity.PaymentReceipt.builder()
                        .id(UUID.randomUUID()).project(shared.getProject())
                        .amount(new BigDecimal("2700.00")).receivedAt(java.time.LocalDate.now())
                        .label("Частково за матеріали").build()));

        PublicPortalView view = publicService.viewEconomyPortal(token);

        assertThat(view.payments().receipts()).hasSize(1);
        assertThat(view.payments().receipts().get(0).label()).isEqualTo("Частково за матеріали");
        assertThat(view.payments().receipts().get(0).amount()).isEqualByComparingTo("2700.00");
    }

    @Test
    void viewEconomyPortal_aRefundedReceiptDoesNotPayForWork() {
        // B-65 on the CLIENT's screen. He handed back 2 000 ₴ for material the master had bought,
        // and the portal counted it against the contract — so the card said «залишилось 1 590»
        // for work worth 3 590. The client is the one person who cannot check this figure.
        Estimate shared = economyEstimate();
        ProjectShareLink link = ProjectShareLink.builder()
                .id(UUID.randomUUID()).project(shared.getProject()).token(token)
                .createdAt(Instant.now()).revoked(false).paymentsVisible(true).build();
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.ECONOMY))
                .willReturn(Optional.of(link));
        given(estimateRepository.findByProjectIdOrderByCreatedAtDesc(shared.getProject().getId()))
                .willReturn(List.of(shared));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(shared.getId()))
                .willReturn(List.of(workItem(shared)));
        given(paymentReceiptRepository.findByProjectIdOrderByReceivedAtAscCreatedAtAsc(shared.getProject().getId()))
                .willReturn(List.of(com.majstr.backend.entity.PaymentReceipt.builder()
                        .id(UUID.randomUUID()).project(shared.getProject())
                        .amount(new BigDecimal("2000.00")).receivedAt(java.time.LocalDate.now())
                        .label("Повернення за матеріал").build()));
        given(refundCalculator.forObject(shared.getProject().getId())).willReturn(
                MaterialRefundSplit.of(new BigDecimal("2000.00"), new BigDecimal("2000.00")));

        PublicPortalView view = publicService.viewEconomyPortal(token);

        // «Прийшло» still says what really arrived — the client wrote that transfer himself.
        assertThat(view.payments().received()).isEqualByComparingTo("2000.00");
        assertThat(view.payments().materialRefundApplied()).isEqualByComparingTo("2000.00");
        assertThat(view.payments().remaining()).isEqualByComparingTo("4590.00"); // the whole contract
    }

    @Test
    void askEconomyQuestion_rejectsAnEstimateNoLongerInTheDeal() {
        Estimate estimate = economyEstimate();
        estimate.setCountInEconomy(false); // superseded: SIGNED forever, never on the economy page
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.ECONOMY))
                .willReturn(Optional.of(usableEconomyLink(estimate.getProject())));
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.of(estimate));

        assertThatThrownBy(() -> publicService.askEconomyQuestion(
                token, estimate.getId(), new QuestionRequest("Олена", null, "Питання"), "203.0.113.42"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void askEconomyQuestion_persistsAQuestionAboutAVisibleSignedAct() {
        Estimate estimate = economyEstimate();
        estimate.setName("Економ");
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.ECONOMY))
                .willReturn(Optional.of(usableEconomyLink(estimate.getProject())));
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.of(estimate));
        given(messageRepository.save(any(ProjectMessage.class))).willAnswer(inv -> {
            ProjectMessage q = inv.getArgument(0);
            q.setId(UUID.randomUUID());
            q.setCreatedAt(Instant.now());
            return q;
        });

        publicService.askEconomyQuestion(token, estimate.getId(),
                new QuestionRequest("Олена", null, "Скільки триватиме?"), "203.0.113.42");

        verify(pushService).sendToUser(
                eq(estimate.getProject().getOwner()),
                eq("Нове питання від клієнта"),
                eq("«Економ»: Скільки триватиме?"),
                contains("/projects/"));
    }

    @Test
    void signPortal_rejectsEstimateHiddenFromThePortal() {
        Estimate estimate = sampleEstimate();
        estimate.setPortalVisible(false);
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(usablePortalLink(estimate.getProject())));
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.of(estimate));

        assertThatThrownBy(() -> publicService.signPortal(
                token, estimate.getId(), new SignRequest("Олена", "+380671234567", 0L), "203.0.113.42"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(estimate.getStatus()).isEqualTo(EstimateStatus.DRAFT);
    }

    @Test
    void signPortal_rejectsEstimateOfAnotherProject() {
        Estimate foreign = sampleEstimate(); // belongs to a different project than the token's
        foreign.setPortalVisible(true);
        Project tokenProject = sampleEstimate().getProject();
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(usablePortalLink(tokenProject)));
        given(estimateRepository.findById(foreign.getId())).willReturn(Optional.of(foreign));

        assertThatThrownBy(() -> publicService.signPortal(
                token, foreign.getId(), new SignRequest("Олена", "+380671234567", 0L), "203.0.113.42"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void signPortal_signsAVisibleEstimateOfTheTokensProject() {
        Estimate estimate = sampleEstimate();
        estimate.setPortalVisible(true);
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(usablePortalLink(estimate.getProject())));
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.of(estimate));
        given(estimateRepository.findByProjectIdAndPortalVisibleTrueOrderByCreatedAtAsc(estimate.getProject().getId()))
                .willReturn(List.of(estimate));
        given(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()))
                .willReturn(List.of(workItem(estimate)));

        PublicPortalView view = publicService.signPortal(
                token, estimate.getId(), new SignRequest("Олена Іваненко", "+380671234567", 0L), "203.0.113.42");

        assertThat(estimate.getStatus()).isEqualTo(EstimateStatus.SIGNED);
        assertThat(view.estimates().get(0).signature().signerName()).isEqualTo("Олена Іваненко");
    }

    @Test
    void askPortalQuestion_prefixesThePushWithTheEstimateName() {
        Estimate estimate = sampleEstimate();
        estimate.setName("Економ");
        estimate.setPortalVisible(true);
        given(projectShareLinkRepository.findByTokenAndKind(token, ShareLinkKind.PORTAL))
                .willReturn(Optional.of(usablePortalLink(estimate.getProject())));
        given(estimateRepository.findById(estimate.getId())).willReturn(Optional.of(estimate));
        given(messageRepository.save(any(ProjectMessage.class))).willAnswer(inv -> {
            ProjectMessage q = inv.getArgument(0);
            q.setId(UUID.randomUUID());
            q.setCreatedAt(Instant.now());
            return q;
        });

        publicService.askPortalQuestion(token, estimate.getId(),
                new QuestionRequest("Олена", null, "Скільки триватиме?"), "203.0.113.42");

        verify(pushService).sendToUser(
                eq(estimate.getProject().getOwner()),
                eq("Нове питання від клієнта"),
                eq("«Економ»: Скільки триватиме?"),
                contains("/projects/"));
    }

    // ---- fixtures ---------------------------------------------------------

    private ProjectShareLink usablePortalLink(Project project) {
        return ProjectShareLink.builder()
                .id(UUID.randomUUID())
                .project(project)
                .token(token)
                .createdAt(Instant.now())
                .revoked(false)
                .build();
    }

    private ProjectShareLink usableEconomyLink(Project project) {
        return ProjectShareLink.builder()
                .id(UUID.randomUUID())
                .project(project)
                .token(token)
                .kind(ShareLinkKind.ECONOMY)
                .createdAt(Instant.now())
                .revoked(false)
                .build();
    }

    /** A SIGNED, counted estimate — the only shape the ECONOMY portal ever shows. */
    private Estimate economyEstimate() {
        Estimate estimate = sampleEstimate();
        estimate.setStatus(EstimateStatus.SIGNED);
        return estimate;
    }

    private EstimateShareLink usableLink(Estimate estimate) {
        return EstimateShareLink.builder()
                .id(UUID.randomUUID())
                .estimate(estimate)
                .token(token)
                .createdAt(Instant.now())
                .revoked(false)
                .build();
    }

    private Estimate sampleEstimate() {
        User contractor = User.builder()
                .id(UUID.randomUUID())
                .email("ivan@example.com")
                .companyName("Іван-Електрик ФОП")
                .fullName("Іван Майстренко")
                .phone("+380501112233")
                .trades(Set.of(Trade.ELECTRICAL))
                .passwordHash("x")
                .build();
        Client client = Client.builder()
                .id(UUID.randomUUID())
                .fullName("Олена Іваненко")
                .phone("+380671234567")
                .build();
        Project project = Project.builder()
                .id(UUID.randomUUID())
                .owner(contractor)
                .client(client)
                .name("Квартира на Хрещатику")
                .address("вул. Хрещатик 1, Київ")
                .status(ProjectStatus.ESTIMATING)
                .build();
        return Estimate.builder()
                .id(UUID.randomUUID())
                .project(project)
                .status(EstimateStatus.DRAFT)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private void noRefunds(UUID objectId) {
        given(refundCalculator.forObject(objectId))
                .willReturn(MaterialRefundSplit.of(BigDecimal.ZERO, BigDecimal.ZERO));
    }

    private EstimateItem workItem(Estimate estimate) {
        return EstimateItem.builder()
                .id(UUID.randomUUID())
                .estimate(estimate)
                .type(ItemType.WORK)
                .name("Штукатурка")
                .category("Штукатурка стін")
                .unit(Unit.M2)
                .quantity(new BigDecimal("25.500"))
                .unitPrice(new BigDecimal("180.00"))
                // The stored amount (V88): the portal reads it and computes nothing, because a read
                // must never rewrite what a client has already signed.
                .lineTotal(new BigDecimal("4590.00"))
                .sortOrder(0)
                .build();
    }

    /** A live (non-frozen) TOTAL-kind percent line — {@code quantity} is the % itself,
     *  {@code lineTotal} the amount it works out to (sign carries the markup/discount direction). */
    private EstimateItem totalPercentItem(Estimate estimate, String quantity, String lineTotal) {
        return EstimateItem.builder()
                .id(UUID.randomUUID())
                .estimate(estimate)
                .type(ItemType.WORK)
                .name("Націнка")
                .unit(Unit.PERCENT)
                .percentBaseKind(PercentBaseKind.TOTAL)
                .quantity(new BigDecimal(quantity))
                .lineTotal(new BigDecimal(lineTotal))
                .sortOrder(2)
                .build();
    }

    private EstimateItem materialItem(Estimate estimate) {
        return EstimateItem.builder()
                .id(UUID.randomUUID())
                .estimate(estimate)
                .type(ItemType.MATERIAL)
                .name("Гіпс")
                .unit(Unit.KG)
                .quantity(new BigDecimal("120.000"))
                .unitPrice(new BigDecimal("18.50"))
                .lineTotal(new BigDecimal("2220.00"))
                .sortOrder(1)
                .build();
    }
}
