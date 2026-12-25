package com.majstr.backend.integration;

import com.majstr.backend.dto.PublicPhotosView;
import com.majstr.backend.entity.PhotoVisibility;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.service.PhotosLinkService;
import com.majstr.backend.service.ProjectReceiptService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The photos link (V231): a master asked to send the client photos «просто окремо», without the quote.
 * The link shows what he marked «Показати клієнту» — progress photos in one block, receipts of both
 * origins in the other — and nothing private, nothing orphaned, no money.
 */
class PhotosLinkIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired PhotosLinkService photosLinkService;
    @Autowired ProjectReceiptService receiptService;
    @Autowired ObjectMapper objectMapper;

    private UUID owner;
    private UUID project;
    private UUID progress;
    private UUID privatePhoto;
    private UUID receiptPhoto;
    private UUID folderReceipt;
    private UUID orphan;
    private UUID objectReceipt;
    private UUID privateObjectReceipt;
    private String token;

    @BeforeEach
    void seed() {
        owner = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, phone,
                                   company_name, referral_code, email_verified)
                VALUES (?, ?, ?, 'x', 'Майстер', '+380', 'ФОП', ?, TRUE)
                """, owner, owner + "@t.ua", owner + "@t.ua", owner.toString().substring(0, 8));
        project = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, owner_id, name, address, status) VALUES (?, ?, 'Квартира', 'вул. 1', 'IN_PROGRESS')",
                project, owner);
        UUID estimate = UUID.randomUUID();
        jdbc.update("INSERT INTO estimates (id, project_id, name, status) VALUES (?, ?, 'Ванна', 'DRAFT')", estimate, project);

        progress = photo("MANUAL", "SHARED", null, null, null);
        privatePhoto = photo("MANUAL", "PRIVATE", null, null, null);
        receiptPhoto = photo("RECEIPT", "SHARED", estimate, "Ванна", "RECEIPTS");
        folderReceipt = photo("MANUAL", "SHARED", null, null, "RECEIPTS"); // an act receipt's copy lands here
        orphan = photo("RECEIPT", "SHARED", null, "Видалений кошторис", "RECEIPTS");
        objectReceipt = objectReceipt("Епіцентр", "SHARED", "object-receipts/a.jpg");
        privateObjectReceipt = objectReceipt("Нова лінія", "PRIVATE", "object-receipts/b.jpg");
        objectReceipt("Без фото", "SHARED", null);

        token = photosLinkService.state(project, owner).url().replaceAll(".*\\?f=", "");
    }

    private UUID photo(String source, String visibility, UUID estimateId, String estimateName, String folder) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO project_photo (id, project_id, storage_key, source, visibility, estimate_id,
                                           estimate_name_snapshot, folder, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, now())
                """, id, project, "photos/" + id + ".jpg", source, visibility, estimateId, estimateName, folder);
        return id;
    }

    private UUID objectReceipt(String label, String visibility, String storageKey) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO project_receipt (id, project_id, label, amount, storage_key, sort_order, visibility)
                VALUES (?, ?, ?, 483.50, ?, 0, ?)
                """, id, project, label, storageKey, visibility);
        return id;
    }

    private static List<UUID> ids(List<PublicPhotosView.Item> items) {
        return items.stream().map(PublicPhotosView.Item::id).toList();
    }

    @Test
    void thePage_showsWhatHeMarked_photosApartFromReceipts() {
        PublicPhotosView view = photosLinkService.view(token);

        assertThat(view.projectName()).isEqualTo("Квартира");
        assertThat(ids(view.photos())).containsExactly(progress);
        assertThat(ids(view.receipts())).containsExactlyInAnyOrder(receiptPhoto, folderReceipt, objectReceipt);
        assertThat(view.receipts()).filteredOn(i -> i.id().equals(objectReceipt))
                .singleElement().satisfies(i -> {
                    assertThat(i.file()).isEqualTo("receipts/" + objectReceipt);
                    assertThat(i.caption()).isEqualTo("Епіцентр");
                });
        assertThat(view.photos().getFirst().file()).isEqualTo("photos/" + progress);
    }

    @Test
    void nothingPrivate_orphaned_orPhotoless_andNoMoney() {
        PublicPhotosView view = photosLinkService.view(token);
        List<UUID> all = new ArrayList<>(ids(view.photos()));
        all.addAll(ids(view.receipts()));

        assertThat(all).doesNotContain(privatePhoto, orphan, privateObjectReceipt);
        assertThat(all).hasSize(4);
        // Every VALUE of the page, not the JSON text: the receipt's 483,50 must be in no field, and «483» as a substring
        // turns up in the random UUIDs the page carries (CI 2026-12-25: «…f78504836ad8»).
        tools.jackson.databind.JsonNode tree = objectMapper.valueToTree(view);
        List<String> keys = new ArrayList<>();
        List<tools.jackson.databind.JsonNode> values = new ArrayList<>();
        collect(tree, keys, values);
        assertThat(keys).doesNotContain("amount");
        assertThat(values).noneMatch(v -> v.isNumber() && v.decimalValue().compareTo(new java.math.BigDecimal("483.50")) == 0);
        assertThat(values).noneMatch(v -> v.isString() && (v.asString().contains("483.5") || v.asString().contains("483,5")));
        assertThat(values).noneMatch(v -> v.isString() && v.asString().contains("Ванна"));
    }

    private static void collect(tools.jackson.databind.JsonNode node, List<String> keys,
                                List<tools.jackson.databind.JsonNode> values) {
        if (node.isObject()) {
            for (var e : node.properties()) {
                keys.add(e.getKey());
                collect(e.getValue(), keys, values);
            }
        } else if (node.isArray()) {
            for (tools.jackson.databind.JsonNode child : node) {
                collect(child, keys, values);
            }
        } else {
            values.add(node);
        }
    }

    @Test
    void theSwitchOnAnObjectReceipt_putsItOnThePage_andTakesItOff() {
        receiptService.setVisibility(project, privateObjectReceipt, owner, PhotoVisibility.SHARED);
        assertThat(ids(photosLinkService.view(token).receipts())).contains(privateObjectReceipt);

        receiptService.setVisibility(project, privateObjectReceipt, owner, PhotoVisibility.PRIVATE);
        assertThat(ids(photosLinkService.view(token).receipts())).doesNotContain(privateObjectReceipt);
        assertThatThrownBy(() -> photosLinkService.readReceipt(token, privateObjectReceipt))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void aPrivateFile_isNotServedThroughTheLink() {
        assertThatThrownBy(() -> photosLinkService.readPhoto(token, privatePhoto))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void theLinkIsReused_andAnotherKindsTokenDoesNotOpenIt() {
        String again = photosLinkService.state(project, owner).url().replaceAll(".*\\?f=", "");
        assertThat(again).isEqualTo(token);

        String portal = "tok-" + UUID.randomUUID();
        jdbc.update("INSERT INTO project_share_links (id, project_id, token, kind) VALUES (?, ?, ?, 'PORTAL')",
                UUID.randomUUID(), project, portal);
        assertThatThrownBy(() -> photosLinkService.view(portal)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void aRevokedLinkIsGone_andTheNextAskMintsANewOne() {
        photosLinkService.revoke(project, owner);

        assertThatThrownBy(() -> photosLinkService.view(token)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(photosLinkService.state(project, owner).url()).doesNotEndWith(token);
    }

    @Test
    void anExistingReceiptStartsPrivate() {
        // V231's default — nothing the master filed before the switch existed is shown to anyone.
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO project_receipt (id, project_id, label, amount, storage_key, sort_order)
                VALUES (?, ?, 'Старий', 10, 'object-receipts/c.jpg', 0)
                """, id, project);
        assertThat(jdbc.queryForObject("SELECT visibility FROM project_receipt WHERE id = ?", String.class, id))
                .isEqualTo("PRIVATE");
        assertThatThrownBy(() -> jdbc.update("UPDATE project_receipt SET visibility = 'PUBLIC' WHERE id = ?", id))
                .hasMessageContaining("project_receipt_visibility_check");
    }
}
