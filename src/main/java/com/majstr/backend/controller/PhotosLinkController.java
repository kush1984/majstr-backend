package com.majstr.backend.controller;

import com.majstr.backend.dto.PhotosLinkState;
import com.majstr.backend.dto.PublicPhotosView;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.PhotosLinkService;
import com.majstr.backend.service.ProjectPhotoService.PhotoFile;
import io.swagger.v3.oas.annotations.Operation;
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
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

/**
 * The master's photos link (V231) — both ends of it. The owner side mints and revokes; the public side
 * is read-only and lives under {@code /api/public/}, which {@code PublicPortalRateLimitFilter} caps.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Photos link", description = "A per-object link that shows the shared photos and receipts and nothing else")
public class PhotosLinkController {

    private final PhotosLinkService photosLinkService;

    // ---- the master ----------------------------------------------------------------------------

    @Operation(summary = "The object's photos link, minted on first ask")
    @GetMapping("/api/projects/{projectId}/photos-link")
    public PhotosLinkState state(@PathVariable UUID projectId,
                                 @AuthenticationPrincipal UserPrincipal principal) {
        return photosLinkService.state(projectId, principal.id());
    }

    @Operation(summary = "Revoke the link — anyone still holding the URL stops seeing the photos")
    @DeleteMapping("/api/projects/{projectId}/photos-link")
    public ResponseEntity<Void> revoke(@PathVariable UUID projectId,
                                       @AuthenticationPrincipal UserPrincipal principal) {
        photosLinkService.revoke(projectId, principal.id());
        return ResponseEntity.noContent().build();
    }

    // ---- whoever got the link ------------------------------------------------------------------

    @Operation(summary = "The object's shared photos and receipts (public — no prices, no client)")
    @GetMapping("/api/public/photos-link/{token}")
    public PublicPhotosView view(@PathVariable String token) {
        return photosLinkService.view(token);
    }

    @Operation(summary = "Stream a shared object photo (SHARED only)")
    @GetMapping("/api/public/photos-link/{token}/photos/{photoId}/file")
    public ResponseEntity<Resource> photo(@PathVariable String token,
                                          @PathVariable UUID photoId) throws IOException {
        return stream(photosLinkService.readPhoto(token, photoId));
    }

    @Operation(summary = "Stream a shared «Чеки обʼєкта» paper (SHARED only)")
    @GetMapping("/api/public/photos-link/{token}/receipts/{receiptId}/file")
    public ResponseEntity<Resource> receipt(@PathVariable String token,
                                            @PathVariable UUID receiptId) throws IOException {
        return stream(photosLinkService.readReceipt(token, receiptId));
    }

    private static ResponseEntity<Resource> stream(PhotoFile file) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(new InputStreamResource(file.content()));
    }
}
