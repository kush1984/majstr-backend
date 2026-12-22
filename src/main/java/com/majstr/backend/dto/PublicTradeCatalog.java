package com.majstr.backend.dto;

import java.util.List;

/**
 * One trade's library for the public «Кошторис … робіт» pages (iteration-seo-pages): the WORK positions a new
 * master's catalog starts with — category, name and unit, NO price — and the trade's default bundles as the
 * order the work is done in. The pages print a selection of it at build time (`npm run seo:snapshot`) and
 * `seo:check` compares the selection with this answer, so no position on a page is typed by hand.
 */
public record PublicTradeCatalog(String trade, List<Position> positions, List<Bundle> bundles) {

    public record Position(String category, String name, String unit) {}

    public record Bundle(String name, String description, List<Position> steps) {}
}
