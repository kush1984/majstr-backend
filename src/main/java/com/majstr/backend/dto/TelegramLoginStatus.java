package com.majstr.backend.dto;

/**
 * The profile's «Вхід через Telegram» row: whether it is on at all, whether this account has a Telegram to
 * sign in with (and its @username), and whether unlinking it would leave him a way in.
 */
public record TelegramLoginStatus(boolean available, boolean linked, String username, boolean canUnlink) {}
