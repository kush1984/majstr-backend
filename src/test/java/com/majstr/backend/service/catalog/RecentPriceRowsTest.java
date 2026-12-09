package com.majstr.backend.service.catalog;

import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateItemRepository.PerMasterPriceRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

/** Two months when enough masters priced a position there, six otherwise — per position (2026-12-09). */
@ExtendWith(MockitoExtension.class)
class RecentPriceRowsTest {

    @Mock EstimateItemRepository repository;

    private record Row(UUID masterId, String rawKey, BigDecimal perMasterMedianPrice) implements PerMasterPriceRow {
        public UUID getMasterId() { return masterId; }
        public String getRawKey() { return rawKey; }
        public String getName() { return rawKey; }
        public String getCategory() { return null; }
        public String getType() { return "WORK"; }
        public String getUnit() { return "M2"; }
        public BigDecimal getPerMasterMedianPrice() { return perMasterMedianPrice; }
        public Instant getFirstSeen() { return Instant.now(); }
        public String getRegion() { return null; }
    }

    private static Row row(UUID master, String key, String price) {
        return new Row(master, key, new BigDecimal(price));
    }

    @Test
    void aPositionWithThreeMastersInTwoMonths_takesOnlyThoseRows_aRarerOneFallsBackToSix() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), d = UUID.randomUUID();
        given(repository.aggregatePerMasterWorkPrices(2)).willReturn(List.of(
                row(a, "плитка", "800"), row(b, "плитка", "820"), row(c, "плитка", "780"),
                row(a, "рідкісна", "300")));
        given(repository.aggregatePerMasterWorkPrices(6)).willReturn(List.of(
                row(a, "плитка", "600"), row(b, "плитка", "620"), row(c, "плитка", "580"), row(d, "плитка", "590"),
                row(a, "рідкісна", "280"), row(b, "рідкісна", "260"), row(d, "рідкісна", "270")));

        List<PerMasterPriceRow> rows = new RecentPriceRows(repository).load(PerMasterPriceRow::getRawKey);

        assertThat(rows.stream().filter(r -> r.getRawKey().equals("плитка")).map(PerMasterPriceRow::getPerMasterMedianPrice))
                .extracting(BigDecimal::intValue).containsExactlyInAnyOrder(800, 820, 780);
        assertThat(rows.stream().filter(r -> r.getRawKey().equals("рідкісна")).map(PerMasterPriceRow::getPerMasterMedianPrice))
                .extracting(BigDecimal::intValue).containsExactlyInAnyOrder(280, 260, 270);
    }
}
