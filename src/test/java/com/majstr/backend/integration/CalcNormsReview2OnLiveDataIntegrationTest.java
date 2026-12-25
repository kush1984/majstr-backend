package com.majstr.backend.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V254 over the rows a clean database never has: a master's own grout figure on mosaic, and a library row that
 * moved before the deploy. Runs the real migrations against a throwaway database seeded at V253, then migrates
 * to V254 only (docs/calc-norms-review-2.md).
 */
class CalcNormsReview2OnLiveDataIntegrationTest extends IntegrationTestBase {

    private static final String DB = "majstr_before_v254";
    private static final String OWNER = "dddddddd-0000-0000-0000-000000000254";
    private static final String GROUT = "TILE_GROUT";
    private static final List<String> MOSAIC = List.of("укладання мозаїки", "облицювання мозаїкою обсягів",
            "облицювання мозаїкою (великі обсяги)", "облицювання радіусних поверхонь мозаїкою",
            "ремонт облицювання з мозаїки");

    private static JdbcTemplate db;

    @BeforeAll
    static void migrateToV253_seed_thenUpgrade() throws SQLException {
        String user = POSTGRES.getUsername();
        String pass = POSTGRES.getPassword();
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), user, pass);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB);
            st.execute("CREATE DATABASE " + DB);
        }
        String url = "jdbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getFirstMappedPort() + "/" + DB;
        db = new JdbcTemplate(new DriverManagerDataSource(url, user, pass));

        migrate(url, user, pass, "253");

        db.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, phone,
                                   company_name, referral_code)
                VALUES (?::uuid, 'v254@majstr.test', 'v254@majstr.test', 'x', 'Майстер', '+380', 'ФОП', 'V254OWN1')
                """, OWNER);
        fork("укладання мозаїки", new BigDecimal("0.6"));
        // A library row that is no longer where it shipped.
        db.update("""
                UPDATE material_norm n SET qty_per_unit = 0.25
                  FROM material m
                 WHERE m.id = n.material_id AND m.code = ? AND n.owner_id IS NULL
                   AND n.name_key = 'укладання керамограніту на вулиці'
                """, GROUT);

        migrate(url, user, pass, "254");
    }

    private static void migrate(String url, String user, String pass, String target) {
        Flyway.configure().dataSource(url, user, pass)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(target))
                .load().migrate();
    }

    /** What `saveOwn` writes: a copy of the shipped row carrying the coefficient he typed. */
    private static void fork(String nameKey, BigDecimal ownQty) {
        int inserted = db.update("""
                INSERT INTO material_norm (id, owner_id, trade, name_key, unit, material_id,
                                           qty_per_unit, basis, default_param, baseline_param,
                                           waste_percent, sort_order)
                SELECT gen_random_uuid(), ?::uuid, n.trade, n.name_key, n.unit, n.material_id,
                       ?::numeric, n.basis, n.default_param, n.baseline_param, n.waste_percent, n.sort_order
                  FROM material_norm n JOIN material m ON m.id = n.material_id
                 WHERE n.owner_id IS NULL AND n.name_key = ? AND m.code = ?
                """, OWNER, ownQty, nameKey, GROUT);
        assertThat(inserted).as("a shipped grout norm on «%s» to fork", nameKey).isEqualTo(1);
    }

    @Test
    void theFiveMosaicRowsMoveToOnePointThree_atATwoMillimetreJoint() {
        for (String key : MOSAIC) {
            assertThat(shipped(key, "qty_per_unit")).as(key).isEqualByComparingTo("1.3");
            assertThat(shipped(key, "baseline_param")).as(key).isEqualByComparingTo("2");
        }
    }

    /** «Затирання швів у декоративній плитці, мозаїці» names no format: it stays (owner, 2026-12-25). */
    @Test
    void theDecorativeTileGroutingStays() {
        assertThat(shipped("затирання швів у декоративній плитці, мозаїці", "qty_per_unit"))
                .isEqualByComparingTo("0.6");
        assertThat(shippedOrNull("затирання швів у декоративній плитці, мозаїці", "baseline_param")).isNull();
    }

    @Test
    void clinkerFloorMovesToTwoPointOne() {
        assertThat(shipped("укладання клінкерної підлогової плитки", "qty_per_unit")).isEqualByComparingTo("2.1");
    }

    /** Precondition, not self-check (the V176 lesson): a row that moved since is left as it is. */
    @Test
    void aLibraryRowThatMovedSinceIsLeftAlone() {
        assertThat(shipped("укладання керамограніту на вулиці", "qty_per_unit")).isEqualByComparingTo("0.25");
    }

    @Test
    void aMastersOwnFigureIsNeverRewritten() {
        assertThat(db.queryForObject("""
                SELECT n.qty_per_unit FROM material_norm n JOIN material m ON m.id = n.material_id
                 WHERE n.owner_id = ?::uuid AND n.name_key = 'укладання мозаїки' AND m.code = ?
                """, BigDecimal.class, OWNER, GROUT)).isEqualByComparingTo("0.6");
    }

    @Test
    void bothPlastersOverMeshGetOneMeshRow() {
        for (String key : List.of("штукатурка стін ручна понад 5 см (у кілька шарів, по сітці)",
                "штукатурка фасаду цементно-вапняна по сітці")) {
            List<BigDecimal> mesh = db.queryForList("""
                    SELECT n.qty_per_unit FROM material_norm n JOIN material m ON m.id = n.material_id
                     WHERE n.owner_id IS NULL AND n.name_key = ? AND m.code = 'MESH_FIBERGLASS'
                       AND n.basis = 'QUANTITY'
                    """, BigDecimal.class, key);
            assertThat(mesh).as(key).singleElement().satisfies(q -> assertThat(q).isEqualByComparingTo("1.1"));
        }
    }

    private BigDecimal shipped(String nameKey, String column) {
        BigDecimal value = shippedOrNull(nameKey, column);
        assertThat(value).as("%s of «%s»", column, nameKey).isNotNull();
        return value;
    }

    private BigDecimal shippedOrNull(String nameKey, String column) {
        return db.queryForObject("SELECT n." + column + """
                 FROM material_norm n JOIN material m ON m.id = n.material_id
                 WHERE n.owner_id IS NULL AND n.name_key = ? AND m.code = ?
                """, BigDecimal.class, nameKey, GROUT);
    }
}
