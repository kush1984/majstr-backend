package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * «Фото до акта» (V234): the object photos that go with the act, in the order the client sees them.
 * Replaces the whole list; an empty list takes them all off. Each id must be a photo of the act's object.
 */
public record WorkActPhotosRequest(
        /** 30 pictures is far past a real act — and every one is a page of its PDF. */
        @NotNull @Size(max = 30) List<@NotNull UUID> photoIds
) {
}
