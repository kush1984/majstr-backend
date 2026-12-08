package com.majstr.backend.service;

import com.majstr.backend.dto.WorkActPhotoResponse;
import com.majstr.backend.dto.WorkActPhotosRequest;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActPhoto;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.ProjectPhotoRepository;
import com.majstr.backend.repository.WorkActPhotoRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/**
 * «Фото до акта» (V234), the master's side: which object photos go with an act. Above all the
 * «Приховані роботи» ones — the client accepts the work together with what was closed in the wall.
 * The list is the act's content: writes need an unsigned act on a writable object and move the act's
 * version, so a client reading the act while it changes is asked to read it again (B-60/B-61).
 */
@Service
@RequiredArgsConstructor
public class WorkActPhotoService {

    private final WorkActService actService;
    private final WorkActPhotoRepository linkRepository;
    private final ProjectPhotoRepository photoRepository;
    private final ActPhotos actPhotos;
    private final PlatformTransactionManager transactionManager;

    @Transactional(readOnly = true)
    public List<WorkActPhotoResponse> list(UUID actId, UUID ownerId) {
        WorkAct act = actService.loadOwned(actId, ownerId);
        return responses(actId, actPhotos.of(act));
    }

    @Transactional
    public List<WorkActPhotoResponse> replace(UUID actId, WorkActPhotosRequest req, UUID ownerId) {
        WorkAct act = WorkActService.requireNotSigned(actService.loadOwnedForUpdate(actId, ownerId));
        UUID projectId = act.getProject().getId();
        List<UUID> ids = req.photoIds().stream().distinct().toList();
        for (UUID id : ids) {
            // Another object's photo is not his to put here — the same neutral 404 as a missing one.
            photoRepository.findByIdAndProjectId(id, projectId)
                    .orElseThrow(() -> new ResourceNotFoundException("Photo not found: " + id));
        }
        linkRepository.deleteByWorkActId(actId);
        int sort = 0;
        for (UUID id : ids) {
            linkRepository.save(WorkActPhoto.builder()
                    .id(UUID.randomUUID()).workActId(actId).photoId(id).sortOrder(sort++).build());
        }
        WorkActService.touch(act); // the photos are part of the document the client signs
        return responses(actId, actPhotos.live(actId));
    }

    /** The master's own door to one of the act's pictures; the file is read with no transaction open. */
    public ProjectPhotoService.PhotoFile readOwnedFile(UUID actId, UUID photoId, UUID ownerId) throws IOException {
        ActPhotos.Photo photo = Transactions.read(transactionManager, () ->
                actPhotos.of(actService.loadOwned(actId, ownerId)).stream()
                        .filter(p -> p.photoId().equals(photoId))
                        .findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Photo not found: " + photoId)));
        return actPhotos.open(photo);
    }

    private static List<WorkActPhotoResponse> responses(UUID actId, List<ActPhotos.Photo> photos) {
        return photos.stream()
                .map(p -> new WorkActPhotoResponse(p.photoId(), p.caption(), p.hiddenWorks(),
                        "/api/acts/" + actId + "/photos/" + p.photoId() + "/file"
                                + (p.stamp() == null ? "" : "?v=" + p.stamp())))
                .toList();
    }
}
