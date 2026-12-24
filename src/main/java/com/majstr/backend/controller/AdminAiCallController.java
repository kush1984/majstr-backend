package com.majstr.backend.controller;

import com.majstr.backend.dto.AdminAiCalls;
import com.majstr.backend.dto.AiModelPriceRequest;
import com.majstr.backend.dto.AiSettingsRequest;
import com.majstr.backend.service.AdminAiCallService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** «🤖 ШІ-виклики» (iteration-assistant-1-ai-calls) — ROLE_ADMIN by path (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/ai-calls")
@RequiredArgsConstructor
@Tag(name = "Admin AI calls", description = "What model calls cost, by flow, model, day and master (ROLE_ADMIN only)")
@SecurityRequirement(name = "bearer-jwt")
public class AdminAiCallController {

    private final AdminAiCallService service;
    private final com.majstr.backend.service.AdminAssistantService assistant;

    @Operation(summary = "Totals, by flow, by model and by day for 7 / 30 / 90 days")
    @GetMapping("/summary")
    public AdminAiCalls.Summary summary(@RequestParam(defaultValue = "30") int days) {
        return service.summary(days);
    }

    @Operation(summary = "Masters with model calls in the period: cost, what they paid, the difference")
    @GetMapping("/masters")
    public List<AdminAiCalls.Master> masters(@RequestParam(defaultValue = "30") int days) {
        return service.masters(days);
    }

    @Operation(summary = "One master's calls in the period, newest first — counters only")
    @GetMapping("/masters/{userId}")
    public List<AdminAiCalls.Call> calls(@PathVariable UUID userId, @RequestParam(defaultValue = "30") int days) {
        return service.calls(userId, days);
    }

    @Operation(summary = "«Помічник»: started → priced → checked → sent, «Друге око» hints, the teaser → PRO")
    @GetMapping("/assistant")
    public com.majstr.backend.service.AdminAssistantService.Funnel assistant(@RequestParam(defaultValue = "30") int days) {
        return assistant.funnel(days);
    }

    @Operation(summary = "The price list, every row (a new price is a new row)")
    @GetMapping("/prices")
    public List<AdminAiCalls.Price> prices() {
        return service.prices();
    }

    @Operation(summary = "Add a price row for a model, valid from a moment (blank = now)")
    @PostMapping("/prices")
    public AdminAiCalls.Price addPrice(@Valid @RequestBody AiModelPriceRequest req) {
        return service.addPrice(req);
    }

    @Operation(summary = "Set the USD → UAH rate the screen converts with")
    @PutMapping("/settings")
    public Map<String, BigDecimal> setRate(@Valid @RequestBody AiSettingsRequest req) {
        return Map.of("usdUah", service.setRate(req));
    }
}
