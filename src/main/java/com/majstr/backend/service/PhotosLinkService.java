package com.majstr.backend.service;

import com.majstr.backend.config.PortalProperties;
import com.majstr.backend.dto.PhotosLinkState;
import com.majstr.backend.dto.PublicPhotosView;
import com.majstr.backend.entity.PhotoSource;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectPhoto;
import com.majstr.backend.entity.ProjectReceipt;
import com.majstr.backend.entity.ProjectShareLink;
import com.majstr.backend.entity.ShareLinkKind;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.ProjectShareLinkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The master's photos link (V231): one URL per object that shows the photos and receipts he marked
 * «Показати клієнту», and nothing else.
 *
 * <p>Why not the portal. A master asked to send the client photos «просто окремо» — after the quote,
 * or with no quote at all. The portal always travels with the estimates ticked on it, so a link of its
 * own {@link ShareLinkKind} is the only way to hand over pictures without prices; every lookup names
 * the kind it expects, exactly as {@link MessageLinkService} does.</p>
 *
 * <p>What it shows is decided by the one switch the master already has on every photo, and now on
 * every «Чеки обʼєкта» paper — no second selection to keep in step. A receipt whose estimate was
 * deleted stays out, as on the portal (owner, 2026-11-26).</p>
 */
@Service
@RequiredArgsConstructor
public class PhotosLinkService {

    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final String PHOTOS_PATH = "/photos/index.html?f=";

    private final ProjectShareLinkRepository linkRepository;
    private final ProjectService projectService;
    private final PortalProperties portalProperties;
    private final ProjectPhotoService photoService;
    private final ProjectReceiptService receiptService;
    private final PlatformTransactionManager transactionManager;

    /** The object's photos URL, minted on first ask and reused after. Owner-only. */
    @Transactional
    public PhotosLinkState state(UUID projectId, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        ProjectShareLink link = linkRepository
                .findFirstByProjectIdAndKindAndRevokedFalseOrderByCreatedAtDesc(projectId, ShareLinkKind.PHOTOS)
                .filter(existing -> existing.isUsable(Instant.now()))
                .orElseGet(() -> linkRepository.save(ProjectShareLink.builder()
                        .project(project)
                        .token(generateToken())
                        .kind(ShareLinkKind.PHOTOS)
                        .build()));
        return new PhotosLinkState(portalProperties.publicBaseUrl() + PHOTOS_PATH + link.getToken());
    }

    /** Revoke the link — whoever still holds the URL gets a 404; a new one is minted on the next ask. */
    @Transactional
    public void revoke(UUID projectId, UUID ownerId) {
        projectService.loadOwned(projectId, ownerId);
        linkRepository.findFirstByProjectIdAndKindAndRevokedFalseOrderByCreatedAtDesc(projectId, ShareLinkKind.PHOTOS)
                .ifPresent(link -> link.setRevoked(true));
    }

    /** The page: the object's name, the master's, and the pictures he marked for the client. */
    @Transactional(readOnly = true)
    public PublicPhotosView view(String token) {
        Project project = resolve(token).getProject();
        UUID projectId = project.getId();

        // The object's own photos plus those filed under a live estimate; an orphaned receipt is in neither.
        List<ProjectPhoto> shared = new ArrayList<>(photoService.sharedPhotos(projectId));
        shared.addAll(photoService.sharedEstimatePhotos(projectId));
        shared.sort(Comparator.comparing(ProjectPhoto::getCreatedAt).reversed());

        List<PublicPhotosView.Item> photos = new ArrayList<>();
        List<Dated> receipts = new ArrayList<>();
        Map<UUID, Long> stamps = photoService.markupStamps(shared);
        for (ProjectPhoto p : shared) {
            PublicPhotosView.Item item = new PublicPhotosView.Item(
                    p.getId(), p.getCaption(), "photos/" + p.getId(), stamps.get(p.getId()));
            if (isReceipt(p)) {
                receipts.add(new Dated(item, p.getCreatedAt()));
            } else {
                photos.add(item);
            }
        }
        for (ProjectReceipt r : receiptService.sharedReceipts(projectId)) {
            receipts.add(new Dated(new PublicPhotosView.Item(r.getId(), r.getLabel(), "receipts/" + r.getId(), null),
                    r.getCreatedAt()));
        }
        receipts.sort(Comparator.comparing(Dated::at).reversed());

        return new PublicPhotosView(
                project.getName(),
                ContractorName.display(project.getOwner()),
                photos,
                receipts.stream().map(Dated::item).toList());
    }

    /** A photo of this object, served only while it is SHARED. */
    public ProjectPhotoService.PhotoFile readPhoto(String token, UUID photoId) throws IOException {
        return photoService.readSharedFile(projectIdOf(token), photoId);
    }

    /** A «Чеки обʼєкта» paper of this object, served only while it is SHARED. */
    public ProjectPhotoService.PhotoFile readReceipt(String token, UUID receiptId) throws IOException {
        return receiptService.readSharedFile(projectIdOf(token), receiptId);
    }

    /** The token's object, read in its own short transaction: the file is streamed outside one. */
    private UUID projectIdOf(String token) {
        return Transactions.read(transactionManager, () -> resolve(token).getProject().getId());
    }

    /** A usable PHOTOS link, or 404 — a portal or message token never opens this page, nor this one them. */
    private ProjectShareLink resolve(String token) {
        return linkRepository.findByTokenAndKind(token, ShareLinkKind.PHOTOS)
                .filter(link -> link.isUsable(Instant.now()))
                .orElseThrow(() -> new ResourceNotFoundException("Photos link not found"));
    }

    private static boolean isReceipt(ProjectPhoto p) {
        return p.getSource() == PhotoSource.RECEIPT || ProjectPhoto.FOLDER_RECEIPTS.equals(p.getFolder());
    }

    private record Dated(PublicPhotosView.Item item, Instant at) {}

    private static String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RNG.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }
}
