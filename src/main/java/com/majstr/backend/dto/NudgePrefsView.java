package com.majstr.backend.dto;

import java.util.List;
import java.util.UUID;

/** «Я → Підказки» (iteration-assistant-4): a switch per kind, and the things he asked not to be reminded about. */
public record NudgePrefsView(List<KindPref> kinds, List<Muted> muted) {

    public record KindPref(String kind, boolean enabled) {}

    /** @param name the estimate's / act's name, or null; {@code projectName} the object it belongs to */
    public record Muted(String kind, UUID entityId, UUID projectId, String projectName, String name) {}
}
