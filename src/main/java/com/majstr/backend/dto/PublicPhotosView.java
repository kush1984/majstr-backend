package com.majstr.backend.dto;

import java.util.List;
import java.util.UUID;

/**
 * What the photos link shows (V231): whose object it is, and the pictures the master marked
 * «Показати клієнту». Deliberately nothing else — no client, no estimate, no amount, not even a
 * receipt's sum: the paper in the photo says what it says, and sending it is the master's choice.
 *
 * @param photos   the object's photos, newest first
 * @param receipts receipts of both origins (the «Чеки» photos and «Чеки обʼєкта»), newest first
 */
public record PublicPhotosView(
        String projectName,
        String contractorName,
        List<Item> photos,
        List<Item> receipts
) {
    /**
     * One picture. {@code file} is the path under the link that streams it — {@code photos/{id}} or
     * {@code receipts/{id}} — because the two kinds of receipt live in two tables. {@code v} is a photo
     * markup's cache-bust stamp ({@code ?v=}), null when there is none.
     */
    public record Item(UUID id, String caption, String file, Long v) {}
}
