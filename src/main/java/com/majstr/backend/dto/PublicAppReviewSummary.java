package com.majstr.backend.dto;

import java.math.BigDecimal;

/**
 * «★ 4,9 з 5 — оцінка майстрів» over the landing's review cards: EVERY published rating (a published one
 * always carries consent — a CHECK), not only the cards the list returns. {@code average} is null at zero.
 */
public record PublicAppReviewSummary(long count, BigDecimal average) {}
