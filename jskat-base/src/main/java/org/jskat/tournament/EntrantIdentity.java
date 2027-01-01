package org.jskat.tournament;

import java.util.Map;

/**
 * Stable tournament identity. Bump implementationVersion for every change in play
 * (including fixes), configurationId for changed settings. Names, catalog order
 * and unrelated application updates never require a bump.
 */
public record EntrantIdentity(String aiId, String implementationVersion, String configurationId,
                              String modelRelease, Map<String, String> checksums) {
    public EntrantIdentity {
        if (aiId == null || aiId.isBlank() || implementationVersion == null || implementationVersion.isBlank()
                || configurationId == null || configurationId.isBlank()) {
            throw new IllegalArgumentException("AI ID, implementation version and configuration ID are required");
        }
        checksums = Map.copyOf(checksums);
    }

    public EntrantIdentity(String aiId, String implementationVersion, String configurationId) {
        this(aiId, implementationVersion, configurationId, null, Map.of());
    }
}
