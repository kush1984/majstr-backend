package com.majstr.backend.integration;

import com.lowagie.text.pdf.PdfReader;
import com.majstr.backend.dto.PublicActView;
import com.majstr.backend.dto.WorkActCreateRequest;
import com.majstr.backend.dto.WorkActItemsRequest;
import com.majstr.backend.dto.WorkActPhotoResponse;
import com.majstr.backend.dto.WorkActPhotosRequest;
import com.majstr.backend.dto.WorkActResponse;
import com.majstr.backend.dto.WorkActSignOfflineRequest;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectShareLink;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.ShareLinkKind;
import com.majstr.backend.entity.SignedDocument;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActKind;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActSignedException;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.ProjectShareLinkRepository;
import com.majstr.backend.repository.SignedDocumentRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.WorkActRepository;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.PublicActPortalService;
import com.majstr.backend.service.SignedSnapshot;
import com.majstr.backend.service.WorkActPhotoService;
import com.majstr.backend.service.WorkActService;
import com.majstr.backend.storage.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * «Фото до акта» (V234): the master puts object photos with an act — the «Приховані роботи» ones above
 * all — the client sees them on the act's page and in its PDF, and the signature keeps its own copy, so
 * what was signed does not change when the photo or its markup does afterwards.
 */
class WorkActPhotoIntegrationTest extends IntegrationTestBase {

    @Autowired WorkActService workActService;
    @Autowired WorkActPhotoService photoService;
    @Autowired PublicActPortalService actPortal;
    @Autowired ProjectService projectService;
    @Autowired UserRepository userRepository;
    @Autowired ProjectRepository projectRepository;
    @Autowired EstimateRepository estimateRepository;
    @Autowired EstimateItemRepository estimateItemRepository;
    @Autowired WorkActRepository workActRepository;
    @Autowired SignedDocumentRepository signedDocumentRepository;
    @Autowired ProjectShareLinkRepository linkRepository;
    @Autowired StorageService storage;
    @Autowired JdbcTemplate jdbc;

    private record Fixture(UUID ownerId, UUID projectId, UUID actId) { }

    @Test
    void thePhotosGoWithTheAct_andTheClientSeesTheDrawnPicture() throws IOException {
        Fixture f = fixture();
        byte[] composite = jpeg(Color.BLUE);
        UUID photo = photo(f.projectId, jpeg(Color.RED), composite, true, "Труби в стіні");
        UUID plain = photo(f.projectId, jpeg(Color.GREEN), null, false, null);
        String token = actLink(f.actId);
        jdbc.update("UPDATE work_act SET status = 'SENT' WHERE id = ?", f.actId);
        int pagesBefore = pages(actPortal.pdf(token));

        List<WorkActPhotoResponse> saved = photoService.replace(f.actId,
                new WorkActPhotosRequest(List.of(photo, plain, photo)), f.ownerId);

        // His order, a repeated id once; the drawn one carries its version in the URL.
        assertThat(saved).extracting(WorkActPhotoResponse::photoId).containsExactly(photo, plain);
        assertThat(saved.getFirst().hiddenWorks()).isTrue();
        assertThat(saved.getFirst().fileUrl()).contains("/api/acts/" + f.actId + "/photos/" + photo + "/file?v=");
        assertThat(saved.get(1).fileUrl()).endsWith("/photos/" + plain + "/file");
        assertThat(photoService.readOwnedFile(f.actId, photo, f.ownerId).readAll()).isEqualTo(composite);

        // The client's page lists them and streams the composite.
        PublicActView view = actPortal.view(token);
        assertThat(view.photos()).extracting(PublicActView.Photo::photoId).containsExactly(photo, plain);
        assertThat(view.photos().getFirst().hiddenWorks()).isTrue();
        assertThat(actPortal.photoFile(token, photo).readAll()).isEqualTo(composite);
        // A photo of the object that is NOT with the act is not served through the act's link.
        UUID other = photo(f.projectId, jpeg(Color.BLACK), null, false, null);
        assertThatThrownBy(() -> actPortal.photoFile(token, other)).isInstanceOf(ResourceNotFoundException.class);

        // The PDF gains its appendix.
        assertThat(pages(actPortal.pdf(token))).isGreaterThan(pagesBefore);
    }

