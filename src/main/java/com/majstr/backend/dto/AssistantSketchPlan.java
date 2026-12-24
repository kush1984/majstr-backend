package com.majstr.backend.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * «Скласти кошторис?» (iteration-assistant-3): what the measurements already say, the kinds of work he may tick (his
 * own first) and the few questions each asks — all decided by code ({@code SketchRecipes}), the PWA only renders it.
 *
 * @param summary   the measured object at a glance
 * @param trades    the chips, in the order the work is done; {@code selected} = ticked by default (his own trades)
 * @param questions every question of every chip ({@code trade} = its chip; null = asked whatever is ticked — the
 *                  ceiling height when walls came without one)
 */
public record AssistantSketchPlan(UUID projectId, String projectName, Summary summary, List<Trade> trades,
                                  List<Question> questions) {

    /** @param height the rooms' height, metres; null = not measured (then the height is asked) */
    public record Summary(int rooms, BigDecimal floor, BigDecimal walls, BigDecimal ceilings, int windows, int doors,
                          BigDecimal height) {}

    /**
     * @param mine      one of his profile trades — «Твоє»
     * @param questions how many questions ticking it adds («без питань», «1 питання»)
     * @param ownPrices he has his own price for at least one of its works; false = «орієнтовно» by the oblast
     */
    public record Trade(String key, String label, boolean mine, boolean selected, int questions, boolean ownPrices) {}

    /**
     * @param kind    YES_NO / CHOICE / NUMBER / COUNTS («−/+» per room) / ROOMS (on/off per room)
     * @param value   the typical choice (YES_NO, CHOICE)
     * @param number  the typical number (NUMBER), «типово — виправ»
     */
    public record Question(String key, String trade, String kind, String title, List<Option> options, String value,
                           BigDecimal number, List<Row> rows) {}

    public record Option(String key, String label) {}

    /** @param what SOCKETS / SWITCHES / LIGHTS / WATER / DRAIN (COUNTS) or FLOOR / WALLS / APRON (ROOMS, n = 0/1) */
    public record Row(UUID room, String roomName, String what, int n) {}
}
