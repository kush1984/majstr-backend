package com.majstr.backend.dto;

import com.majstr.backend.entity.PhotoMarkup;
import com.majstr.backend.entity.PhotoSource;
import com.majstr.backend.entity.PhotoVisibility;
import com.majstr.backend.entity.ProjectPhoto;

import java.time.Instant;
import java.util.UUID;

/**
 * An object photo for the owner's «Фото» tab. {@code fileUrl} points at the
 * authenticated stream ({@code /api/projects/{projectId}/photos/{id}/file}) — the
 * opaque storage key is never exposed. {@code estimateName} is the snapshot label for
 * a receipt photo (survives the estimate's deletion). {@code markupUrl} is set when the photo carries a
 * markup (V233): the composite the client sees in its place; the tab shows it too.
 */
public record ProjectPhotoResponse(
        UUID id,
        PhotoSource source,
        PhotoVisibility visibility,
        String caption,
        UUID estimateId,
        String estimateName,
        /** «Чеки» = the reserved RECEIPTS value, «Інше» = null, anything else = a custom folder. */
        String folder,
        String fileUrl,
        Instant createdAt,
        String markupUrl,
        boolean hiddenWorks
) {
    public static ProjectPhotoResponse from(ProjectPhoto p) {
        return from(p, null);
    }

    public static ProjectPhotoResponse from(ProjectPhoto p, PhotoMarkup markup) {
        String base = "/api/projects/" + p.getProjectId() + "/photos/" + p.getId();
        boolean drawn = markup != null && markup.getCompositeKey() != null;
        return new ProjectPhotoResponse(
                p.getId(),
                p.getSource(),
                p.getVisibility(),
                p.getCaption(),
                p.getEstimateId(),
                p.getEstimateNameSnapshot(),
                p.getFolder(),
                base + "/file",
                p.getCreatedAt(),
                // The version busts the 10-minute private cache: an edited markup shows at once.
                drawn ? base + "/markup/composite?v=" + markup.getVersion() : null,
                markup != null && markup.isHiddenWorks()
        );
    }
}