    @Test
    void anotherObjectsPhoto_isRefused() throws IOException {
        Fixture f = fixture();
        Fixture g = fixture();
        UUID foreign = photo(g.projectId, jpeg(Color.RED), null, false, null);

        assertThatThrownBy(() -> photoService.replace(f.actId, new WorkActPhotosRequest(List.of(foreign)), f.ownerId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(photoService.list(f.actId, f.ownerId)).isEmpty();
    }

    @Test
    void theSignatureKeepsItsOwnCopy_soALaterEditOrDeleteChangesNothingSigned() throws IOException {
        Fixture f = fixture();
        byte[] signedPicture = jpeg(Color.BLUE);
        UUID photo = photo(f.projectId, jpeg(Color.RED), signedPicture, true, "Труби");
        photoService.replace(f.actId, new WorkActPhotosRequest(List.of(photo)), f.ownerId);

        workActService.signOffline(f.actId, new WorkActSignOfflineRequest("Client"), f.ownerId);

        WorkAct act = workActRepository.findById(f.actId).orElseThrow();
        SignedDocument doc = signedDocumentRepository.findById(act.getSignedDocumentId()).orElseThrow();
        SignedSnapshot.ActPhoto frozen = SignedSnapshot.read(doc.getSnapshot(), SignedSnapshot.ActDoc.class)
                .photosOrEmpty().getFirst();
        assertThat(frozen.photoId()).isEqualTo(photo);
        assertThat(frozen.hiddenWorks()).isTrue();
        assertThat(frozen.storageKey()).startsWith("signed-photos/");

        // After the signature the master redraws the markup, then deletes the photo altogether.
        byte[] green = jpeg(Color.GREEN);
        String redrawn = storage.store(new ByteArrayInputStream(green), green.length, "photo-markup", "jpg",
                "image/jpeg").key();
        jdbc.update("UPDATE photo_markup SET composite_key = ? WHERE photo_id = ?", redrawn, photo);
        String token = actLink(f.actId);
        jdbc.update("DELETE FROM project_photo WHERE id = ?", photo);

        assertThat(actPortal.view(token).photos()).extracting(PublicActView.Photo::photoId).containsExactly(photo);
        assertThat(actPortal.photoFile(token, photo).readAll()).isEqualTo(signedPicture);
        assertThat(photoService.list(f.actId, f.ownerId)).hasSize(1);
        assertThat(photoService.readOwnedFile(f.actId, photo, f.ownerId).readAll()).isEqualTo(signedPicture);

        // Signed is signed.
        assertThatThrownBy(() -> photoService.replace(f.actId, new WorkActPhotosRequest(List.of()), f.ownerId))
                .isInstanceOf(WorkActSignedException.class);

        // The copy is the object's file: a whole-object delete finds it.
        assertThat(projectService.blobKeysOf(f.projectId)).contains(frozen.storageKey());
    }

    // ---- fixtures ------------------------------------------------------------------------------

    /** One PRO master with a SIGNED counted estimate and a DRAFT act with one line on it. */
    private Fixture fixture() {
        String u = UUID.randomUUID().toString();
        User owner = userRepository.save(User.builder()
                .email(u + "@majstr.test").emailCanonical(u + "@majstr.test").passwordHash("x")
                .fullName("Master").phone("+380000000000").companyName("CO")
                .plan(Plan.PRO).referralCode(u.substring(0, 10)).build());
        Project project = projectRepository.save(Project.builder().owner(owner)
                .name("Object").address("Street 1").status(ProjectStatus.IN_PROGRESS).build());
        Estimate estimate = estimateRepository.save(Estimate.builder().project(project)
                .status(EstimateStatus.SIGNED).countInEconomy(true).signedAt(Instant.now()).build());
        EstimateItem item = estimateItemRepository.save(EstimateItem.builder().estimate(estimate)
                .type(ItemType.WORK).name("Putty").unit(Unit.M2).quantity(new BigDecimal("100.000"))
                .unitPrice(new BigDecimal("145.00")).lineTotal(new BigDecimal("14500.00")).sortOrder(0).build());
        WorkActResponse act = workActService.create(project.getId(),
                new WorkActCreateRequest(WorkActKind.INTERIM, null, LocalDate.now(),
                        LocalDate.now().minusDays(7), LocalDate.now(), null, null, null, null, null, null),
                owner.getId(), null);
        workActService.replaceItems(act.id(), new WorkActItemsRequest(List.of(
                new WorkActItemsRequest.Line(item.getId(), estimate.getId(), ItemType.WORK, "Putty", null,
                        Unit.M2, new BigDecimal("145.00"), new BigDecimal("10.000")))), owner.getId());
        return new Fixture(owner.getId(), project.getId(), act.id());
    }

    /** An object photo with its file stored; with a markup when {@code composite} is given. */
    private UUID photo(UUID projectId, byte[] original, byte[] composite, boolean hiddenWorks, String caption)
            throws IOException {
        UUID id = UUID.randomUUID();
        String key = storage.store(new ByteArrayInputStream(original), original.length, "photos", "jpg", "image/jpeg").key();
        jdbc.update("""
                INSERT INTO project_photo (id, project_id, storage_key, source, visibility, caption, created_at)
                VALUES (?, ?, ?, 'MANUAL', 'PRIVATE', ?, now())
                """, id, projectId, key, caption);
        if (composite != null) {
            String compositeKey = storage.store(new ByteArrayInputStream(composite), composite.length,
                    "photo-markup", "jpg", "image/jpeg").key();
            jdbc.update("""
                    INSERT INTO photo_markup (id, photo_id, layer, hidden_works, composite_key)
                    VALUES (?, ?, '{"v":1,"w":40,"h":30,"items":[]}', ?, ?)
                    """, UUID.randomUUID(), id, hiddenWorks, compositeKey);
        }
        return id;
    }

    private String actLink(UUID actId) {
        WorkAct act = workActRepository.findById(actId).orElseThrow();
        return linkRepository.save(ProjectShareLink.builder()
                .project(projectRepository.findById(act.getProject().getId()).orElseThrow())
                .token("act-" + UUID.randomUUID())
                .kind(ShareLinkKind.ACT)
                .workAct(act)
                .revoked(false)
                .build()).getToken();
    }

    private static byte[] jpeg(Color color) throws IOException {
        BufferedImage img = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, 40, 30);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpeg", out);
        return out.toByteArray();
    }

    private static int pages(byte[] pdf) throws IOException {
        PdfReader reader = new PdfReader(pdf);
        try {
            return reader.getNumberOfPages();
        } finally {
            reader.close();
        }
    }
}
