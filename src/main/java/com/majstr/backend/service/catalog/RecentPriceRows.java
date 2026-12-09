package com.majstr.backend.service.catalog;

import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateItemRepository.PerMasterPriceRow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The per-master price rows the weekly medians read, as RECENT as the data allows (owner, 2026-12-09:
 * masters say prices move every month or two). A position takes the last {@link #RECENT_MONTHS} months when
 * at least {@link PriceInsightMath#MIN_MASTERS} masters priced it there; otherwise the last
 * {@link #FALLBACK_MONTHS}, so a rarer position still gets a figure instead of none.
 *
 * <p>The choice is per position — the key the caller groups by — never per master: mixing a master's old
 * price into an otherwise recent median would be the lag this exists to remove.</p>
 */
@Component
@RequiredArgsConstructor
public class RecentPriceRows {

    public static final int RECENT_MONTHS = 2;
    public static final int FALLBACK_MONTHS = 6;

    private final EstimateItemRepository estimateItemRepository;

    /** {@code positionKey} = how the caller groups rows into one position (empty = skipped). */
    public List<PerMasterPriceRow> load(Function<PerMasterPriceRow, String> positionKey) {
        List<PerMasterPriceRow> recent = estimateItemRepository.aggregatePerMasterWorkPrices(RECENT_MONTHS);
        Map<String, Set<Object>> mastersByKey = new HashMap<>();
        for (PerMasterPriceRow row : recent) {
            mastersByKey.computeIfAbsent(positionKey.apply(row), k -> new HashSet<>()).add(row.getMasterId());
        }
        Set<String> enough = new HashSet<>();
        mastersByKey.forEach((key, masters) -> {
            if (masters.size() >= PriceInsightMath.MIN_MASTERS) {
                enough.add(key);
            }
        });
        List<PerMasterPriceRow> out = new ArrayList<>();
        for (PerMasterPriceRow row : recent) {
            if (enough.contains(positionKey.apply(row))) {
                out.add(row);
            }
        }
        for (PerMasterPriceRow row : estimateItemRepository.aggregatePerMasterWorkPrices(FALLBACK_MONTHS)) {
            if (!enough.contains(positionKey.apply(row))) {
                out.add(row);
            }
        }
        return out;
    }
}
