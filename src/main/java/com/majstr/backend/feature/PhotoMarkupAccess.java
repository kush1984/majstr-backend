package com.majstr.backend.feature;

import com.majstr.backend.entity.User;

/**
 * Who may draw on photos («Розмітка на фото»): every PRO/TEAM master by plan (owner, 2026-12-07), and
 * anyone else the admin switched the beta on for (`users.beta_photo_markup`) — the flag still lets a
 * FREE master in. The ONE rule: the write guard, the beta feedback and {@code /me}'s
 * {@code betaPhotoMarkup} all ask it, so the app never offers what the server then refuses.
 */
public final class PhotoMarkupAccess {

    private PhotoMarkupAccess() {
    }

    public static boolean allowed(User user) {
        return user.isBetaPhotoMarkup() || PlanConfig.has(user.getPlan(), Feature.PHOTO_MARKUP);
    }
}
