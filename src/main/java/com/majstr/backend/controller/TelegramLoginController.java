package com.majstr.backend.controller;

import com.majstr.backend.dto.TelegramLoginCompleteRequest;
import com.majstr.backend.dto.TelegramLoginStartRequest;
import com.majstr.backend.dto.TelegramLoginStartResponse;
import com.majstr.backend.dto.TelegramLoginStatus;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.TelegramLoginService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The profile's «Вхід через Telegram» (V244): link the Telegram he signs in with, or unlink it. */
@RestController
@RequestMapping("/api/profile/telegram-login")
@RequiredArgsConstructor
@Tag(name = "Profile", description = "The signed-in master's own account")
@SecurityRequirement(name = "bearer-jwt")
public class TelegramLoginController {

    private final TelegramLoginService telegramLoginService;

    @Operation(summary = "Whether «Увійти через Telegram» is on, linked, and may be unlinked")
    @GetMapping
    public TelegramLoginStatus status(@AuthenticationPrincipal UserPrincipal principal) {
        return telegramLoginService.status(principal.id());
    }

    @Operation(summary = "Start linking a Telegram to this account: Telegram's sign-in address for this tab")
    @PostMapping("/start")
    public TelegramLoginStartResponse start(@Valid @RequestBody TelegramLoginStartRequest request,
                                            @AuthenticationPrincipal UserPrincipal principal) {
        return new TelegramLoginStartResponse(telegramLoginService.startLink(principal.id(), request.browserHash()));
    }

    @Operation(summary = "Finish linking (409 TELEGRAM_TAKEN when that Telegram opens another account)")
    @PostMapping("/complete")
    public TelegramLoginStatus complete(@Valid @RequestBody TelegramLoginCompleteRequest request,
                                        @AuthenticationPrincipal UserPrincipal principal) {
        return telegramLoginService.completeLink(principal.id(), request);
    }

    @Operation(summary = "Unlink (409 TELEGRAM_ONLY_SIGN_IN while it is the only way in)")
    @DeleteMapping
    public TelegramLoginStatus unlink(@AuthenticationPrincipal UserPrincipal principal) {
        return telegramLoginService.unlink(principal.id());
    }
}
