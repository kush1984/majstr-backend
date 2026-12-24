package com.majstr.backend.service.importer;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The model reads, code counts (iteration-assistant-2b): the room's sizes and each position's surface come from the
 * model, the areas from here — the same on every run; a number he said wins; a missing size leaves it a question.
 */
class AssistantExtractorTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final AssistantExtractor extractor = new AssistantExtractor(null, json, new DictationExtractor(null, json));

    @Test
    void wallsAndFloorAreComputedFromTheSizesHeSaid_aSaidNumberWins_aBareDemolitionIsAsked() {
        AssistantExtractor.Heard heard = extractor.parse("""
                {"object":{"name":"Ванна, Садова 14","address":"Садова 14","clientName":""},
                 "room":{"length":2,"width":2,"height":2.5},
                 "items":[
                  {"name":"плитка на стіни","unit":"","quantity":0,"surface":"WALLS","unitPrice":0,"type":"WORK","catalogName":"Укладання плитки"},
                  {"name":"плитка на підлогу","unit":"м2","quantity":0,"surface":"FLOOR","unitPrice":0,"type":"WORK","catalogName":""},
                  {"name":"фартух","unit":"м2","quantity":1.8,"surface":"WALLS","unitPrice":0,"type":"WORK","catalogName":""},
                  {"name":"зняти плитку","unit":"","quantity":0,"surface":"","unitPrice":0,"type":"WORK","catalogName":""}]}
                """);

        assertThat(heard.quantity(0)).isEqualByComparingTo("20");   // 2 × (2 + 2) × 2,5
        assertThat(heard.quantity(1)).isEqualByComparingTo("4");    // 2 × 2
        assertThat(heard.quantity(2)).isEqualByComparingTo("1.8");  // what he said wins
        assertThat(heard.quantity(3)).isNull();                     // asked, not guessed
        assertThat(heard.catalogName(0)).isEqualTo("Укладання плитки");
        assertThat(heard.catalogName(1)).isNull();
    }

    @Test
    void noHeight_noWalls_andNonsenseSizesAreNotSizes() {
        AssistantExtractor.Heard heard = extractor.parse("""
                {"object":{"name":"","address":"","clientName":""},"room":{"length":3,"width":500,"height":0},
                 "items":[{"name":"фарбування стін","unit":"","quantity":0,"surface":"WALLS","unitPrice":0,"type":"WORK","catalogName":""}]}
                """);
        assertThat(heard.quantity(0)).isNull();
    }
}
