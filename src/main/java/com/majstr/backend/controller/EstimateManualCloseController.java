package com.majstr.backend.controller;

import com.majstr.backend.dto.EstimateManualCloseRequest;
import com.majstr.backend.dto.EstimateManualCloseResponse;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.EstimateManualCloseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * «Закрити позиції» (V236): the master marks a SIGNED estimate's lines done without a work act.
 * Owner-only; ownership and the closeable-estimate rule are enforced in the service.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Estimate manual close", description = "Mark estimate lines done without a work act")
@SecurityRequirement(name = "bearer-jwt")
public class EstimateManualCloseController {

    private final EstimateManualCloseService manualCloseService;

    @Operation(summary = "A signed estimate's lines with what acts and manual marks closed")
    @GetMapping("/api/estimates/{id}/manual-close")
    public EstimateManualCloseResponse get(@PathVariable UUID id,
                                           @AuthenticationPrincipal UserPrincipal principal) {
        return manualCloseService.get(id, principal.id());
    }

    @Operation(summary = "Set the manual marks of the listed lines (quantity 0 removes a mark)",
            description = "400 MANUAL_CLOSE_OVER when a mark exceeds what acts left open; "
                    + "400 MANUAL_CLOSE_NOT_CLOSEABLE for a non-signed/uncounted/ADDENDUM estimate or a «%» line.")
    @PutMapping("/api/estimates/{id}/manual-close")
    public EstimateManualCloseResponse save(@PathVariable UUID id,
                                            @Valid @RequestBody EstimateManualCloseRequest req,
                                            @AuthenticationPrincipal UserPrincipal principal) {
        return manualCloseService.save(id, req, principal.id());
    }
}
