package com.majstr.backend.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** V253: the ordinary tile grout is filed under «Затирання швів», not «Облицювання сходів». */
class GroutSectionMigrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;

    @Test
    void theLibraryGrout_isUnderTheGroutSection() {
        assertThat(jdbc.queryForList("""
                SELECT category FROM catalog_templates
                WHERE trade = 'TILING' AND name = 'Затирання швів від 3 мм цементною сумішшю'
                """, String.class)).containsOnly("Затирання швів");
    }
}
