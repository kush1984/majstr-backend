package com.majstr.backend.service;

import com.majstr.backend.entity.Trade;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Test access to the package-private examples of «Спробувати на прикладі» (review 5). */
public final class AssistantExampleProbe {

    public record Line(Trade trade, String name, String unit) {}

    private AssistantExampleProbe() {
    }

    public static List<Line> lines() {
        List<Line> out = new ArrayList<>();
        for (AssistantService.Example e : AssistantService.Example.values()) {
            e.items.forEach(s -> out.add(new Line(e.trade(), s.name(), s.unit())));
        }
        return out;
    }

    public static String forTrades(Collection<Trade> trades) {
        return AssistantService.Example.forTrades(trades).name();
    }
}
