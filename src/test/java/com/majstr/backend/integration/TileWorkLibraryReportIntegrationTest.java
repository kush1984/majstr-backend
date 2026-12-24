package com.majstr.backend.integration;

import com.majstr.backend.service.TileWork;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every library name a tile word could reach, from a database built by the migrations alone, sorted into «laying» /
 * «grout» / «neither» by {@link TileWork} — the list the owner reviews, written to build/tile-work-library.txt.
 * A name the library will never mean as laying must stay out: a few are pinned below.
 */
class TileWorkLibraryReportIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;

    @Test
    void theLibrarySortedByTheOnePredicate() throws Exception {
        TreeSet<String> names = new TreeSet<>(jdbc.queryForList("""
                SELECT name FROM catalog_templates
                WHERE name ~* '(плитк|облицюв|керамограніт|мозаїк|укладк|клінкер|швів|затир)'
                UNION SELECT name FROM estimate_template_items
                WHERE name ~* '(плитк|облицюв|керамограніт|мозаїк|укладк|клінкер|швів|затир)'
                """, String.class));
        List<String> out = new ArrayList<>();
        out.add("== УКЛАДАННЯ ПЛИТКИ (рахується) ==");
        names.stream().filter(TileWork::laying).forEach(out::add);
        out.add("");
        out.add("== ЗАТИРАННЯ ==");
        names.stream().filter(TileWork::grout).forEach(out::add);
        out.add("");
        out.add("== МИТТЯ ==");
        names.stream().filter(TileWork::washing).forEach(out::add);
        out.add("");
        out.add("== НЕ РАХУЄТЬСЯ ==");
        names.stream().filter(n -> !TileWork.laying(n) && !TileWork.grout(n) && !TileWork.washing(n)).forEach(out::add);
        Path file = Path.of("build", "tile-work-library.txt");
        Files.createDirectories(file.getParent());
        Files.write(file, out, StandardCharsets.UTF_8);

        assertThat(names).isNotEmpty();
        assertThat(names.stream().filter(TileWork::laying)).contains("Укладання плитки 300х600");
        assertThat(names.stream().filter(TileWork::laying)).noneMatch(n -> n.toLowerCase().contains("тротуарн")
                || n.toLowerCase().contains("підготов") || n.toLowerCase().contains("сайдинг"));
    }
}
