package com.majstr.backend.dto;

/**
 * A finished Telegram sign-in: {@code auth} when it opened an account; otherwise {@code signupToken} — Telegram
 * is checked, the account is not made yet, the PWA asks the one email field ({@code name} is what Telegram
 * called him).
 */
public record TelegramLoginResult(AuthResponse auth, String signupToken, String name) {}
