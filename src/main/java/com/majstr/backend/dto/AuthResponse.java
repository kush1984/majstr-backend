package com.majstr.backend.dto;

/**
 * {@code newAccount} is set by «Увійти через Google» only: true when that sign-in CREATED the account,
 * false when it signed into (or linked) an existing one — the PWA's `sign_up` analytics event reads it
 * (iteration-gtm-events). Null on every other door: a registration is always new, a login never is.
 */
public record AuthResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresInSeconds,
        UserResponse user,
        Boolean newAccount
) {
    public static AuthResponse of(String accessToken,
                                  String refreshToken,
                                  long expiresInSeconds,
                                  UserResponse user) {
        return new AuthResponse(accessToken, refreshToken, "Bearer", expiresInSeconds, user, null);
    }

    public AuthResponse withNewAccount(boolean created) {
        return new AuthResponse(accessToken, refreshToken, tokenType, expiresInSeconds, user, created);
    }
}
