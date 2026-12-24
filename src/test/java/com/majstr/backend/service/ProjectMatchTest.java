package com.majstr.backend.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Which heard address names which object — code's match (owner's fixes, 2026-12-23). */
class ProjectMatchTest {

    @Test
    void theStreetAndItsNumber_nameTheObject_anotherNumberDoesNot() {
        assertThat(ProjectMatch.sameObject("вул. Садова 14", null, "Квартира, Садова 14", null)).isTrue();
        assertThat(ProjectMatch.sameObject("Садова, 14", null, "Ванна", "вул. Садова 14, кв. 7")).isTrue();
        assertThat(ProjectMatch.sameObject("Садова 41", null, "Квартира, Садова 14", null)).isFalse();
        assertThat(ProjectMatch.sameObject("Липова 14", null, "Квартира, Садова 14", null)).isFalse();
    }

    @Test
    void aRoomWordAloneNamesNothing_twoPlaceWordsDo() {
        assertThat(ProjectMatch.sameObject(null, "Ванна", "Ванна, Садова 14", null)).isFalse();
        assertThat(ProjectMatch.sameObject(null, "Будинок Петренків Брюховичі", "Петренки, Брюховичі", null)).isTrue();
        assertThat(ProjectMatch.sameObject(null, "Кухня", "Кухня, Липова 3", null)).isFalse();
    }
}
