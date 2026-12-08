package com.majstr.backend.dto;

import com.majstr.backend.entity.PhotoMarkup;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * A photo's markup for its owner (V233): the layer as the app sent it, and where its composite is.
 * {@code compositeUrl} is the authenticated owner stream — the storage key never leaves.
 */
public record PhotoMarkupResponse(
        UUID photoId,
        JsonNode layer,
        boolean hiddenWorks,
        String compositeUrl,
        Long version,
        Instant updatedAt
) {
    public static PhotoMarkupResponse from(UUID projectId, PhotoMarkup m, JsonNode layer) {
        return new PhotoMarkupResponse(
                m.getPhotoId(),
                layer,
                m.isHiddenWorks(),
                m.getCompositeKey() == null ? null
                        : "/api/projects/" + projectId + "/photos/" + m.getPhotoId() + "/markup/composite?v=" + m.getVersion(),
                m.getVersion(),
                m.getUpdatedAt());
    }
}
