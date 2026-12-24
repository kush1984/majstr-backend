package com.majstr.backend.service;

import com.majstr.backend.dto.EstimateItemResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** «Помічник»'s quality counters (iteration-assistant-6): the estimate as sent against the lines it made, by line id. */
class AssistantMemoryServiceTest {

    @Test
    void theSentEstimateIsCountedAgainstWhatItMade() {
        UUID same = UUID.randomUUID(), moreQty = UUID.randomUUID(), renamed = UUID.randomUUID(), gone = UUID.randomUUID();
        List<AssistantMemoryService.Composed> composed = List.of(
                new AssistantMemoryService.Composed(same, "Демонтаж плитки", new BigDecimal("14")),
                new AssistantMemoryService.Composed(moreQty, "Укладання плитки 300х600", new BigDecimal("14")),
                new AssistantMemoryService.Composed(renamed, "Затирання швів", new BigDecimal("14")),
                new AssistantMemoryService.Composed(gone, "Фарбування стелі", new BigDecimal("4")));
        List<EstimateItemResponse> sent = List.of(item(same, "Демонтаж плитки", "14.000"),
                item(moreQty, "Укладання плитки 300х600", "16"), item(renamed, "Заповнення швів цементною сумішшю", "14"),
                item(UUID.randomUUID(), "Прибирання", "1"));

        AssistantMemoryService.Counts c = AssistantMemoryService.compare(composed, sent);

        assertThat(c).isEqualTo(new AssistantMemoryService.Counts(1, 1, 1, 1, 1));
    }

    @Test
    void aMismatchIsNeverMuted_forgotByRule_cheapByTheWorksName() {
        assertThat(SecondEyeService.ruleKey("MISMATCH", "mismatch:" + UUID.randomUUID(), "Затирання швів")).isNull();
        assertThat(SecondEyeService.ruleKey("FORGOT", "forgot:protect", "Захист підлоги картоном")).isEqualTo("forgot:protect");
        // The same work in two estimates (two line ids) is one hint to mute.
        assertThat(SecondEyeService.ruleKey("CHEAP", "cheap:" + UUID.randomUUID(), "Укладання плитки 300х600"))
                .isEqualTo(SecondEyeService.ruleKey("CHEAP", "cheap:" + UUID.randomUUID(), "укладання  плитки 300х600"));
    }

    private static EstimateItemResponse item(UUID id, String name, String qty) {
        EstimateItemResponse i = mock(EstimateItemResponse.class);
        when(i.id()).thenReturn(id);
        when(i.name()).thenReturn(name);
        when(i.quantity()).thenReturn(new BigDecimal(qty));
        return i;
    }
}
