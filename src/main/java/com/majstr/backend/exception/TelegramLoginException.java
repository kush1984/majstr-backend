package com.majstr.backend.exception;

import lombok.Getter;

/**
 * «Увійти через Telegram» was refused (iteration-telegram-login): the sign-in expired or was already used, it
 * came back to a browser that did not start it, the email belongs to another account, or Telegram is the only
 * way into the account. Maps to 400 (409 for a conflict) with {@link #getCode()}; the message is a bundle key.
 */
@Getter
public class TelegramLoginException extends RuntimeException {

    private final String code;
    private final boolean conflict;

    public TelegramLoginException(String messageKey, String code, boolean conflict) {
        super(messageKey);
        this.code = code;
        this.conflict = conflict;
    }
}
