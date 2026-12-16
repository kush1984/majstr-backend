package com.majstr.backend.dto;

import java.util.List;
import java.util.UUID;

/**
 * The object a public calculator's result became after sign-up. {@code estimateId} is null on a replay of a
 * create that already landed; {@code missing} names the positions his catalog lacks («name — qty unit»),
 * which are in the object's description instead of the estimate.
 */
public record CalculatorObjectResponse(UUID projectId, UUID estimateId, List<String> missing) {}
