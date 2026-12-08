package com.majstr.backend.dto;

import java.util.UUID;

/**
 * One photo going with an act (V234), as the client is shown it: for an open act the photo as it is now
 * (its markup's composite when drawn on), for a signed act the copy its signature kept.
 *
 * @param fileUrl the master's own door to the picture, with a {@code ?v=} that changes with it
 */
public record WorkActPhotoResponse(UUID photoId, String caption, boolean hiddenWorks, String fileUrl) {
}
