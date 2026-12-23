package com.majstr.backend.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The paths {@link IdempotentWriteFilter} replays are a contract with the PWA (deep review B5, 2026-12-23): every
 * write the PWA sends through {@code sendOnce} must be one of them, or a retry after a lost answer makes it twice.
 * Frozen here and copied verbatim into {@code majstr-pwa/src/api/contract/}, where {@code sendOncePaths.test.ts}
 * holds each {@code sendOnce} call to it. Regenerate with {@code -Dcontract.update=true}.
 */
class IdempotentPathsContractTest {

    private static final Path SNAPSHOT = Path.of("src/test/resources/contract/idempotent-paths.json");

    @Test
    void theReplayedPathsMatchTheCommittedSnapshot() throws Exception {
        String now = IdempotentWriteFilter.PATHS.stream().sorted().map(p -> "  \"" + p + "\"")
                .collect(Collectors.joining(",\n", "[\n", "\n]\n"));
        if (Boolean.getBoolean("contract.update")) {
            Files.writeString(SNAPSHOT, now, StandardCharsets.UTF_8);
        }
        assertThat(Files.readString(SNAPSHOT, StandardCharsets.UTF_8))
                .as("IdempotentWriteFilter.PATHS changed: run with -Dcontract.update=true and copy the file into "
                        + "majstr-pwa/src/api/contract/idempotent-paths.json")
                .isEqualTo(now);
    }
}
