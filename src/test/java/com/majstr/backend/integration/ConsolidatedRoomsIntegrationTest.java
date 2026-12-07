package com.majstr.backend.integration;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.majstr.backend.dto.EstimateDuplicateRequest;
import com.majstr.backend.dto.EstimateItemRequest;
import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.dto.EstimateItemsOrderRequest;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.PublicEstimateItemView;
import com.majstr.backend.dto.SignRequest;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateShareLink;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.SignedDocument;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.EstimateShareLinkRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.SignedDocumentRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.PublicEstimateService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A consolidated estimate keeps its rooms (V232, iteration-consolidated-rooms).
 *
 * <p>A master rolled «Кухня», «Коридор» and «Ванна» into one estimate and the lines came out mixed:
 * sections are categories, so equal categories from different rooms merged and the client could not
 * tell which line was whose. Each line now carries its source estimate's name as its room, every
 * door that moves or copies a line keeps it, and every client surface — the portal view, the PDF,
 * the signed snapshot — prints by room.</p>
 *
 * <p>Room names are ASCII here only because the PDF text extractor reads Latin reliably.</p>
 */
class ConsolidatedRoomsIntegrationTest extends IntegrationTestBase {

    @Autowired EstimateService estimateService;
    @Autowired PublicEstimateService publicService;
    @Autowired UserRepository userRepository;
    @Autowired ProjectRepository projectRepository;
    @Autowired EstimateRepository estimateRepository;
    @Autowired EstimateItemRepository itemRepository;
    @Autowired EstimateShareLinkRepository shareLinkRepository;
    @Autowired SignedDocumentRepository signedDocumentRepository;

    @Test
    void consolidating_putsEachSourceInItsOwnRoom_andEveryDoorKeepsIt() throws Exception {
        String u = UUID.randomUUID().toString();
        User owner = userRepository.save(User.builder()
                .email(u + "@majstr.test").emailCanonical(u + "@majstr.test").passwordHash("x")
                .fullName("Master").phone("+380000000000").plan(Plan.PRO)
                .referralCode(u.substring(0, 10)).build());
        Project project = projectRepository.save(Project.builder().owner(owner).name("Flat")
                .address("Street 1").status(ProjectStatus.IN_PROGRESS).build());
        Estimate kitchen = draft(project, "Kitchen");
        line(kitchen, "Demolition", "Demo", "1000.00", 0);
        line(kitchen, "Tiles", "Tiling", "2000.00", 1);
        // A markup copy's name carries its rate — the client must never read it as a room.
        Estimate bath = draft(project, "Bath +20%");
        line(bath, "Bath demolition", "Demo", "500.00", 0);

        EstimateResponse rollup = estimateService.consolidate(project.getId(), null,
                List.of(kitchen.getId(), bath.getId()), owner.getId());

        // Same «Demo» category in both rooms, yet each line knows its room, in the order picked.
        assertThat(rollup.items()).extracting(EstimateItemResponse::name, EstimateItemResponse::room)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Demolition", "Kitchen"),
                        org.assertj.core.groups.Tuple.tuple("Tiles", "Kitchen"),
                        org.assertj.core.groups.Tuple.tuple("Bath demolition", "Bath"));
        Map<String, UUID> ids = rollup.items().stream()
                .collect(Collectors.toMap(EstimateItemResponse::name, EstimateItemResponse::id));

        // A copy of the rollup keeps the rooms.
        EstimateResponse copy = estimateService.duplicate(rollup.id(),
                new EstimateDuplicateRequest(null, BigDecimal.ZERO, false, null), owner.getId());
        assertThat(copy.items()).extracting(EstimateItemResponse::room)
                .containsExactly("Kitchen", "Kitchen", "Bath");

        // An edit from a build that knows nothing of rooms (no room sent) leaves the line in its room.
        estimateService.updateItem(rollup.id(), ids.get("Tiles"), new EstimateItemRequest(ItemType.WORK,
                "Tiles", "Tiling", Unit.M2, BigDecimal.ONE, new BigDecimal("2100.00"), 1, null, true,
                null, null), owner.getId());
        assertThat(roomOf(ids.get("Tiles"))).isEqualTo("Kitchen");

        // A line added inside a room lands in it.
        EstimateItemResponse added = estimateService.addItem(rollup.id(), new EstimateItemRequest(ItemType.WORK,
                "Grout", "Tiling", Unit.M2, BigDecimal.ONE, new BigDecimal("300.00"), 9, null, true,
                null, null, null, null, null, "Kitchen"), owner.getId(), null);
        assertThat(added.room()).isEqualTo("Kitchen");

