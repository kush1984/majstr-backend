package com.majstr.backend.integration;

import com.majstr.backend.dto.CalculatedMaterialLine;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.service.MaterialCalculatorService;
import com.majstr.backend.service.MaterialCalculatorService.CalcLine;
import com.majstr.backend.service.MaterialCalculatorService.CourseLayout;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V254 through the calculator itself, on the applied library (docs/calc-norms-review-2.md): the figures a master
 * and a visitor actually get, not only the stored coefficients.
 */
class CalcNormsReview2IntegrationTest extends IntegrationTestBase {

    @Autowired MaterialCalculatorService calculator;

    private List<CalculatedMaterialLine> compute(String position, Trade trade, String area, BigDecimal jointMm) {
        CalcLine line = new CalcLine(UUID.randomUUID(), position, Unit.M2, trade, new BigDecimal(area),
                CourseLayout.STRAIGHT);
        return calculator.calculateLines(List.of(line), BigDecimal.ZERO, null, null, jointMm, null, null)
                .materials();
    }

    private static CalculatedMaterialLine named(List<CalculatedMaterialLine> lines, String prefix) {
        return lines.stream().filter(l -> l.name().startsWith(prefix)).findFirst()
                .orElseThrow(() -> new AssertionError("no «" + prefix + "» in " + lines.stream().map(CalculatedMaterialLine::name).toList()));
    }

    /** 20 m² × 2,1 = 42 kg before any allowance. */
    @Test
    void twentySquareMetresOfClinkerFloorTakeFortyTwoKilosOfGrout() {
        assertThat(named(compute("Укладання клінкерної підлогової плитки", Trade.TILING, "20", null), "Затирка")
                .baseQuantity()).isEqualByComparingTo("42");
    }

    @Test
    void mosaicTakesOnePointThreeAKilo_andAJointTypedForThisCalculationStillRescalesIt() {
        assertThat(named(compute("Укладання мозаїки", Trade.TILING, "10", null), "Затирка").baseQuantity())
                .isEqualByComparingTo("13");
        // The public calculator's own field: 3 mm against the 2 mm the figure is written for.
        assertThat(named(compute("Укладання мозаїки", Trade.TILING, "10", new BigDecimal("3")), "Затирка")
                .baseQuantity()).isEqualByComparingTo("19.5");
    }

    @Test
    void bothPlastersOverMeshBuyTheMesh_oneAndATenthPerSquareMetre() {
        assertThat(named(compute("Штукатурка стін ручна понад 5 см (у кілька шарів, по сітці)", Trade.PAINTER, "20", null),
                "Сітка скловолоконна").baseQuantity()).isEqualByComparingTo("22");
        assertThat(named(compute("Штукатурка фасаду цементно-вапняна по сітці", Trade.BUILDER, "20", null),
                "Сітка скловолоконна").baseQuantity()).isEqualByComparingTo("22");
    }
}
