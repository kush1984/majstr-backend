package com.majstr.backend.service.importer;

import com.majstr.backend.dto.CatalogImportCommitRequest;
import com.majstr.backend.dto.CatalogImportCommitRequest.DedupPolicy;
import com.majstr.backend.dto.CatalogImportCommitResponse;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.CatalogItemSource;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Persists a master-confirmed price-list import into their OWN catalog, in one
 * transaction. Dedup is by {@code (owner, lower(trim(name)), type)} computed in Java
 * over the owner's existing items — no risky {@code lower()} SQL. A duplicate is
 * either price-updated or skipped per the item's (or the batch's) policy; a new
 * position is created with the chosen trade (null → OTHER). Owner-scoped throughout —
 * positions only ever land in the caller's catalog.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CatalogImportService {

    private final CatalogItemRepository catalogRepository;
    private final UserRepository userRepository;

    @Transactional
    public CatalogImportCommitResponse commit(UUID ownerId, CatalogImportCommitRequest req) {
        Trade trade = req.trade() != null ? req.trade() : Trade.OTHER;
        List<FiledItem> items = req.items().stream()
                .map(in -> new FiledItem(in.name(), in.unit(), in.price(), in.type(), trade, null, in.policy()))
                .toList();
        return commitFiled(ownerId, items, req.defaultPolicy());
    }

    /**
     * One position as the transfer files it: its own trade and category (from the library match),
     * not one trade for the whole batch. {@code trade} null → OTHER; {@code category} only lands on
     * a NEW position — an existing one keeps where the master filed it.
     */
    public record FiledItem(String name, com.majstr.backend.entity.Unit unit, java.math.BigDecimal price,
                            com.majstr.backend.entity.ItemType type, Trade trade, String category,
                            DedupPolicy policy) {}

    /** The import itself; must run inside a caller's transaction (both callers are {@code @Transactional}). */
    @Transactional
    public CatalogImportCommitResponse commitFiled(UUID ownerId, List<FiledItem> items, DedupPolicy defaultPolicy) {
        // Existing catalog keyed by (trade | lower(trim(name)) | type) — the dedup index. The same
        // name under another trade is that trade's own position (V220), not a duplicate.
        Map<String, CatalogItem> existing = new HashMap<>();
        // His folders per trade, by a spelling-blind key: a section «ПІДЛОГА» in the file lands in the
        // «Підлога» he already has, never in a twin beside it.
        Map<String, String> folders = new HashMap<>();
        for (CatalogItem item : catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)) {
            existing.putIfAbsent(key(item.getTrade(), item.getName(), item.getType().name()), item);
            if (item.getCategory() != null && !item.getCategory().isBlank()) {
                folders.putIfAbsent(folderKey(item.getTrade(), item.getCategory()), item.getCategory());
            }
        }

        User owner = userRepository.getReferenceById(ownerId);
        int created = 0, updated = 0, skipped = 0;
        for (FiledItem in : items) {
            Trade trade = in.trade() != null ? in.trade() : Trade.OTHER;
            CatalogItem match = existing.get(key(trade, in.name(), in.type().name()));
            if (match != null) {
                DedupPolicy policy = in.policy() != null ? in.policy() : defaultPolicy;
                if (policy == DedupPolicy.UPDATE_PRICE) {
                    match.setMasterPrice(in.price());
                    updated++;
                } else {
                    skipped++;
                }
                continue;
            }
            String named = com.majstr.backend.service.CatalogService.normalizeCategory(in.category());
            // The first spelling wins: his own, else the first row of this import that named it.
            String category = named == null ? null : folders.computeIfAbsent(folderKey(trade, named), k -> named);
            CatalogItem fresh = CatalogItem.builder()
                    .owner(owner)
                    .name(in.name().trim())
                    .type(in.type())
                    .unit(in.unit())
                    .defaultPrice(in.price())
                    .ownPrice(true)
                    .priceSetAt(java.time.Instant.now())
                    .trade(trade)
                    .category(category)
                    .source(CatalogItemSource.IMPORT)
                    .build();
            catalogRepository.save(fresh);
            // A newly created item can be a dup target for a later row with the same name.
            existing.put(key(trade, fresh.getName(), fresh.getType().name()), fresh);
            created++;
        }
        log.info("Catalog import for {}: created={}, updated={}, skipped={}", ownerId, created, updated, skipped);
        return new CatalogImportCommitResponse(created, updated, skipped);
    }

    private static String key(Trade trade, String name, String type) {
        return trade + "|" + name.trim().toLowerCase(Locale.ROOT) + "|" + type;
    }

    /** A folder under a trade, blind to case, spacing and the apostrophe's spelling. */
    static String folderKey(Trade trade, String category) {
        String folded = category.toLowerCase(java.util.Locale.ROOT)
                .replace('ʼ', '\'').replace('’', '\'').replace('`', '\'')
                .replaceAll("\\s+", " ").trim();
        return (trade == null ? Trade.OTHER : trade).name() + "|" + folded;
    }

}
