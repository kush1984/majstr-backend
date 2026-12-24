package com.majstr.backend.controller;

import com.majstr.backend.dto.AssistantMemoryResponse;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.AssistantMemoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** «Я → Помічник запам'ятав» (iteration-assistant-6): what «Помічник» keeps about him, each item removable by him. */
@RestController
@RequestMapping("/api/assistant/memory")
@RequiredArgsConstructor
@Tag(name = "Assistant", description = "What the assistant remembers about the master")
@SecurityRequirement(name = "bearer-jwt")
public class AssistantMemoryController {

    private final AssistantMemoryService memory;

    @Operation(summary = "His words («Ваші слова») and the hints he no longer wants («Більше не раджу»)")
    @GetMapping
    public AssistantMemoryResponse list(@AuthenticationPrincipal UserPrincipal principal) {
        return memory.list(principal.id());
    }

    @Operation(summary = "✕ — forget one of his words")
    @DeleteMapping("/words/{id}")
    public ResponseEntity<Void> forgetWord(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        memory.forgetWord(principal.id(), id);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "«Повернути» — offer the hint again")
    @DeleteMapping("/muted/{id}")
    public ResponseEntity<Void> unmute(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        memory.unmute(principal.id(), id);
        return ResponseEntity.noContent().build();
    }
}
