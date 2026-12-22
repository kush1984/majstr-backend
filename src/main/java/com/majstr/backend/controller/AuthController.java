package com.majstr.backend.controller;

import com.majstr.backend.dto.AuthResponse;
import com.majstr.backend.dto.ForgotPasswordRequest;
import com.majstr.backend.dto.GoogleSignInRequest;
import com.majstr.backend.dto.LoginRequest;
import com.majstr.backend.dto.RefreshTokenRequest;
import com.majstr.backend.dto.RegisterRequest;
import com.majstr.backend.dto.ResetPasswordRequest;
import com.majstr.backend.dto.UserResponse;
import com.majstr.backend.dto.VerifyEmailRequest;
import com.majstr.backend.exception.TooManyRequestsException;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.UserTradeRepository;
import com.majstr.backend.security.ClientIp;
import com.majstr.backend.dto.TelegramLoginCompleteRequest;
import com.majstr.backend.dto.TelegramLoginResult;
import com.majstr.backend.dto.TelegramLoginStartRequest;
import com.majstr.backend.dto.TelegramLoginStartResponse;
import com.majstr.backend.dto.TelegramSignupRequest;
import com.majstr.backend.service.TelegramLoginService;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.AbuseLimits;
import com.majstr.backend.service.AuthService;
import com.majstr.backend.service.EmailVerificationService;
import com.majstr.backend.service.ForgotPasswordRateLimiter;
import com.majstr.backend.service.PasswordResetService;
import com.majstr.backend.service.VerificationEmailRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "Registration, login and token management for contractors")
public class AuthController {

    private final AuthService authService;
    private final UserRepository userRepository;
    private final UserTradeRepository userTradeRepository;
    private final EmailVerificationService emailVerificationService;
    private final VerificationEmailRateLimiter verificationEmailRateLimiter;
    private final PasswordResetService passwordResetService;
    private final ForgotPasswordRateLimiter forgotPasswordRateLimiter;
    private final AbuseLimits abuseLimits;
    private final TelegramLoginService telegramLoginService;

    @Operation(summary = "Register a new contractor")
    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        AuthResponse response = authService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @Operation(summary = "Log in with email and password")
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    @Operation(summary = "Sign in with Google: signs in, links a same-email account, or registers (404 while not configured)")
    @PostMapping("/google")
    public ResponseEntity<AuthResponse> google(@Valid @RequestBody GoogleSignInRequest request) {
        return ResponseEntity.ok(authService.signInWithGoogle(request));
    }

    @Operation(summary = "Start «Увійти через Telegram»: Telegram's sign-in address for this browser tab (404 while not configured)")
    @PostMapping("/telegram/start")
    public TelegramLoginStartResponse telegramStart(@Valid @RequestBody TelegramLoginStartRequest request,
                                                    HttpServletRequest http) {
        return new TelegramLoginStartResponse(telegramLoginService.start(request.browserHash(), ClientIp.of(http)));
    }

    @Operation(summary = "Finish «Увійти через Telegram»: his account, or a signup token for the email field")
    @PostMapping("/telegram/complete")
    public TelegramLoginResult telegramComplete(@Valid @RequestBody TelegramLoginCompleteRequest request,
                                                HttpServletRequest http) {
        return telegramLoginService.complete(request, ClientIp.of(http));
    }

    @Operation(summary = "A new master after Telegram: the email field creates the account")
    @PostMapping("/telegram/signup")
    public ResponseEntity<AuthResponse> telegramSignup(@Valid @RequestBody TelegramSignupRequest request,
                                                       HttpServletRequest http) {
        return ResponseEntity.status(HttpStatus.CREATED).body(telegramLoginService.signup(request, ClientIp.of(http)));
    }

    @Operation(summary = "Exchange a refresh token for a new access + refresh pair")
    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return ResponseEntity.ok(authService.refresh(request.refreshToken()));
    }

    @Operation(summary = "Log out — revoke the given refresh token server-side")
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@Valid @RequestBody RefreshTokenRequest request) {
        authService.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Verify email using the token from the verification link (public)")
    @PostMapping("/verify-email")
    public ResponseEntity<Void> verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        emailVerificationService.verify(request.token());
        return ResponseEntity.ok().build();
    }

    @Operation(summary = "Request a password-reset link (public, rate-limited, anti-enumeration)")
    @PostMapping("/forgot")
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request,
                                               HttpServletRequest http) {
        // The pair limits one sender at one address; requireForgot is what stops many addresses from one
        // IP and one address from many IPs. None of them leaks whether the account exists.
        String key = ClientIp.of(http) + "|" + AbuseLimits.foldEmail(request.email());
        ForgotPasswordRateLimiter.ConsumeResult probe = forgotPasswordRateLimiter.tryConsume(key);
        if (!probe.allowed()) {
            throw new TooManyRequestsException("error.rate.forgot", probe.retryAfterSeconds());
        }
        abuseLimits.requireForgot(ClientIp.of(http), request.email());
        passwordResetService.requestReset(request.email());
        // Always 200, whether or not the account exists — the PWA shows a neutral screen.
        return ResponseEntity.ok().build();
    }

    @Operation(summary = "Set a new password using the token from the reset link (public)")
    @PostMapping("/reset")
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        passwordResetService.reset(request.token(), request.newPassword());
        return ResponseEntity.ok().build();
    }

    @Operation(summary = "Resend the verification email to the current user (rate-limited)",
            security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/resend-verification")
    public ResponseEntity<Void> resendVerification(@AuthenticationPrincipal UserPrincipal principal) {
        if (principal == null) {
            throw new UsernameNotFoundException("Not authenticated");
        }
        VerificationEmailRateLimiter.ConsumeResult probe = verificationEmailRateLimiter.tryConsume(principal.id());
        if (!probe.allowed()) {
            throw new TooManyRequestsException("error.rate.verification-resend", probe.retryAfterSeconds());
        }
        emailVerificationService.resendFor(principal.id());
        return ResponseEntity.ok().build();
    }

    @Operation(summary = "Get the currently authenticated contractor", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/me")
    @Transactional(readOnly = true) // load the lazy trades set within a session (open-in-view is off)
    public ResponseEntity<UserResponse> me(@AuthenticationPrincipal UserPrincipal principal) {
        if (principal == null) {
            throw new UsernameNotFoundException("Not authenticated");
        }
        return userRepository.findById(principal.id())
                .map(user -> UserResponse.from(user,
                        userTradeRepository.findByUserIdOrderBySortOrderAscIdAsc(user.getId())))
                .map(ResponseEntity::ok)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
    }
}
