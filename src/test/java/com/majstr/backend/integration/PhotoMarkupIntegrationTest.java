package com.majstr.backend.integration;

import com.majstr.backend.entity.User;
import com.majstr.backend.feature.PhotoMarkupAccess;
import com.majstr.backend.dto.AdminBetaFeedbackRow;
import com.majstr.backend.dto.PhotoMarkupResponse;
import com.majstr.backend.dto.ProjectPhotoResponse;
import com.majstr.backend.entity.BetaFeature;
import com.majstr.backend.entity.PhotoVisibility;
import com.majstr.backend.exception.BetaFeatureException;
import com.majstr.backend.entity.PhotoSource;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.AdminUserService;
import com.majstr.backend.service.BetaFeedbackService;
import com.majstr.backend.service.PhotoMarkupService;
import com.majstr.backend.service.ProjectPhotoService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.storage.StorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * «Розмітка на фото» (V233). The photo is never changed; the markup is a layer plus the composite the
 * app drew from it, and the composite is what a client is given — only for a photo he was shown. The
 * writes are a beta the admin switches on per master; what was made in it outlives the switch.
 */
class PhotoMarkupIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired PhotoMarkupService markupService;
    @Autowired ProjectPhotoService photoService;
    @Autowired ProjectService projectService;
    @Autowired AdminUserService adminUserService;
    @Autowired BetaFeedbackService feedbackService;
    @Autowired UserRepository userRepository;
    @Autowired StorageService storage;

    private static final String LAYER = """
            {"v":1,"w":2000,"h":1500,"unit":"cm","items":[
              {"id":"d1","kind":"dim","a":{"x":100,"y":100},"b":{"x":900,"y":100},"mm":2450,"source":"manual","color":"green"}
            ]}""";

    private UUID owner;
    private UUID project;
    private UUID photo;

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
        photo = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO project_photo (id, project_id, storage_key, source, visibility, created_at)
                VALUES (?, ?, ?, 'MANUAL', 'PRIVATE', now())
                """, photo, project, "photos/" + photo + ".jpg");
    }

    private void betaOn() {
        adminUserService.updateBeta(owner, true, "admin@test");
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

    private static MockMultipartFile composite(byte[] bytes) {
        return new MockMultipartFile("composite", "markup.jpg", "image/jpeg", bytes);
    }

    /** This test's photo only — the database is shared with every other test. */
    private int markups() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM photo_markup WHERE photo_id = ?", Integer.class, photo);
    }

    private String compositeKey() {
        return jdbc.queryForObject("SELECT composite_key FROM photo_markup WHERE photo_id = ?", String.class, photo);
    }

    private boolean stored(String key) throws IOException {
        try (var in = storage.open(key).orElse(null)) {
            return in != null;
        }
    }

    @Test
    void withoutTheBeta_nothingIsWritten() throws IOException {
        assertThatThrownBy(() -> markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.RED))))
                .isInstanceOfSatisfying(BetaFeatureException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getCode()).isEqualTo("BETA_NOT_ENABLED");
                });
        assertThat(markups()).isZero();
        assertThat(userRepository.findById(owner).orElseThrow().isBetaPhotoMarkup()).isFalse();
    }

    @Test
    void aProMaster_drawsWithoutTheFlag_andMeSaysSo() throws IOException {
        // Owner, 2026-12-07: PRO/TEAM get the markup by plan; the admin's flag is for anyone else.
        jdbc.update("UPDATE users SET plan = 'PRO' WHERE id = ?", owner);
        User pro = userRepository.findById(owner).orElseThrow();
        assertThat(pro.isBetaPhotoMarkup()).isFalse();
        assertThat(PhotoMarkupAccess.allowed(pro)).isTrue(); // what /me's betaPhotoMarkup reports

        markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.RED)));

        assertThat(markups()).isOne();
    }

    @Test
    void aSavedMarkup_readsBack_andTheGalleryKnowsIt() throws IOException {
        betaOn();
        PhotoMarkupResponse saved = markupService.save(project, photo, owner, LAYER, true, composite(jpeg(Color.RED)));

        assertThat(saved.layer().path("items").get(0).path("mm").asInt()).isEqualTo(2450);
        assertThat(saved.hiddenWorks()).isTrue();
        assertThat(saved.compositeUrl()).contains("/markup/composite?v=");
        assertThat(markupService.get(project, photo, owner)).hasValueSatisfying(m ->
                assertThat(m.layer().path("items").get(0).path("source").asString()).isEqualTo("manual"));

        ProjectPhotoResponse row = photoService.list(project, owner).getFirst();
        assertThat(row.markupUrl()).isNotNull();
        assertThat(row.hiddenWorks()).isTrue();
        // The original is untouched and still his own door.
        assertThat(row.fileUrl()).endsWith("/photos/" + photo + "/file");
        assertThat(jdbc.queryForObject("SELECT storage_key FROM project_photo WHERE id = ?", String.class, photo))
                .isEqualTo("photos/" + photo + ".jpg");
    }

    @Test
    void theClientGetsTheComposite_onlyForAPhotoHeWasShown() throws IOException {
        betaOn();
        byte[] picture = jpeg(Color.BLUE);
        markupService.save(project, photo, owner, LAYER, false, composite(picture));

        // Private: no client door opens it, drawn on or not.
        assertThatThrownBy(() -> photoService.readSharedFile(project, photo)).isInstanceOf(ResourceNotFoundException.class);

        photoService.setVisibility(project, photo, owner, PhotoVisibility.SHARED);
        assertThat(photoService.readSharedFile(project, photo).readAll()).isEqualTo(picture);
        assertThat(markupService.readComposite(project, photo, owner).readAll()).isEqualTo(picture);
    }

    @Test
    void aPhotoTakenOffline_landsUnderThePhonesId_andItsQueuedMarkupFollows() throws IOException {
        betaOn();
        UUID phoneId = UUID.randomUUID();
        MockMultipartFile shot = new MockMultipartFile("file", "p.jpg", "image/jpeg", jpeg(Color.RED));

        ProjectPhotoResponse first = photoService.upload(project, owner, shot, PhotoSource.MANUAL, null, null, null, phoneId);
        // The queue replays it (the answer was lost on the way back): the same photo, not a second one.
        ProjectPhotoResponse again = photoService.upload(project, owner, shot, PhotoSource.MANUAL, null, null, null, phoneId);

        assertThat(first.id()).isEqualTo(phoneId);
        assertThat(again.id()).isEqualTo(phoneId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_photo WHERE project_id = ? AND id = ?",
                Integer.class, project, phoneId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_photo WHERE project_id = ?",
                Integer.class, project)).isEqualTo(2); // the seeded one and this

        // The markup queued behind it addresses the id the phone gave it.
        markupService.save(project, phoneId, owner, LAYER, true, composite(jpeg(Color.BLUE)));
        assertThat(photoService.list(project, owner)).anySatisfy(p -> {
            assertThat(p.id()).isEqualTo(phoneId);
            assertThat(p.hiddenWorks()).isTrue();
        });

        // The same id on another object is nobody's photo there.
        UUID otherProject = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, owner_id, name, address, status) VALUES (?, ?, 'Інший', 'вул. 2', 'IN_PROGRESS')",
                otherProject, owner);
        assertThatThrownBy(() -> photoService.upload(otherProject, owner, shot, PhotoSource.MANUAL, null, null, null, phoneId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void twoFirstSavesAtOnce_bothLand_onOneRow() throws Exception {
        betaOn();
        // The queue replaying while he saves online: both see no row and both insert one.
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<PhotoMarkupResponse> save = () -> {
            start.await();
            return markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.RED)));
        };
        try {
            var a = pool.submit(save);
            var b = pool.submit(save);
            start.countDown();
            assertThat(a.get()).isNotNull();
            assertThat(b.get()).isNotNull();
        } finally {
            pool.shutdownNow();
        }
        assertThat(markups()).isEqualTo(1);
        assertThat(stored(compositeKey())).isTrue();
    }

    @Test
    void theClientsAddress_changesWithEveryEdit() throws IOException {
        betaOn();
        photoService.setVisibility(project, photo, owner, PhotoVisibility.SHARED);
        assertThat(photoService.markupStamps(photoService.sharedPhotos(project))).doesNotContainKey(photo);

        markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.RED)));
        Long first = photoService.markupStamps(photoService.sharedPhotos(project)).get(photo);
        markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.GREEN)));
        Long second = photoService.markupStamps(photoService.sharedPhotos(project)).get(photo);

        // The public door is cached for 10 minutes; only a new ?v= gets the corrected picture through.
        assertThat(first).isNotNull();
        assertThat(second).isNotNull().isNotEqualTo(first);
    }

    @Test
    void aSecondSave_replacesThePicture_andTheOldFileGoes() throws IOException {
        betaOn();
        markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.RED)));
        String first = compositeKey();
        markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.GREEN)));
        String second = compositeKey();

        assertThat(second).isNotEqualTo(first);
        assertThat(stored(second)).isTrue();
        assertThat(stored(first)).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM photo_markup WHERE photo_id = ?", Integer.class, photo)).isEqualTo(1);
    }

    @Test
    void removingTheMarkup_showsThePhotoAsItWas() throws IOException {
        betaOn();
        markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.RED)));
        String key = compositeKey();

        markupService.delete(project, photo, owner);
        markupService.delete(project, photo, owner); // idempotent

        assertThat(stored(key)).isFalse();
        var row = jdbc.queryForMap("SELECT * FROM project_photo WHERE id = ?", photo);
        assertThat(photoService.clientKey(photoRepo(row))).isEqualTo("photos/" + photo + ".jpg");
        assertThat(photoService.list(project, owner).getFirst().markupUrl()).isNull();
    }

    private com.majstr.backend.entity.ProjectPhoto photoRepo(java.util.Map<String, Object> row) {
        return com.majstr.backend.entity.ProjectPhoto.builder()
                .id(photo).projectId(project).storageKey((String) row.get("storage_key")).build();
    }

    @Test
    void deletingThePhoto_orTheObject_takesTheCompositeFileToo() throws IOException {
        betaOn();
        markupService.save(project, photo, owner, LAYER, false, composite(jpeg(Color.RED)));
        String key = compositeKey();
        assertThat(projectService.blobKeysOf(project)).contains(key);

        photoService.delete(project, photo, owner);

        assertThat(stored(key)).isFalse();
        assertThat(markups()).isZero();
    }

    @Test
    void whatIsNotALayer_orNotItsPicture_isRefused() throws IOException {
        betaOn();
        byte[] ok = jpeg(Color.RED);
        for (String bad : List.of("", "not json", "[]", "{\"v\":1,\"w\":0,\"h\":10,\"items\":[]}",
                "{\"v\":1,\"w\":10,\"h\":10}")) {
            assertThatThrownBy(() -> markupService.save(project, photo, owner, bad, false, composite(ok)))
                    .isInstanceOfSatisfying(BetaFeatureException.class,
                            e -> assertThat(e.getCode()).isEqualTo("PHOTO_MARKUP_INVALID"));
        }
        String tooMany = "{\"v\":1,\"w\":10,\"h\":10,\"items\":[" + "{},".repeat(300) + "{}]}";
        assertThatThrownBy(() -> markupService.save(project, photo, owner, tooMany, false, composite(ok)))
                .isInstanceOf(BetaFeatureException.class);

        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(ImageIO.read(new ByteArrayInputStream(ok)), "png", png);
        assertThatThrownBy(() -> markupService.save(project, photo, owner, LAYER, false,
                new MockMultipartFile("composite", "x.png", "image/png", png.toByteArray())))
                .isInstanceOf(BetaFeatureException.class);
        assertThat(markups()).isZero();
    }

    @Test
    void switchingTheBetaOff_hidesTheWrites_butKeepsWhatWasMade() throws IOException {
        betaOn();
        byte[] picture = jpeg(Color.RED);
        markupService.save(project, photo, owner, LAYER, false, composite(picture));
        photoService.setVisibility(project, photo, owner, PhotoVisibility.SHARED);

        adminUserService.updateBeta(owner, false, "admin@test");

        assertThat(adminUserService.detail(owner).betaPhotoMarkup()).isFalse();
        assertThatThrownBy(() -> markupService.delete(project, photo, owner)).isInstanceOf(BetaFeatureException.class);
        assertThat(markupService.get(project, photo, owner)).isPresent();
        assertThat(photoService.readSharedFile(project, photo).readAll()).isEqualTo(picture);
    }

    @Test
    void aBetaNote_needsTheBeta_andReachesTheAdminWithWhoWroteIt() {
        assertThatThrownBy(() -> feedbackService.submit(owner, BetaFeature.PHOTO_MARKUP, "Зручно"))
                .isInstanceOf(BetaFeatureException.class);
        betaOn();
        assertThatThrownBy(() -> feedbackService.submit(owner, BetaFeature.PHOTO_MARKUP, "   "))
                .isInstanceOf(BetaFeatureException.class);

        feedbackService.submit(owner, BetaFeature.PHOTO_MARKUP, "  Лупа замала  ");

        List<AdminBetaFeedbackRow> rows = feedbackService.recent();
        assertThat(rows).filteredOn(r -> owner.equals(r.userId())).singleElement().satisfies(r -> {
            assertThat(r.text()).isEqualTo("Лупа замала");
            assertThat(r.email()).isEqualTo(owner + "@t.ua");
            assertThat(r.feature()).isEqualTo(BetaFeature.PHOTO_MARKUP);
        });
    }
}
