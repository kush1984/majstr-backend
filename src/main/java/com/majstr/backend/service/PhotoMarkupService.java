package com.majstr.backend.service;

import com.majstr.backend.feature.PhotoMarkupAccess;

import com.majstr.backend.dto.PhotoMarkupResponse;
import com.majstr.backend.entity.PhotoMarkup;
import com.majstr.backend.entity.ProjectPhoto;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.BetaFeatureException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.repository.PhotoMarkupRepository;
import com.majstr.backend.repository.ProjectPhotoRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.ImageContentTypeDetector.ImageKind;
import com.majstr.backend.storage.StorageService;
import com.majstr.backend.storage.StoredObject;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * «Розмітка на фото» (V233, iteration-photo-markup): the vector layer over an object photo and the
 * composite the PWA rendered from it.
 *
 * <ul>
 *   <li>The photo is never changed; the composite is a second file beside it, and is what a client
 *       sees in its place (portal, photos link, PDF — {@link ProjectPhotoService#readSharedFile}).</li>
 *   <li>The layer's MEANING is the app's ({@code markupModel.ts}). Here only its outer shape and size are
 *       checked, so a newer app can add an element without a backend release.</li>
 *   <li>Writes are a beta: {@code users.beta_photo_markup}, switched on by the admin. Reads of his own
 *       markup and of a shared composite are not — a markup made in the beta keeps showing after it.</li>
 *   <li>Storage outside any transaction; the old composite goes after the commit, the new one on any
 *       failure (review B-48 / B-121 shape, as {@link ProjectPhotoService#upload}).</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class PhotoMarkupService {

    private static final String COMPOSITE_PREFIX = "photo-markup";
    /** Mirrors {@code photo_markup_layer_size_check}. */
    static final int MAX_LAYER_CHARS = 262_144;
    static final int MAX_ITEMS = 300;
    private static final int MAX_SIDE_PX = 20_000;
    private static final long MAX_COMPOSITE_BYTES = 8L * 1024 * 1024;

    private final PhotoMarkupRepository markupRepository;
    private final ProjectPhotoRepository photoRepository;
    private final ProjectService projectService;
    private final UserRepository userRepository;
    private final FeatureGuard featureGuard;
    private final StorageService storage;
    private final StorageCleanup cleanup;
    private final PlatformTransactionManager transactionManager;
    private final ObjectMapper objectMapper;

    /** His markup of this photo, or empty when there is none yet. */
    public Optional<PhotoMarkupResponse> get(UUID projectId, UUID photoId, UUID ownerId) {
        return Transactions.read(transactionManager, () -> {
            requirePhotos(projectId, ownerId);
            ProjectPhoto photo = loadPhoto(projectId, photoId);
            return markupRepository.findByPhotoId(photo.getId())
                    .map(m -> PhotoMarkupResponse.from(projectId, m, readLayer(m.getLayer())));
        });
    }

    /**
     * Create or replace the markup — the layer and the composite drawn from it travel together, so the
     * client never sees a picture that disagrees with the layer. Last write wins: one master, one photo;
     * an offline replay of an older edit is his own older edit.
     */
    public PhotoMarkupResponse save(UUID projectId, UUID photoId, UUID ownerId, String layer,
                                    boolean hiddenWorks, MultipartFile composite) throws IOException {
        Transactions.read(transactionManager, () -> {
            requireBeta(ownerId);
            requireWritable(projectId, ownerId);
            return loadPhoto(projectId, photoId);
        });
        JsonNode parsed = validateLayer(layer);
        byte[] content = compositeBytes(composite);

        StoredObject stored = storage.store(new ByteArrayInputStream(content), content.length,
                COMPOSITE_PREFIX, ImageKind.JPEG.extension, ImageKind.JPEG.contentType);
        try {
            return writeOnce(projectId, photoId, layer, hiddenWorks, parsed, stored);
        } catch (DataIntegrityViolationException | OptimisticLockingFailureException race) {
            // Two saves of one photo at once (the queue replaying while he saves online, two tabs):
            // the other one inserted the row first, or moved its version. Once more, on top of it.
            try {
                return writeOnce(projectId, photoId, layer, hiddenWorks, parsed, stored);
            } catch (RuntimeException e) {
                cleanup.afterCommit(stored.key());
                throw e;
            }
        } catch (RuntimeException e) {
            cleanup.afterCommit(stored.key());
            throw e;
        }
    }

    private PhotoMarkupResponse writeOnce(UUID projectId, UUID photoId, String layer, boolean hiddenWorks,
                                          JsonNode parsed, StoredObject stored) {
        return Transactions.write(transactionManager, () -> {
            ProjectPhoto photo = loadPhoto(projectId, photoId);
            PhotoMarkup markup = markupRepository.findByPhotoId(photo.getId())
                    .orElseGet(() -> PhotoMarkup.builder().photoId(photo.getId()).build());
            String previous = markup.getCompositeKey();
            markup.setLayer(layer);
            markup.setHiddenWorks(hiddenWorks);
            markup.setCompositeKey(stored.key());
            PhotoMarkup saved = markupRepository.save(markup);
            if (previous != null) {
                cleanup.afterCommit(previous); // the old picture goes AFTER the row points away
            }
            return PhotoMarkupResponse.from(projectId, saved, parsed);
        });
    }

    /** Take the markup off — the photo is as it was, and the client sees the photo again. Idempotent. */
    public void delete(UUID projectId, UUID photoId, UUID ownerId) {
        Transactions.write(transactionManager, () -> {
            requireBeta(ownerId);
            requireWritable(projectId, ownerId);
            ProjectPhoto photo = loadPhoto(projectId, photoId);
            markupRepository.findByPhotoId(photo.getId()).ifPresent(m -> {
                markupRepository.delete(m);
                if (m.getCompositeKey() != null) {
                    cleanup.afterCommit(m.getCompositeKey()); // after the row (B-25)
                }
            });
            return null;
        });
    }

    /** The composite for the owner — what «Поділитися» sends. */
    public ProjectPhotoService.PhotoFile readComposite(UUID projectId, UUID photoId, UUID ownerId) throws IOException {
        String key = Transactions.read(transactionManager, () -> {
            requirePhotos(projectId, ownerId);
            ProjectPhoto photo = loadPhoto(projectId, photoId);
            return markupRepository.findByPhotoId(photo.getId())
                    .map(PhotoMarkup::getCompositeKey)
                    .orElseThrow(() -> new ResourceNotFoundException("No markup on photo " + photoId));
        });
        return ProjectPhotoService.open(storage, key, "Markup composite not found");
    }

    /** Markups of these photos, by photo id — one query for a whole gallery. */
    public Map<UUID, PhotoMarkup> byPhotoIds(Collection<UUID> photoIds) {
        if (photoIds.isEmpty()) {
            return Map.of();
        }
        return markupRepository.findByPhotoIdIn(photoIds).stream()
                .collect(Collectors.toMap(PhotoMarkup::getPhotoId, Function.identity()));
    }

    // ---- validation -----------------------------------------------------------

    /** The outer shape the app's {@code parseLayer} relies on; the elements themselves are the app's. */
    JsonNode validateLayer(String layer) {
        if (layer == null || layer.isBlank()) {
            throw BetaFeatureException.invalid("error.markup.layer-invalid");
        }
        if (layer.length() > MAX_LAYER_CHARS) {
            throw BetaFeatureException.invalid("error.markup.layer-too-large");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(layer);
        } catch (JacksonException e) {
            throw BetaFeatureException.invalid("error.markup.layer-invalid");
        }
        if (root == null || !root.isObject()
                || !root.path("v").isIntegralNumber() || root.path("v").asInt() < 1
                || !isSide(root.path("w")) || !isSide(root.path("h"))
                || !root.path("items").isArray()) {
            throw BetaFeatureException.invalid("error.markup.layer-invalid");
        }
        if (root.path("items").size() > MAX_ITEMS) {
            throw BetaFeatureException.invalid("error.markup.layer-too-large");
        }
        return root;
    }

    private static boolean isSide(JsonNode n) {
        return n.isNumber() && n.asDouble() > 0 && n.asDouble() <= MAX_SIDE_PX;
    }

    private static byte[] compositeBytes(MultipartFile composite) throws IOException {
        if (composite == null || composite.isEmpty() || composite.getSize() > MAX_COMPOSITE_BYTES) {
            throw BetaFeatureException.invalid("error.markup.composite-invalid");
        }
        byte[] content = composite.getBytes();
        byte[] header = Arrays.copyOf(content, Math.min(16, content.length));
        // The app renders a JPEG; anything else is not its composite.
        if (ImageContentTypeDetector.tryDetect(header).orElse(null) != ImageKind.JPEG) {
            throw BetaFeatureException.invalid("error.markup.composite-invalid");
        }
        ImageBounds.require(content);
        return content;
    }

    private JsonNode readLayer(String layer) {
        try {
            return objectMapper.readTree(layer);
        } catch (JacksonException e) {
            return objectMapper.nullNode();
        }
    }

    // ---- guards ---------------------------------------------------------------

    private void requireBeta(UUID ownerId) {
        if (!PhotoMarkupAccess.allowed(loadUser(ownerId))) {
            throw BetaFeatureException.notEnabled();
        }
    }

    private void requirePhotos(UUID projectId, UUID ownerId) {
        featureGuard.requireFeature(loadUser(ownerId), Feature.PHOTO_REPORTS);
        projectService.loadOwned(projectId, ownerId);
    }

    /** Drawing on a photo is content: a read-only object keeps its photos as they are. */
    private void requireWritable(UUID projectId, UUID ownerId) {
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
}
