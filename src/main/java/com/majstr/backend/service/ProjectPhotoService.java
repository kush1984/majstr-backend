package com.majstr.backend.service;

import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.ProjectPhotoFolderResponse;
import com.majstr.backend.dto.ProjectPhotoResponse;
import com.majstr.backend.entity.PhotoMarkup;
import com.majstr.backend.entity.PhotoSource;
import com.majstr.backend.entity.PhotoVisibility;
import com.majstr.backend.entity.ProjectPhoto;
import com.majstr.backend.entity.ProjectPhotoFolder;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.PhotoFolderInUseException;
import com.majstr.backend.exception.PhotoFolderValidationException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.feature.LimitService;
import com.majstr.backend.repository.PhotoMarkupRepository;
import com.majstr.backend.repository.ProjectPhotoFolderRepository;
import com.majstr.backend.repository.ProjectPhotoRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.ImageContentTypeDetector.ImageKind;
import com.majstr.backend.storage.StorageService;
import com.majstr.backend.storage.StoredObject;
import com.majstr.backend.storage.UnsupportedMediaTypeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Object photos («Фото» tab), gated by {@code Feature.PHOTO_REPORTS} (all plans today) and
 * owner-scoped via {@link ProjectService#loadOwned}. Two sources: RECEIPT (linked to the
 * estimate whose lines were parsed) and MANUAL (progress photo) — both start PRIVATE and are
 * toggleable to SHARED for the client portal (payments-economy-portal iteration lifted the old
 * "receipts are always PRIVATE" rule; a master now explicitly shares a receipt, per-photo, same
 * flow as a progress photo). Files go through {@link StorageService} (magic-byte validated like
 * the logo) and are served only through authenticated / token-gated endpoints — the storage key
 * is never exposed. Deleting the object cascades (FK).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectPhotoService {

    private static final String PHOTO_PREFIX = "photos";
    private static final int HEADER_PEEK_BYTES = 16;
    /** Server-side hard cap. The PWA downscales to ~2048px first, so real uploads are far
     *  smaller; this only rejects a pathologically large original. */
    private static final long MAX_PHOTO_BYTES = 8L * 1024 * 1024;

    private final ProjectPhotoRepository photoRepository;
    private final ProjectPhotoFolderRepository folderRepository;
    private final PhotoMarkupRepository markupRepository;
    private final ProjectService projectService;
    private final EstimateService estimateService;
    private final UserRepository userRepository;
    private final FeatureGuard featureGuard;
    private final LimitService limitService;
    private final StorageService storage;
    private final StorageCleanup cleanup;
    private final PlatformTransactionManager transactionManager;

    /**
     * A stored photo on its way to a response. The stream is open and whoever receives this closes it,
     * so a slow client costs a socket and a small buffer, not the whole photo on the heap.
     */
    public record PhotoFile(InputStream content, String contentType) {
        public PhotoFile(byte[] bytes, String contentType) {
            this(new ByteArrayInputStream(bytes), contentType);
        }

        public byte[] readAll() throws IOException {
            try (InputStream in = content) {
                return in.readAllBytes();
            }
        }
    }

    /** Open a stored file for reading. No transaction may be open around this (review B-121). */
    static PhotoFile open(StorageService storage, String key, String missing) throws IOException {
        InputStream in = storage.open(key).orElseThrow(() -> new ResourceNotFoundException(missing));
        try {
            return new PhotoFile(in, storage.contentType(key).orElse("application/octet-stream"));
        } catch (RuntimeException e) {
            in.close();
            throw e;
        }
    }

    @Transactional(readOnly = true)
    public List<ProjectPhotoResponse> list(UUID projectId, UUID ownerId) {
        requirePhotos(projectId, ownerId);
        List<ProjectPhoto> photos = photoRepository.findByProjectIdOrderByCreatedAtDesc(projectId);
        // One query for the gallery's markups (V233), not one per photo.
        Map<UUID, PhotoMarkup> markups = photos.isEmpty() ? Map.of()
                : markupRepository.findByPhotoIdIn(photos.stream().map(ProjectPhoto::getId).toList()).stream()
                        .collect(Collectors.toMap(PhotoMarkup::getPhotoId, Function.identity()));
        return photos.stream()
                .map(p -> ProjectPhotoResponse.from(p, markups.get(p.getId())))
                .toList();
    }

    /**
     * Not {@code @Transactional}: the upload to storage is a network round trip, and the cap below takes
     * the master's row {@code FOR UPDATE}. Held together, one master's batch of photos made every other
     * request on that row wait with a connection in hand (review B-121).
     */
    public ProjectPhotoResponse upload(UUID projectId, UUID ownerId, MultipartFile file,
                                       PhotoSource source, String caption, UUID estimateId,
                                       String folder) throws IOException {
        return upload(projectId, ownerId, file, source, caption, estimateId, folder, null);
    }

    /**
     * As above, with the id the PHONE gave the photo ({@code X-Entity-Uuid}) — how a photo taken with no
     * signal is queued (O6): the app knows its id before the server does, so a markup drawn on it offline
     * can wait in the same queue behind it. A replay of a photo that already landed answers with that
     * photo instead of storing a second one; the same id on another object is a neutral 404.
     */
    public ProjectPhotoResponse upload(UUID projectId, UUID ownerId, MultipartFile file,
                                       PhotoSource source, String caption, UUID estimateId,
                                       String folder, UUID requestedId) throws IOException {
        requirePhotos(projectId, ownerId);
        Optional<ProjectPhotoResponse> landed = landed(projectId, requestedId);
        if (landed.isPresent()) {
            return landed.get();
        }
        // Per-object cap (progress vs receipt have separate budgets); FREE < PRO. Asked here so a
        // full object does not spend an upload, and again below, where the answer can be relied on.
        limitService.requireCanAddPhoto(ownerId, projectId, source);
        if (file == null || file.isEmpty()) {
            throw new UnsupportedMediaTypeException("error.upload.empty");
        }
        byte[] content = file.getBytes();
        if (content.length < 4) {
            throw new UnsupportedMediaTypeException("error.upload.empty");
        }
        if (content.length > MAX_PHOTO_BYTES) {
            throw new UnsupportedMediaTypeException("error.upload.too-large");
        }
        byte[] header = Arrays.copyOf(content, Math.min(HEADER_PEEK_BYTES, content.length));
        ImageKind kind = ImageContentTypeDetector.detect(header);
        ImageBounds.require(content);

        // A receipt photo is always private and linked to its estimate (snapshot the name so
        // the label survives the estimate's deletion); a manual photo starts private.
        String estimateName = null;
        UUID linkedEstimateId = null;
        if (source == PhotoSource.RECEIPT && estimateId != null) {
            EstimateResponse estimate = estimateService.get(estimateId, ownerId);
            if (!estimate.projectId().equals(projectId)) {
                throw new AccessDeniedException("Estimate does not belong to project " + projectId);
            }
            linkedEstimateId = estimateId;
            estimateName = estimate.name();
        }

        StoredObject stored = storage.store(
                new ByteArrayInputStream(content), content.length,
                PHOTO_PREFIX, kind.extension, kind.contentType);

        UUID estimateLink = linkedEstimateId;
        String estimateLabel = estimateName;
        // A failing row save after the store leaves a blob nothing points at (review B-48) — the
        // photo cap, an invalid folder name, a connection dropping. Nothing can find the key
        // afterwards, so it is dropped here, on a commit failure too (B-111).
        try {
            return Transactions.write(transactionManager, () -> {
                limitService.requireCanAddPhoto(ownerId, projectId, source);
                ProjectPhoto photo = photoRepository.save(ProjectPhoto.builder()
                        .id(requestedId)
                        .projectId(projectId)
                        .storageKey(stored.key())
                        .source(source)
                        .visibility(PhotoVisibility.PRIVATE)
                        .caption(blankToNull(caption))
                        .estimateId(estimateLink)
                        .estimateNameSnapshot(estimateLabel)
                        // Folder routing (photo-folders): an upload made from INSIDE a folder says so,
                        // and that wins. With nothing said, receipts from ANY flow land in «Чеки» and
                        // everything else in «Інше» (null) — no photo is left outside a folder.
                        .folder(resolveUploadFolder(projectId, source, folder))
                        .build());
                return ProjectPhotoResponse.from(photo);
            });
        } catch (RuntimeException e) {
            cleanup.afterCommit(stored.key());
            // Two replays of one queued photo raced; the other one landed it.
            return landed(projectId, requestedId).orElseThrow(() -> e);
        }
    }

    /** The photo a client-chosen id already names on this object, read in its own short transaction. */
    private Optional<ProjectPhotoResponse> landed(UUID projectId, UUID requestedId) {
        if (requestedId == null) {
            return Optional.empty();
        }
        return Transactions.read(transactionManager, () -> photoRepository.findById(requestedId).map(p -> {
            if (!p.getProjectId().equals(projectId)) {
                throw new ResourceNotFoundException("Photo not found: " + requestedId);
            }
            return withMarkup(p);
        }));
    }

    /**
     * Where an upload lands. {@code null} (the param absent) = "nothing said" → the source's own
     * default folder; anything else is an explicit target, blank included ("" = «Інше»), so the
     * Фото tab can upload straight into the folder the master is standing in.
     */
    private String resolveUploadFolder(UUID projectId, PhotoSource source, String requested) {
        if (requested == null) {
            return source == PhotoSource.RECEIPT ? ProjectPhoto.FOLDER_RECEIPTS : null;
        }
        return canonicalFolder(projectId, normalizeFolder(requested));
    }

    /**
     * Move a photo between the Фото tab's folders (photo-folders): the reserved
     * {@link ProjectPhoto#FOLDER_RECEIPTS} = «Чеки», null/blank = «Інше», anything else = a
     * master-invented name (created simply by being used). Internal organization only — the
     * client portal never sees folders.
     */
    @Transactional
    public ProjectPhotoResponse setFolder(UUID projectId, UUID photoId, UUID ownerId, String folder) {
        requirePhotosWritable(projectId, ownerId);
        ProjectPhoto photo = loadPhoto(projectId, photoId);
        photo.setFolder(canonicalFolder(projectId, normalizeFolder(folder)));
        return withMarkup(photo);
    }

    /** The object's CUSTOM folders (persisted so empty ones survive); the two defaults —
     *  «Чеки»/«Інше» — are virtual and rendered by the PWA unconditionally. */
    @Transactional(readOnly = true)
    public List<ProjectPhotoFolderResponse> listFolders(UUID projectId, UUID ownerId) {
        requirePhotos(projectId, ownerId);
        return folderRepository.findByProjectIdOrderByCreatedAtAsc(projectId).stream()
                .map(f -> new ProjectPhotoFolderResponse(f.getId(), f.getName()))
                .toList();
    }

    /** Create an EMPTY folder ahead of its photos (master decision). Idempotent on the name. */
    @Transactional
    public ProjectPhotoFolderResponse createFolder(UUID projectId, UUID ownerId, String name) {
        requirePhotosWritable(projectId, ownerId);
        String value = normalizeFolder(name);
        if (value == null || ProjectPhoto.FOLDER_RECEIPTS.equals(value)) {
            throw new PhotoFolderValidationException("error.photos.folder-name-invalid");
        }
        ProjectPhotoFolder folder = ensureFolderExists(projectId, value);
        return new ProjectPhotoFolderResponse(folder.getId(), folder.getName());
    }

    /** Delete a custom folder — only while EMPTY: photos reference folders by name, and a delete
     *  must never silently re-file someone's photos. */
    @Transactional
    public void deleteFolder(UUID projectId, UUID folderId, UUID ownerId) {
        requirePhotosWritable(projectId, ownerId);
        ProjectPhotoFolder folder = folderRepository.findByIdAndProjectId(folderId, projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Folder not found: " + folderId));
        if (photoRepository.existsByProjectIdAndFolderIgnoreCase(projectId, folder.getName())) {
            throw new PhotoFolderInUseException("error.photos.folder-not-empty");
        }
        folderRepository.delete(folder);
    }

    /**
     * The folder name a photo is actually filed under. A name that already exists — in ANY case —
     * answers with the spelling that folder already has, so «фасад» typed after «Фасад» was made
     * files the photo into «Фасад» instead of minting a twin the master then has to reconcile.
     * The reserved «Чеки» and «Інше» (null) have no row and pass straight through.
     */
    private String canonicalFolder(UUID projectId, String value) {
        if (value == null || ProjectPhoto.FOLDER_RECEIPTS.equals(value)) {
            return value;
        }
        return ensureFolderExists(projectId, value).getName();
    }

    /** Idempotent on the name, case-insensitively — the identity V133's unique index enforces. A
     *  genuinely new name is stored with the master's own capitalisation and keeps it. */
    private ProjectPhotoFolder ensureFolderExists(UUID projectId, String name) {
        return folderRepository.findByProjectIdAndNameIgnoreCase(projectId, name)
                .orElseGet(() -> folderRepository.save(ProjectPhotoFolder.builder()
                        .projectId(projectId).name(name).build()));
    }

    /** Trim; blank → null («Інше»); the localized default names map onto the system values so a
     *  master typing «Чеки»/«Інше» by hand cannot create a confusing twin folder. */
    private static String normalizeFolder(String folder) {
        String value = blankToNull(folder);
        if (value == null) {
            return null;
        }
        if (value.length() > 100) {
            throw new PhotoFolderValidationException("error.photos.folder-too-long");
        }
        if (value.equalsIgnoreCase(ProjectPhoto.FOLDER_RECEIPTS) || matchesAlias(value, ProjectPhoto.RECEIPTS_FOLDER_ALIASES)) {
            return ProjectPhoto.FOLDER_RECEIPTS;
        }
        if (matchesAlias(value, ProjectPhoto.DEFAULT_FOLDER_ALIASES)) {
            return null;
        }
        return value;
    }

    private static boolean matchesAlias(String value, List<String> aliases) {
        return aliases.stream().anyMatch(a -> a.equalsIgnoreCase(value));
    }

    /**
     * File an act receipt's photo into the Фото tab as its own copy («Чеки» folder) — the act keeps
     * ITS copy untouched, so deleting this one can never change a signed act (frozen-copy rule).
     * <p>REQUIRES_NEW on purpose: the caller (an act receipt add) is mid-transaction, and a failed
     * repository write inside a JOINED transaction poisons that persistence context — the copy is a
     * convenience, it must never cost the master the receipt. The caller swallows what escapes.</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveReceiptCopy(UUID projectId, UUID ownerId, byte[] content, ImageKind kind,
                                String caption) throws IOException {
        // The same gate every other photo write goes through (B-29). Harmless today — FREE already
        // has the feature — but this is the one door that wrote into the gallery without asking,
        // and a plan change would have made it the one door that leaks it.
        requirePhotos(projectId, ownerId);
        limitService.requireCanAddPhoto(ownerId, projectId, PhotoSource.RECEIPT);
        StoredObject stored = storage.store(
                new ByteArrayInputStream(content), content.length,
                PHOTO_PREFIX, kind.extension, kind.contentType);
        cleanup.onRollback(stored.key()); // a rollback, at the save OR at commit, drops it (B-111)
        try {
            photoRepository.save(ProjectPhoto.builder()
                    .projectId(projectId)
                    .storageKey(stored.key())
                    .source(PhotoSource.RECEIPT)
                    .visibility(PhotoVisibility.PRIVATE)
                    .caption(blankToNull(caption))
                    .folder(ProjectPhoto.FOLDER_RECEIPTS)
                    .build());
        } catch (RuntimeException e) {
            cleanup.afterCommit(stored.key()); // review B-48, same rule as the upload above
            throw e;
        }
    }

    /**
     * Show / hide a photo from the client portal — RECEIPT and MANUAL alike (payments-economy-
     * portal iteration: sharing a receipt is a deliberate master action, "show the client proof
     * of what was bought", the same trust/transparency reasoning as sharing a progress photo).
     */
    @Transactional
    public ProjectPhotoResponse setVisibility(UUID projectId, UUID photoId, UUID ownerId,
                                              PhotoVisibility visibility) {
        requirePhotos(projectId, ownerId);
        ProjectPhoto photo = loadPhoto(projectId, photoId);
        photo.setVisibility(visibility);
        return withMarkup(photo);
    }

    @Transactional
    public void delete(UUID projectId, UUID photoId, UUID ownerId) {
        requirePhotosWritable(projectId, ownerId);
        ProjectPhoto photo = loadPhoto(projectId, photoId);
        // Its markup goes with it by the FK cascade; the composite file is read BEFORE that (V233).
        String composite = markupRepository.findByPhotoId(photo.getId()).map(PhotoMarkup::getCompositeKey).orElse(null);
        photoRepository.delete(photo);
        // The file goes AFTER the row, never before it (B-25).
        cleanup.afterCommit(photo.getStorageKey());
        if (composite != null) {
            cleanup.afterCommit(composite);
        }
    }

    /** Read a photo for the authenticated owner (any visibility). */
    public PhotoFile readOwnedFile(UUID projectId, UUID photoId, UUID ownerId) throws IOException {
        String key = Transactions.read(transactionManager, () -> {
            requirePhotos(projectId, ownerId);
            return loadPhoto(projectId, photoId).getStorageKey();
        });
        return open(storage, key, "Photo file not found");
    }

    /**
     * Read a SHARED photo of a project for the public portal. The caller (portal) has already
     * validated the share token maps to this project; here we only serve photos that are
     * actually SHARED (never a private / receipt photo). Missing / private → 404.
     * <p>A photo with a markup (V233) is served as its COMPOSITE — the picture the master drew on is
     * what he shows; the original stays his. One door for every client surface: the portal, the
     * single-estimate page, the economy page, the previews and the photos link all read through here.</p>
     */
    public PhotoFile readSharedFile(UUID projectId, UUID photoId) throws IOException {
        String key = Transactions.read(transactionManager, () -> {
            ProjectPhoto photo = loadPhoto(projectId, photoId);
            if (photo.getVisibility() != PhotoVisibility.SHARED) {
                throw new ResourceNotFoundException("Photo not found");
            }
            return clientKey(photo);
        });
        return open(storage, key, "Photo file not found");
    }

    /**
     * The object's SHARED photos that belong to the OBJECT — the client page's «Фото об'єкта». A photo
     * linked to an estimate (a receipt parsed into it) is not one of them: it shows under that estimate
     * only ({@link #sharedEstimatePhotos}). Owner, 2026-11-26: a receipt shared for estimate A showed on
     * estimate B's page too.
     */
    @Transactional(readOnly = true)
    public List<ProjectPhoto> sharedPhotos(UUID projectId) {
        return photoRepository.findByProjectIdAndVisibilityOrderByCreatedAtDesc(projectId, PhotoVisibility.SHARED)
                .stream()
                .filter(p -> p.getEstimateId() == null && p.getEstimateNameSnapshot() == null)
                .toList();
    }

    /**
     * The SHARED photos linked to a live estimate of the object, for the client page to show under that
     * estimate. A photo whose estimate was deleted (the link went NULL, the name snapshot stayed) is in
     * neither list: nothing on the client's page says what it belonged to (owner, 2026-11-26).
     */
    @Transactional(readOnly = true)
    public List<ProjectPhoto> sharedEstimatePhotos(UUID projectId) {
        return photoRepository.findByProjectIdAndVisibilityOrderByCreatedAtDesc(projectId, PhotoVisibility.SHARED)
                .stream()
                .filter(p -> p.getEstimateId() != null)
                .toList();
    }

    /** The file a client is given for this photo: its markup's composite when there is one (V233). */
    public String clientKey(ProjectPhoto photo) {
        return markupRepository.findByPhotoId(photo.getId())
                .map(PhotoMarkup::getCompositeKey)
                .orElse(photo.getStorageKey());
    }

    /**
     * A cache-bust stamp per photo for the client's doors: when its markup was last written, in epoch
     * millis; a photo without markup has none. The public photo door is cached for 10 minutes, so the
     * client's URL has to change with the markup, or a corrected figure reaches him 10 minutes late.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Long> markupStamps(Collection<ProjectPhoto> photos) {
        if (photos.isEmpty()) {
            return Map.of();
        }
        return markupRepository.findByPhotoIdIn(photos.stream().map(ProjectPhoto::getId).toList()).stream()
                .collect(Collectors.toMap(PhotoMarkup::getPhotoId, m -> m.getUpdatedAt().toEpochMilli()));
    }

    // ---- helpers --------------------------------------------------------------

    private ProjectPhotoResponse withMarkup(ProjectPhoto photo) {
        return ProjectPhotoResponse.from(photo, markupRepository.findByPhotoId(photo.getId()).orElse(null));
    }

    private void requirePhotos(UUID projectId, UUID ownerId) {
        featureGuard.requireFeature(loadUser(ownerId), Feature.PHOTO_REPORTS);
        projectService.loadOwned(projectId, ownerId); // 403 on a foreign object, 404 if unknown
    }

    /** {@link #requirePhotos} for re-filing or removing photos: a read-only object keeps them as they
     *  are (iteration-read-only-objects). Showing one to the client stays open — that is sharing. */
    private void requirePhotosWritable(UUID projectId, UUID ownerId) {
        featureGuard.requireFeature(loadUser(ownerId), Feature.PHOTO_REPORTS);
        projectService.loadWritable(projectId, ownerId);
    }

    private ProjectPhoto loadPhoto(UUID projectId, UUID photoId) {
        return photoRepository.findByIdAndProjectId(photoId, projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Photo not found: " + photoId));
    }

    private User loadUser(UUID ownerId) {
        return userRepository.findById(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + ownerId));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
