package com.majstr.backend.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * A beta feature refused (V233, iteration-photo-markup). {@code getMessage()} is the bundle key; the
 * handler answers with {@code status} and {@code code}:
 * <ul>
 *   <li>{@link #notEnabled()} — 403 {@code BETA_NOT_ENABLED}: the admin has not switched it on for him;</li>
 *   <li>{@link #invalid(String)} — 400 {@code PHOTO_MARKUP_INVALID}: the layer or composite is not one.</li>
 * </ul>
 */
@Getter
public class BetaFeatureException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    private BetaFeatureException(String messageKey, HttpStatus status, String code) {
        super(messageKey);
        this.status = status;
        this.code = code;
    }

    public static BetaFeatureException notEnabled() {
        return new BetaFeatureException("error.beta.not-enabled", HttpStatus.FORBIDDEN, "BETA_NOT_ENABLED");
    }

    public static BetaFeatureException invalid(String messageKey) {
        return new BetaFeatureException(messageKey, HttpStatus.BAD_REQUEST, "PHOTO_MARKUP_INVALID");
    }
}
