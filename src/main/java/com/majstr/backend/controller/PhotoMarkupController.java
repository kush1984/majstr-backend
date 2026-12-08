package com.majstr.backend.controller;

import com.majstr.backend.dto.PhotoMarkupResponse;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.PhotoMarkupService;
import com.majstr.backend.service.ProjectPhotoService.PhotoFile;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

/**
 * «Розмітка на фото» (V233, iteration-photo-markup) — the owner's doors. The client never comes here:
 * a shared photo with a markup is served as its composite through the photo's own public door.
 */
@RestController
@RequestMapping("/api/projects/{projectId}/photos/{photoId}/markup")
@RequiredArgsConstructor
@Tag(name = "Photo markup", description = "Dimensions, openings and points drawn over an object photo (beta)")
@SecurityRequirement(name = "bearer-jwt")
public class PhotoMarkupController {

    private final PhotoMarkupService markupService;

    @Operation(summary = "The photo's markup (204 when there is none)")
    @GetMapping
    public ResponseEntity<PhotoMarkupResponse> get(@PathVariable UUID projectId,
                                                   @PathVariable UUID photoId,
                                                   @AuthenticationPrincipal UserPrincipal principal) {
        return markupService.get(projectId, photoId, principal.id())
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** Multipart: {@code layer} (the JSON document), {@code hiddenWorks}, {@code composite} (JPEG). */
    @Operation(summary = "Create or replace the markup and its composite (beta)")
    @PutMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public PhotoMarkupResponse save(@PathVariable UUID projectId,
                                    @PathVariable UUID photoId,
                                    @RequestParam("layer") String layer,
                                    @RequestParam(value = "hiddenWorks", defaultValue = "false") boolean hiddenWorks,
                                    @RequestParam("composite") MultipartFile composite,
                                    @AuthenticationPrincipal UserPrincipal principal) throws IOException {
        return markupService.save(projectId, photoId, principal.id(), layer, hiddenWorks, composite);
    }

    @Operation(summary = "Remove the markup — the photo is shown as it was (beta)")
    @DeleteMapping
    public ResponseEntity<Void> delete(@PathVariable UUID projectId,
                                       @PathVariable UUID photoId,
                                       @AuthenticationPrincipal UserPrincipal principal) {
        markupService.delete(projectId, photoId, principal.id());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Stream the composite (authenticated owner)")
    @GetMapping("/composite")
    public ResponseEntity<Resource> composite(@PathVariable UUID projectId,
                                              @PathVariable UUID photoId,
                                              @AuthenticationPrincipal UserPrincipal principal) throws IOException {
        PhotoFile f = markupService.readComposite(projectId, photoId, principal.id());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(new InputStreamResource(f.content()));
    }
}
