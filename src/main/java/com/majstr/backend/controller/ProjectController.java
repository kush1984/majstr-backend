package com.majstr.backend.controller;

import com.majstr.backend.dto.CalculatorObjectResponse;
import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.dto.ProjectResponse;
import com.majstr.backend.dto.ProjectStatusUpdateRequest;
import com.majstr.backend.dto.PublicMaterialCalcRequest;
import com.majstr.backend.dto.SampleProjectRequest;
import com.majstr.backend.entity.ObjectStage;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.CalculatorObjectService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.SampleProjectService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/projects")
@RequiredArgsConstructor
@Tag(name = "Projects", description = "Construction projects / sites")
@SecurityRequirement(name = "bearer-jwt")
public class ProjectController {

    private final ProjectService projectService;
    private final SampleProjectService sampleProjectService;
    private final CalculatorObjectService calculatorObjectService;

    @Operation(summary = "Create a project",
            description = "Offline-authored creates may send a client-generated UUID in the "
                    + "X-Entity-Uuid header — the create is then idempotent on replay.")
    @PostMapping
    public ResponseEntity<ProjectResponse> create(
            @Valid @RequestBody ProjectRequest req,
            @RequestHeader(value = "X-Entity-Uuid", required = false) UUID entityId,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(projectService.create(req, principal.id(), entityId));
    }

    @Operation(summary = "Create an object from a public calculator's result",
            description = "After sign-up from a calculator page: an object with an estimate of the master's own "
                    + "catalog positions at the page's quantities, and the materials in its shopping list. "
                    + "Takes a FREE slot like any object; X-Entity-Uuid makes it idempotent.")
    @PostMapping("/from-calculator")
    public ResponseEntity<CalculatorObjectResponse> createFromCalculator(
            @Valid @RequestBody PublicMaterialCalcRequest req,
            @RequestHeader(value = "X-Entity-Uuid", required = false) UUID entityId,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(calculatorObjectService.create(req, principal.id(), entityId));
    }

    @Operation(summary = "Create the training sample «Приклад: …»",
            description = "One live sample per account (409 SAMPLE_PROJECT_EXISTS). Outside the FREE object "
                    + "cap, deletable at any stage, read by no metric.")
    @PostMapping("/sample")
    public ResponseEntity<ProjectResponse> createSample(
            @RequestBody(required = false) SampleProjectRequest req,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(sampleProjectService.create(principal.id(), req == null ? null : req.trade()));
    }

    @Operation(summary = "List my projects, optionally filtered by the derived object stage")
    @GetMapping
    public List<ProjectResponse> list(@RequestParam(required = false) ObjectStage stage,
                                      @AuthenticationPrincipal UserPrincipal principal) {
        return projectService.listForOwner(principal.id(), stage);
    }

    @Operation(summary = "Get a project by id")
    @GetMapping("/{id}")
    public ProjectResponse get(@PathVariable UUID id,
                               @AuthenticationPrincipal UserPrincipal principal) {
        return projectService.get(id, principal.id());
    }

    @Operation(summary = "Update a project")
    @PutMapping("/{id}")
    public ProjectResponse update(@PathVariable UUID id,
                                  @Valid @RequestBody ProjectRequest req,
                                  @AuthenticationPrincipal UserPrincipal principal) {
        return projectService.update(id, req, principal.id());
    }

    @Operation(summary = "Unlock a view-only object with a bought object credit — it becomes a paid object "
            + "for good (409 OBJECT_NOT_LOCKED / NO_OBJECT_CREDIT)")
    @PostMapping("/{id}/unlock")
    public ProjectResponse unlock(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal principal) {
        return projectService.unlock(id, principal.id());
    }

    @Operation(summary = "Change project status")
    @PatchMapping("/{id}/status")
    public ProjectResponse updateStatus(@PathVariable UUID id,
                                        @Valid @RequestBody ProjectStatusUpdateRequest req,
                                        @AuthenticationPrincipal UserPrincipal principal) {
        return projectService.updateStatus(id, req.status(), principal.id());
    }

    @Operation(summary = "Delete a project (cascades to estimates and their items)")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id,
                                       @AuthenticationPrincipal UserPrincipal principal) {
        projectService.delete(id, principal.id());
        return ResponseEntity.noContent().build();
    }
}
