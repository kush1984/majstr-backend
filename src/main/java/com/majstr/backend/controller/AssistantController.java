package com.majstr.backend.controller;

import com.majstr.backend.dto.AssistantAnswerRequest;
import com.majstr.backend.dto.AssistantExampleRequest;
import com.majstr.backend.dto.AssistantReplaceRequest;
import com.majstr.backend.dto.AssistantSummary;
import com.majstr.backend.dto.AssistantHintDecisionRequest;
import com.majstr.backend.dto.AssistantLineRequest;
import com.majstr.backend.dto.AssistantBackRequest;
import com.majstr.backend.dto.AssistantProjectRequest;
import com.majstr.backend.dto.AssistantSentRequest;
import com.majstr.backend.dto.AssistantSketchPlan;
import com.majstr.backend.dto.AssistantSketchRequest;
import com.majstr.backend.dto.AssistantStartRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.AssistantService;
import com.majstr.backend.service.SketchEstimateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/** «Помічник» (iteration-assistant-2a): «Розкажи → Ціна → Клієнту». Every run is the signed-in master's own. */
@RestController
@RequestMapping("/api/assistant/sessions")
@RequiredArgsConstructor
@Tag(name = "Assistant", description = "Voice or text → an object and a priced estimate → the client")
@SecurityRequirement(name = "bearer-jwt")
public class AssistantController {

    private final AssistantService service;
    private final SketchEstimateService sketch;

    @Operation(summary = "Start: what he said → an object (or his object) and a priced estimate")
    @PostMapping
    public AssistantView start(@AuthenticationPrincipal UserPrincipal principal,
                               @Valid @RequestBody AssistantStartRequest req) {
        return service.start(principal.id(), req);
    }

    @Operation(summary = "«Скласти кошторис?»: the measured object, the kinds of work and their questions (PRO)")
    @GetMapping("/sketch-plan")
    public AssistantSketchPlan sketchPlan(@AuthenticationPrincipal UserPrincipal principal,
                                          @RequestParam UUID projectId) {
        return sketch.plan(principal.id(), projectId);
    }

    @Operation(summary = "Start from the measurements: the ticked kinds of work + answers → a priced estimate (PRO)")
    @PostMapping("/sketch")
    public AssistantView startFromSketch(@AuthenticationPrincipal UserPrincipal principal,
                                         @Valid @RequestBody AssistantSketchRequest req) {
        return service.startFromSketch(principal.id(), req);
    }

    @Operation(summary = "«Спробувати на прикладі»: the example priced in his training sample — no model call, never sent")
    @PostMapping("/example")
    public AssistantView example(@AuthenticationPrincipal UserPrincipal principal,
                                 @RequestBody(required = false) AssistantExampleRequest req) {
        return service.startExample(principal.id(), req == null ? null : req.id());
    }

    @Operation(summary = "The home card: prices sent this month, what «Друге око» added, whether he ever tried")
    @GetMapping("/summary")
    public AssistantSummary summary(@AuthenticationPrincipal UserPrincipal principal) {
        return service.summary(principal.id());
    }

    @Operation(summary = "The run to continue on the home screen; 204 = none")
    @GetMapping("/open")
    public ResponseEntity<AssistantView> open(@AuthenticationPrincipal UserPrincipal principal) {
        return service.open(principal.id()).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @Operation(summary = "One run")
    @GetMapping("/{id}")
    public AssistantView get(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return service.get(principal.id(), id);
    }

    @Operation(summary = "«Назад» to an earlier step (PRICE / CHECK); answers and decisions stay")
    @PostMapping("/{id}/back")
    public AssistantView back(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                              @Valid @RequestBody AssistantBackRequest req) {
        return service.back(principal.id(), id, req.step());
    }

    @Operation(summary = "Which object: one of his (projectId) or a new one (null) — nothing is made before this")
    @PostMapping("/{id}/project")
    public AssistantView chooseProject(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                                       @RequestBody(required = false) AssistantProjectRequest req) {
        return service.chooseProject(principal.id(), id, req == null ? null : req.projectId());
    }

    @Operation(summary = "Run the kept words again (after the email was confirmed, a limit lifted, or «ще раз»)")
    @PostMapping("/{id}/run")
    public AssistantView run(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return service.run(principal.id(), id);
    }

    @Operation(summary = "Answer one thing it did not hear — one number, or leave the position out")
    @PostMapping("/{id}/answers")
    public AssistantView answer(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                                @Valid @RequestBody AssistantAnswerRequest req) {
        return service.answer(principal.id(), id, req);
    }

    @Operation(summary = "«Ціна»: correct a heard quantity on its row")
    @PostMapping("/{id}/lines/{itemId}")
    public AssistantView setQuantity(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                                     @PathVariable UUID itemId, @Valid @RequestBody AssistantLineRequest req) {
        return service.setQuantity(principal.id(), id, itemId, req.quantity());
    }

    @Operation(summary = "«Це не та робота»: the line becomes a row of his catalog; his words → that row are remembered")
    @PostMapping("/{id}/lines/{itemId}/replace")
    public AssistantView replaceLine(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                                     @PathVariable UUID itemId, @Valid @RequestBody AssistantReplaceRequest req) {
        return service.replaceLine(principal.id(), id, itemId, req.catalogItemId());
    }

    @Operation(summary = "«Вибрати з каталогу» in a question: the asked position becomes a row of his catalog")
    @PostMapping("/{id}/questions/{key}/replace")
    public AssistantView replaceQuestion(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                                         @PathVariable String key, @Valid @RequestBody AssistantReplaceRequest req) {
        return service.replaceQuestion(principal.id(), id, key, req.catalogItemId());
    }

    @Operation(summary = "«Скасувати» the last correction: the line and the remembered words as they were")
    @PostMapping("/{id}/undo")
    public AssistantView undo(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return service.undo(principal.id(), id);
    }

    @Operation(summary = "The price is ready — «Друге око» looks at it (iteration-assistant-2b)")
    @PostMapping("/{id}/to-check")
    public AssistantView toCheck(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return service.toCheck(principal.id(), id);
    }

    @Operation(summary = "«Так» or «Лишити» on one hint (a teased one needs PRO)")
    @PostMapping("/{id}/hints/{hintId}")
    public AssistantView decide(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                                @PathVariable UUID hintId, @Valid @RequestBody AssistantHintDecisionRequest req) {
        return service.decide(principal.id(), id, hintId, req.accept(), req.quantity());
    }

    @Operation(summary = "PRO: accept every open hint as offered")
    @PostMapping("/{id}/hints/accept-all")
    public AssistantView acceptAll(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return service.acceptAll(principal.id(), id);
    }

    @Operation(summary = "The price is ready — go on to sending")
    @PostMapping("/{id}/to-send")
    public AssistantView toSend(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return service.toSend(principal.id(), id);
    }

    @Operation(summary = "The message for the client, built from the estimate (no crew prices, no markup)")
    @GetMapping("/{id}/client-text")
    public Map<String, String> clientText(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return Map.of("text", service.clientText(principal.id(), id));
    }

    @Operation(summary = "Sent — as TEXT, PDF or with the signing LINK")
    @PostMapping("/{id}/sent")
    public AssistantView sent(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
                              @Valid @RequestBody AssistantSentRequest req) {
        return service.sent(principal.id(), id, req);
    }

    @Operation(summary = "Put the run away — the home screen stops offering to continue it")
    @PostMapping("/{id}/dismiss")
    public ResponseEntity<Void> dismiss(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        service.dismiss(principal.id(), id);
        return ResponseEntity.noContent().build();
    }
}
