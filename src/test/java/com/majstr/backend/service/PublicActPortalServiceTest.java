package com.majstr.backend.service;

import com.majstr.backend.dto.PublicActView;
import com.majstr.backend.dto.SignRequest;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectShareLink;
import com.majstr.backend.entity.ShareLinkKind;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActItem;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.DocumentChangedException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActSignedException;
import com.majstr.backend.exception.WorkActValidationException;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectMessageRepository;
import com.majstr.backend.repository.ProjectShareLinkRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import com.majstr.backend.repository.WorkActReceiptRepository;
import com.majstr.backend.repository.WorkActRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class PublicActPortalServiceTest {

    @Mock ActPhotos actPhotos;
    @Mock ProjectShareLinkRepository linkRepository;
    @Mock WorkActRepository actRepository;
    @Mock WorkActItemRepository itemRepository;
    @Mock WorkActReceiptRepository receiptRepository;
    @Mock EstimateRepository estimateRepository;
    @Mock ProjectMessageRepository messageRepository;
    @Mock org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Mock ActCumulativeCalculator cumulativeCalculator;
    @Mock ActAddendumCreator addendumCreator;
    @Mock ActReceiptReconciler receiptReconciler;
    @Mock ActSignedCopyService signedCopy;
    @Mock FinalActCompletion finalCompletion;
    @Mock WorkActReceiptService receiptService;
    @Mock MasterNotifier masterNotifier;
    @Mock org.springframework.context.MessageSource messages;
    @Mock ActReceiptCompleteness receiptCompleteness;
    @Mock ActLineBinder lineBinder;
    @Mock ActReceiptDuplicateGuard receiptDuplicateGuard;
    @Mock SignedDocumentService signedDocuments;
    /** Real, not a mock: the sign path registers its push through it, and «the master is told only
     *  after the commit» (review B-81) is worth asserting rather than stubbing away. With no
     *  transaction in progress it runs the action at once, which is what this unit test wants. */
    @Spy AfterCommit afterCommit = new AfterCommit();
    @InjectMocks PublicActPortalService service;

    private static final String TOKEN = "tok-123";

    private WorkAct act(WorkActStatus status) {
        User owner = User.builder().id(UUID.randomUUID()).companyName("ФОП Іван").fullName("Іван").build();
        Client client = Client.builder().id(UUID.randomUUID()).fullName("Олена").build();
        Project project = Project.builder().id(UUID.randomUUID()).owner(owner).client(client)
                .name("Квартира").address("вул. Тестова 1").build();
        return WorkAct.builder().id(UUID.randomUUID()).userId(owner.getId()).project(project)
                .number("7").kind(WorkActKind.INTERIM).status(status)
                .issuedAt(LocalDate.now()).periodFrom(LocalDate.now()).periodTo(LocalDate.now())
                .build();
    }

    private WorkActItem item(WorkAct a) {
        return WorkActItem.builder().workAct(a).type(ItemType.WORK).name("Шпаклювання")
                .unit(Unit.M2).unitPrice(new BigDecimal("145.00")).quantity(new BigDecimal("10.000"))
                .lineTotal(new BigDecimal("1450.00")).cumulativeBefore(BigDecimal.ZERO).sortOrder(0).build();
    }

    private com.majstr.backend.entity.WorkActReceipt receipt(WorkAct a, String label, String amount,
                                                             boolean withPhoto) {
        return com.majstr.backend.entity.WorkActReceipt.builder()
                .id(UUID.randomUUID()).workAct(a).label(label).amount(new BigDecimal(amount))
                .storageKey(withPhoto ? "act-receipts/x.jpg" : null).sortOrder(0).build();
    }

    private void stubLink(WorkAct a) {
        ProjectShareLink link = ProjectShareLink.builder()
                .token(TOKEN).kind(ShareLinkKind.ACT).workAct(a).revoked(false).build();
        given(linkRepository.findByTokenAndKind(TOKEN, ShareLinkKind.ACT)).willReturn(Optional.of(link));
    }

    /** The read paths resolve the act with a plain lookup. */
    private void stubToken(WorkAct a) {
        stubLink(a);
        given(actRepository.findById(a.getId())).willReturn(Optional.of(a));
    }

    /** Signing takes the row FOR UPDATE instead (B-60) — a different query, so a different stub. */
    private void stubSignToken(WorkAct a) {
        stubLink(a);
        given(actRepository.findByIdForUpdate(a.getId())).willReturn(Optional.of(a));
    }

    @Test
    void view_draftAct_is404_evenWithAValidToken() {
        WorkAct a = act(WorkActStatus.DRAFT);
        stubToken(a);

        assertThatThrownBy(() -> service.view(TOKEN)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void view_sentAct_returnsTheDocument() {
        WorkAct a = act(WorkActStatus.SENT);
        stubToken(a);
        given(itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(a.getId())).willReturn(List.of(item(a)));

        PublicActView view = service.view(TOKEN);

        assertThat(view.number()).isEqualTo("7");
        assertThat(view.status()).isEqualTo("SENT");
        assertThat(view.total()).isEqualByComparingTo("1450.00");
        assertThat(view.items()).singleElement()
                .satisfies(i -> assertThat(i.unit()).isEqualTo("м²")); // pre-formatted label
    }

    @Test
    void view_withReceipts_listsThemAndBillsThemOnTopOfTheWorks() {
        // The master's ask: «чек1 — сума, чек2 — сума, разом», visible to the client. The receipts
        // are money the client owes, so they are inside `payable`, not a decorative appendix.
        WorkAct a = act(WorkActStatus.SENT);
        stubToken(a);
        given(itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(a.getId())).willReturn(List.of(item(a)));
        given(receiptRepository.findByWorkActIdNewestFirst(a.getId()))
                .willReturn(List.of(receipt(a, "Епіцентр", "2400.00", true),
                        receipt(a, "Нова Пошта", "600.00", false)));

        PublicActView view = service.view(TOKEN);

        assertThat(view.receipts()).hasSize(2);
        assertThat(view.receipts().getFirst().label()).isEqualTo("Епіцентр");
        assertThat(view.receipts().getFirst().hasPhoto()).isTrue();
        assertThat(view.receipts().getLast().hasPhoto()).isFalse();
        assertThat(view.receiptsTotal()).isEqualByComparingTo("3000.00");
        assertThat(view.total()).isEqualByComparingTo("1450.00");     // works only
        assertThat(view.payable()).isEqualByComparingTo("4450.00");   // works + receipts
    }

    @Test
    void view_receiptWithAPartialReturn_billsTheNet_butStillShowsWhatThePaperSays() {
        // The client can open the photo, so the portal must show 2 000 AND the 500 that went back —
        // billing 1 500 with no explanation would read as the master shortchanging his own receipt.
        WorkAct a = act(WorkActStatus.SENT);
        stubToken(a);
        given(itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(a.getId())).willReturn(List.of(item(a)));
        var r = receipt(a, "Цвяхи", "2000.00", true);
        r.setReturnedAmount(new BigDecimal("500.00"));
        given(receiptRepository.findByWorkActIdNewestFirst(a.getId())).willReturn(List.of(r));

        PublicActView view = service.view(TOKEN);

        assertThat(view.receipts()).singleElement().satisfies(v -> {
            assertThat(v.amount()).isEqualByComparingTo("2000.00");
            assertThat(v.returnedAmount()).isEqualByComparingTo("500.00");
        });
        assertThat(view.receiptsTotal()).isEqualByComparingTo("1500.00");
        assertThat(view.payable()).isEqualByComparingTo("2950.00"); // 1 450 works + 1 500 net
    }

    @Test
    void sign_setsSigned_computesDocHash_andPushesTheMaster() throws Exception {
        WorkAct a = act(WorkActStatus.SENT);
        stubSignToken(a);
        given(itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(a.getId())).willReturn(List.of(item(a)));
        willAnswer(i -> {
            ((WorkAct) i.getArgument(0)).setDocHash("a".repeat(64));
            return null;
        }).given(signedCopy).freezeAndSend(any(), any(), any());
        given(messages.getMessage(anyString(), any(), any())).willReturn("підписано");

        PublicActView view = service.sign(TOKEN, new SignRequest("Олена", "+380671112233", 0L), "1.2.3.4", "UA");

        assertThat(a.getStatus()).isEqualTo(WorkActStatus.SIGNED);
        assertThat(a.getSignerName()).isEqualTo("Олена");
        assertThat(a.getSignerIp()).isEqualTo("1.2.3.4");
        assertThat(a.getDocHash()).hasSize(64); // hex SHA-256
        assertThat(view.status()).isEqualTo("SIGNED");
        // The master is told on push and Telegram alike — and the bot's line names the act, not the client.
        verify(masterNotifier).notify(any(), org.mockito.ArgumentMatchers.argThat(n ->
                n.telegram() != null && n.telegram().contains("акт № ") && !n.telegram().contains("Олена")));
        // The client signing from his own phone is the ORDINARY way an act is signed, so the
        // cross-table receipt settle (B-04) has to run here and not only on the offline path —
        // a paper filed both at the till and on the act double-counts identically either way.
        verify(receiptReconciler).reconcile(a);
        // A receipt still worth 0 ₴ must not be frozen into the doc_hash and the ADDENDUM by the
        // CLIENT either (receipts-batch — a SENT act can still gain receipts, since receipt writes
        // are governed by not-signed, not not-sent).
        verify(receiptCompleteness).requireAllPriced(a.getId());
    }

    @Test
    void sign_alreadySignedAct_is409() {
        WorkAct a = act(WorkActStatus.SIGNED);
        stubSignToken(a);

        assertThatThrownBy(() -> service.sign(TOKEN, new SignRequest("Олена", "+380671112233", 0L), "1.2.3.4", "UA"))
                .isInstanceOf(WorkActSignedException.class);
    }

    @Test
    void portalSign_withStaleVersion_409() {
        // B-61: a SENT act stays editable, so between the client opening it and tapping the master
        // can add a line or a 1 800 ₴ receipt. Signing whatever it says at the tap puts the
        // client's name, phone, IP and a doc_hash on a document he never read.
        WorkAct a = act(WorkActStatus.SENT);
        a.setVersion(4);
        stubSignToken(a);

        assertThatThrownBy(() -> service.sign(TOKEN, new SignRequest("Олена", "+380671112233", 3L),
                "1.2.3.4", "UA"))
                .isInstanceOf(DocumentChangedException.class)
                .extracting(e -> ((DocumentChangedException) e).getCode())
                .isEqualTo("WORK_ACT_CHANGED");
        assertThat(a.getStatus()).isEqualTo(WorkActStatus.SENT);
    }

    @Test
    void sign_emptyAct_isRefused() {
        // Belt-and-braces (review fix): share and offline-sign already refuse an empty act, but the
        // owner can still empty a SENT act via PUT /items — that emptiness must never become SIGNED.
        WorkAct a = act(WorkActStatus.SENT);
        stubSignToken(a);
        given(itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(a.getId())).willReturn(List.of());

        assertThatThrownBy(() -> service.sign(TOKEN, new SignRequest("Олена", "+380671112233", 0L), "1.2.3.4", "UA"))
                .isInstanceOf(WorkActValidationException.class);
        assertThat(a.getStatus()).isEqualTo(WorkActStatus.SENT);
    }
}