        // An arrangement without rooms (an older build's queue) leaves them alone…
        estimateService.reorderItems(rollup.id(), new EstimateItemsOrderRequest(List.of(
                new EstimateItemsOrderRequest.Line(ids.get("Demolition"), "Demo"),
                new EstimateItemsOrderRequest.Line(ids.get("Tiles"), "Tiling"))), owner.getId());
        assertThat(roomOf(ids.get("Demolition"))).isEqualTo("Kitchen");
        // …a named room moves the line, and blank takes it out of every room.
        estimateService.reorderItems(rollup.id(), new EstimateItemsOrderRequest(List.of(
                new EstimateItemsOrderRequest.Line(ids.get("Demolition"), "Demo", "Bath"),
                new EstimateItemsOrderRequest.Line(added.id(), "Tiling", " "))), owner.getId());
        assertThat(roomOf(ids.get("Demolition"))).isEqualTo("Bath");
        assertThat(roomOf(added.id())).isNull();

        // The client's page and the PDF print by room, the room-less line last under «Інше».
        EstimateShareLink link = shareLinkRepository.save(EstimateShareLink.builder()
                .estimate(estimateRepository.findById(rollup.id()).orElseThrow())
                .token("tok-" + UUID.randomUUID()).build());
        Map<String, String> portalRooms = publicService.view(link.getToken()).items().stream()
                .collect(Collectors.toMap(PublicEstimateItemView::name,
                        i -> String.valueOf(i.room()), (a, b) -> a));
        assertThat(portalRooms).containsEntry("Tiles", "Kitchen").containsEntry("Demolition", "Bath")
                .containsEntry("Grout", "null");
        String pdf = text(publicService.renderPdf(link.getToken()));
        assertThat(pdf).contains("«Kitchen»", "«Bath»", "«Інше»").doesNotContain("+20");

        // The signature freezes the rooms with everything else it printed.
        publicService.sign(link.getToken(), new SignRequest("Client", "+380671112233",
                estimateRepository.findById(rollup.id()).orElseThrow().getVersion()), "203.0.113.7");
        SignedDocument doc = signedDocumentRepository.findById(
                estimateRepository.findById(rollup.id()).orElseThrow().getSignedDocumentId()).orElseThrow();
        assertThat(doc.getSnapshot()).contains("\"room\":\"Kitchen\"", "\"room\":\"Bath\"");
        assertThat(publicService.view(link.getToken()).items()).extracting(PublicEstimateItemView::room)
                .contains("Kitchen", "Bath");
    }

    @Test
    void anOrdinaryEstimate_hasNoRooms() {
        String u = UUID.randomUUID().toString();
        User owner = userRepository.save(User.builder()
                .email(u + "@majstr.test").emailCanonical(u + "@majstr.test").passwordHash("x")
                .fullName("Master").plan(Plan.PRO).referralCode(u.substring(0, 10)).build());
        Project project = projectRepository.save(Project.builder().owner(owner).name("Flat")
                .status(ProjectStatus.IN_PROGRESS).build());
        Estimate one = draft(project, "Kitchen");
        line(one, "Demolition", "Demo", "1000.00", 0);

        assertThat(estimateService.get(one.getId(), owner.getId()).items())
                .extracting(EstimateItemResponse::room).containsOnlyNulls();
    }

    private Estimate draft(Project project, String name) {
        return estimateRepository.save(Estimate.builder().project(project).name(name)
                .status(EstimateStatus.DRAFT).countInEconomy(true).build());
    }

    private void line(Estimate estimate, String name, String category, String price, int sortOrder) {
        itemRepository.save(EstimateItem.builder().estimate(estimate).type(ItemType.WORK).name(name)
                .category(category).unit(Unit.M2).quantity(new BigDecimal("1.000"))
                .unitPrice(new BigDecimal(price)).lineTotal(new BigDecimal(price)).sortOrder(sortOrder).build());
    }

    private String roomOf(UUID itemId) {
        return itemRepository.findById(itemId).orElseThrow().getRoom();
    }

    private static String text(byte[] pdf) throws IOException {
        PdfReader reader = new PdfReader(pdf);
        try {
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            StringBuilder sb = new StringBuilder();
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                sb.append(extractor.getTextFromPage(page)).append('\n');
            }
            return sb.toString();
        } finally {
            reader.close();
        }
    }
}
