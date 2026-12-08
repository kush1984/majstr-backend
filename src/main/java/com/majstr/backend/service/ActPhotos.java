package com.majstr.backend.service;

import com.majstr.backend.entity.PhotoMarkup;
import com.majstr.backend.entity.ProjectPhoto;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActPhoto;
import com.majstr.backend.repository.PhotoMarkupRepository;
import com.majstr.backend.repository.ProjectPhotoRepository;
import com.majstr.backend.repository.WorkActPhotoRepository;
import com.majstr.backend.storage.StorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * «Фото до акта» (V234) as every reader of an act sees them — the master's editor, the client's page,
 * the PDF and the signature. One rule for all of them: a SIGNED act shows the copies its signature
 * froze ({@link SignedSnapshot.ActPhoto}); any other act shows its linked photos as they are now, each
 * as the client is shown it — the markup's composite when there is one ({@link ProjectPhotoService#clientKey}).
 *
 * <p>Reads only, and no dependency on the act services, so the act's own services can use it.</p>
 */
@Component
@RequiredArgsConstructor
public class ActPhotos {

    private final WorkActPhotoRepository linkRepository;
    private final ProjectPhotoRepository photoRepository;
    private final PhotoMarkupRepository markupRepository;
    private final SignedDocumentService signedDocuments;
    private final StorageService storage;

    /**
     * One photo of an act. {@code storageKey} is the file to serve; {@code stamp} changes whenever that
     * file does (the URL's {@code ?v=}, since every photo door is cached for 10 minutes).
     */
    public record Photo(UUID photoId, String caption, boolean hiddenWorks, String storageKey, String stamp) {
        public WorkActPdfService.PhotoRow row() {
            return new WorkActPdfService.PhotoRow(caption, storageKey, hiddenWorks);
        }
    }

    /** The act's photos in the master's order: the signed copies, or the live photos. */
    public List<Photo> of(WorkAct act) {
        Optional<SignedDocumentService.FrozenAct> frozen = signedDocuments.act(act);
        return frozen.isPresent() ? frozen(frozen.get()) : live(act.getId());
    }

    /** A signed act's photos: its signature's own copies. */
    public static List<Photo> frozen(SignedDocumentService.FrozenAct act) {
        return act.photos().stream()
                .map(p -> new Photo(p.photoId(), p.caption(), p.hiddenWorks(), p.storageKey(),
                        p.sha256().substring(0, 12)))
                .toList();
    }

    /** The file behind one of {@link #of}'s photos. */
    public ProjectPhotoService.PhotoFile open(Photo photo) throws IOException {
        return ProjectPhotoService.open(storage, photo.storageKey(), "Photo file not found");
    }

    /** The linked photos as they are now — what an unsigned act shows and what a signature copies. */
    public List<Photo> live(UUID actId) {
        List<WorkActPhoto> links = linkRepository.findByWorkActIdOrderBySortOrderAsc(actId);
        if (links.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = links.stream().map(WorkActPhoto::getPhotoId).toList();
        Map<UUID, ProjectPhoto> photos = photoRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(ProjectPhoto::getId, Function.identity()));
        Map<UUID, PhotoMarkup> markups = markupRepository.findByPhotoIdIn(ids).stream()
                .collect(Collectors.toMap(PhotoMarkup::getPhotoId, Function.identity()));
        return links.stream()
                .map(l -> {
                    ProjectPhoto p = photos.get(l.getPhotoId());
                    if (p == null) {
                        return null;
                    }
                    PhotoMarkup m = markups.get(p.getId());
                    boolean drawn = m != null && m.getCompositeKey() != null;
                    return new Photo(p.getId(), p.getCaption(), m != null && m.isHiddenWorks(),
                            drawn ? m.getCompositeKey() : p.getStorageKey(),
                            drawn ? Long.toString(m.getUpdatedAt().toEpochMilli()) : null);
                })
                .filter(Objects::nonNull)
                .toList();
    }

    /** What a signature copies. */
    public List<SignedDocumentService.PhotoSource> sources(UUID actId) {
        return live(actId).stream()
                .map(p -> new SignedDocumentService.PhotoSource(p.photoId(), p.caption(), p.hiddenWorks(), p.storageKey()))
                .toList();
    }

    /** The PDF appendix rows for an unsigned act (a signed one prints from its snapshot). */
    public List<WorkActPdfService.PhotoRow> rows(UUID actId) {
        return live(actId).stream().map(Photo::row).toList();
    }
}
