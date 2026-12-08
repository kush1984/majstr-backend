package com.majstr.backend.controller;

import com.majstr.backend.dto.AdminBetaFeedbackRow;
import com.majstr.backend.dto.BetaFeedbackRequest;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.BetaFeedbackService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Beta testers' notes (V233): written from a beta screen, read in the admin's «Від майстрів → Бета». */
@RestController
@RequiredArgsConstructor
@Tag(name = "Beta feedback", description = "Notes from masters testing a beta feature")
@SecurityRequirement(name = "bearer-jwt")
public class BetaFeedbackController {

    private final BetaFeedbackService feedbackService;

    @Operation(summary = "Send a note about a beta feature the master has on")
    @PostMapping("/api/beta-feedback")
    public ResponseEntity<Void> submit(@Valid @RequestBody BetaFeedbackRequest req,
                                       @AuthenticationPrincipal UserPrincipal principal) {
        feedbackService.submit(principal.id(), req.feature(), req.text());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "The newest beta notes, with who wrote them (ROLE_ADMIN only)")
    @GetMapping("/api/admin/beta-feedback")
    public List<AdminBetaFeedbackRow> recent() {
        return feedbackService.recent();
    }
}
