package com.majstr.backend.controller;

import com.majstr.backend.dto.AdminUserActivity;
import com.majstr.backend.dto.AdminUserDetail;
import com.majstr.backend.dto.AdminUserSummary;
import com.majstr.backend.dto.PageResponse;
import com.majstr.backend.dto.PlanUpdateRequest;
import com.majstr.backend.dto.AdminBetaRequest;
import com.majstr.backend.dto.ReferralSourceUpdateRequest;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.AdminActivityService;
import com.majstr.backend.service.AdminPlanService;
import com.majstr.backend.service.AdminUserDeletionService;
import com.majstr.backend.service.AdminUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.function.Function;

@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
@Tag(name = "Admin users", description = "User listing and plan management (ROLE_ADMIN only)")
@SecurityRequirement(name = "bearer-jwt")
public class AdminUserController {

    private static final int MAX_PAGE_SIZE = 100;

    private final AdminPlanService adminPlanService;
    private final AdminActivityService adminActivityService;
    private final AdminUserService adminUserService;
    private final AdminUserDeletionService adminUserDeletionService;

    @Operation(summary = "Search users with pagination + per-user activity counts "
            + "(email verified, clients, projects, estimates, signed). `search` matches email, "
            + "name and company as text, and the user id by equality when the term parses as a "
            + "UUID - that is how a PostHog session replay (which knows the master by "
            + "`distinct_id` and nothing else) is traced to a real person. Always "
            + "active-right-now first; `dir=asc` reverses registration order for everyone else "
            + "(default: desc).")
    @GetMapping
    public PageResponse<AdminUserSummary> list(
            @RequestParam(required = false) Plan plan,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "desc") String dir,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        boolean registrationAscending = "asc".equalsIgnoreCase(dir);
        // Unsorted — the ordering (active-right-now first, then createdAt DESC/ASC) is the query's
        // own ORDER BY now (UserRepository#searchAdmin), not something Pageable adds.
        var pageable = PageRequest.of(Math.max(page, 0), safeSize);
        return PageResponse.of(
                adminUserService.search(plan, blankToNull(source), blankToNull(search), registrationAscending, pageable),
                Function.identity());
    }

    @Operation(summary = "Full activity detail / activation funnel for one master")
    @GetMapping("/{id}")
    public AdminUserDetail detail(@PathVariable UUID id) {
        return adminUserService.detail(id);
    }

    @Operation(summary = "Change a user's plan; a paid plan for 1-3 months (added to a running term) "
            + "or with no end. Recorded with the admin who made it.")
    @PatchMapping("/{id}/plan")
    public AdminUserSummary changePlan(@PathVariable UUID id, @Valid @RequestBody PlanUpdateRequest req,
                                       @AuthenticationPrincipal UserPrincipal principal) {
        return adminPlanService.change(id, req.plan(), req.months(), req.until(), principal.email());
    }

    @Operation(summary = "How long a master was active (sessions, totals for 7/30 days) and who "
            + "granted him which plan")
    @GetMapping("/{id}/activity")
    public AdminUserActivity activity(@PathVariable UUID id) {
        return adminActivityService.activity(id);
    }

    @Operation(summary = "Manually set a master's referral source (conflicts / survey leads)")
    @PatchMapping("/{id}/referral-source")
    public AdminUserDetail changeReferralSource(@PathVariable UUID id,
                                                @Valid @RequestBody ReferralSourceUpdateRequest req,
                                                @AuthenticationPrincipal UserPrincipal principal) {
        adminUserService.updateReferralSource(id, req.source(), principal.email());
        return adminUserService.detail(id);
    }

    @Operation(summary = "Switch a beta feature on or off for one master (V233)")
    @PatchMapping("/{id}/beta")
    public AdminUserDetail changeBeta(@PathVariable UUID id,
                                      @Valid @RequestBody AdminBetaRequest req,
                                      @AuthenticationPrincipal UserPrincipal principal) {
        adminUserService.updateBeta(id, req.photoMarkup(), principal.email());
        return adminUserService.detail(id);
    }

    @Operation(summary = "Delete a master's account and everything it owns (objects, estimates, acts, "
            + "money, catalog, stored files). Irreversible. Refused (409) for your own account and "
            + "for another admin.")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id,
                                       @AuthenticationPrincipal UserPrincipal principal) {
        adminUserDeletionService.delete(id, principal.id());
        return ResponseEntity.noContent().build();
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
