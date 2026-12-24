package com.majstr.backend.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The one tile predicate (owner's fixes, 2026-12-23): «кладка» excludes only as a word, never inside «укладка». */
class TileWorkTest {

    @Test
    void ukladka_isLaying_masonryIsNot() {
        assertThat(TileWork.laying("Укладка плитки на підлогу")).isTrue();
        assertThat(TileWork.laying("Укладка плитки 600х600")).isTrue();
        assertThat(TileWork.laying("Кладка цегли")).isFalse();
        assertThat(TileWork.laying("Цегляна кладка під плитку")).isFalse();
    }
}
