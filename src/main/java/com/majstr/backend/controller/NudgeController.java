package com.majstr.backend.controller;

import com.majstr.backend.dto.NudgeActionRequest;
import com.majstr.backend.dto.NudgePrefRequest;
import com.majstr.backend.dto.NudgePrefsView;
import com.majstr.backend.dto.NudgeView;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.nudge.NudgePolicy;
import com.majstr.backend.service.nudge.NudgeService;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The master's nudges (iteration-assistant-4): the one on the home screen, what he does with it, his switches. */
@RestController
@RequestMapping("/api/nudges")
@RequiredArgsConstructor
@Tag(name = "Nudges", description = "A few well-timed reminders for the master — never anything sent to the client")
@SecurityRequirement(name = "bearer-jwt")
public class NudgeController {

    private final NudgeService service;

    @Operation(summary = "The one nudge for the home screen; 204 = none")
    @GetMapping("/current")
    public ResponseEntity<NudgeView> current(@AuthenticationPrincipal UserPrincipal principal) {
        return service.current(principal.id()).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @Operation(summary = "«Завтра»")
    @PostMapping("/{kind}/{entityId}/snooze")
    public ResponseEntity<Void> snooze(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String kind,
                                       @PathVariable UUID entityId) {
        service.snooze(principal.id(), kind(kind), entityId);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "«Не нагадувати про цей …»")
    @PostMapping("/{kind}/{entityId}/mute")
    public ResponseEntity<Void> mute(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String kind,
                                     @PathVariable UUID entityId) {
        service.mute(principal.id(), kind(kind), entityId, true);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "«Повернути» a muted thing")
    @PostMapping("/{kind}/{entityId}/unmute")
    public NudgePrefsView unmute(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String kind,
                                 @PathVariable UUID entityId) {
        service.mute(principal.id(), kind(kind), entityId, false);
        return service.prefs(principal.id());
    }

    @Operation(summary = "What he did with it that the server cannot see (for the admin's figures)")
    @PostMapping("/{kind}/{entityId}/acted")
    public ResponseEntity<Void> acted(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String kind,
                                      @PathVariable UUID entityId, @Valid @RequestBody NudgeActionRequest req) {
        service.acted(principal.id(), kind(kind), entityId, req.action());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "«Я → Підказки»: the switches and the muted things")
    @GetMapping("/prefs")
    public NudgePrefsView prefs(@AuthenticationPrincipal UserPrincipal principal) {
        return service.prefs(principal.id());
    }

    @Operation(summary = "Switch one kind on or off")
    @PutMapping("/prefs/{kind}")
    public NudgePrefsView setEnabled(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String kind,
                                     @Valid @RequestBody NudgePrefRequest req) {
        return service.setEnabled(principal.id(), kind(kind), req.enabled());
    }

    private static NudgePolicy.Kind kind(String name) {
        NudgePolicy.Kind k = NudgePolicy.Kind.of(name);
        if (k == null) throw new ResourceNotFoundException("Unknown nudge kind");
        return k;
    }
}
