package com.majstr.backend.integration;

import com.majstr.backend.entity.Trade;
import com.majstr.backend.service.AssistantExampleProbe;
import com.majstr.backend.service.importer.UnitNormalizer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * «Спробувати на прикладі» by his trade (review 5, 2026-12-24): every position of every example is a WORK of OUR
 * library, in the example's trade and unit — so his catalog or the market prices it, never a name we made up.
 */
class AssistantExampleLibraryTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;

    @Test
    void everyExamplePosition_isInTheLibrary_inItsTradeAndUnit() {
        for (AssistantExampleProbe.Line line : AssistantExampleProbe.lines()) {
            List<String> units = jdbc.queryForList(
                    "SELECT unit FROM catalog_templates WHERE trade = ? AND name = ? AND type = 'WORK'", String.class,
                    line.trade().name(), line.name());
            assertThat(units).as(line.trade() + " / " + line.name()).contains(UnitNormalizer.normalize(line.unit()).name());
        }
    }

    @Test
    void theExampleFollowsHisTrade_tilesWhenNoneMatches() {
        assertThat(AssistantExampleProbe.forTrades(Set.of(Trade.PAINTER))).isEqualTo("PAINTER");
        assertThat(AssistantExampleProbe.forTrades(Set.of(Trade.ELECTRICAL, Trade.PLUMBING))).isEqualTo("ELECTRICAL");
        assertThat(AssistantExampleProbe.forTrades(Set.of(Trade.PLUMBING))).isEqualTo("PLUMBING");
        assertThat(AssistantExampleProbe.forTrades(Set.of(Trade.TILING, Trade.PAINTER))).isEqualTo("TILING");
        assertThat(AssistantExampleProbe.forTrades(Set.of(Trade.DRYWALL))).isEqualTo("TILING");
        assertThat(AssistantExampleProbe.forTrades(Set.of())).isEqualTo("TILING");
    }
}
