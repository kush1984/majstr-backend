package com.majstr.backend.service;

import com.majstr.backend.dto.PublicTradeCatalog;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The library behind the public trade pages (iteration-seo-pages): positions and default bundles, never a price —
 * a page names the work, the master sets his own figures. Only the system library ({@code catalog_templates},
 * default bundles); nothing any master wrote.
 */
@Service
@RequiredArgsConstructor
public class PublicTradeCatalogService {

    /** The trades a page exists for — GENERAL and OTHER have no library of their own. */
    static final Set<Trade> PAGED = Set.of(Trade.TILING, Trade.ELECTRICAL, Trade.PLUMBING, Trade.PAINTER,
            Trade.DRYWALL, Trade.FLOORING, Trade.DEMOLITION, Trade.BUILDER, Trade.DOORS_WINDOWS, Trade.CLIMATE,
            Trade.METAL);

    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public PublicTradeCatalog forTrade(Trade trade) {
        if (!PAGED.contains(trade)) {
            throw new ResourceNotFoundException("No public library for " + trade);
        }
        List<PublicTradeCatalog.Position> positions = jdbc.query("""
                SELECT category, name, unit FROM catalog_templates
                WHERE trade = ? AND type = 'WORK'
                ORDER BY sort_order, name
                """, (rs, i) -> new PublicTradeCatalog.Position(rs.getString("category"), rs.getString("name"),
                rs.getString("unit")), trade.name());
        Map<String, String> descriptions = new LinkedHashMap<>();
        Map<String, List<PublicTradeCatalog.Position>> steps = new LinkedHashMap<>();
        jdbc.query("""
                SELECT t.name AS bundle, t.description, i.name, i.unit
                FROM estimate_templates t JOIN estimate_template_items i ON i.template_id = t.id
                WHERE t.is_default AND t.owner_id IS NULL AND t.trade = ? AND i.type = 'WORK'
                ORDER BY t.name, i.sort_order, i.name
                """, rs -> {
            String bundle = rs.getString("bundle");
            descriptions.putIfAbsent(bundle, rs.getString("description"));
            steps.computeIfAbsent(bundle, b -> new ArrayList<>())
                    .add(new PublicTradeCatalog.Position(null, rs.getString("name"), rs.getString("unit")));
        }, trade.name());
        List<PublicTradeCatalog.Bundle> bundles = new ArrayList<>();
        steps.forEach((name, items) -> bundles.add(new PublicTradeCatalog.Bundle(name, descriptions.get(name), items)));
        return new PublicTradeCatalog(trade.name(), positions, bundles);
    }
}
