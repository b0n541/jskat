package org.jskat.tournament;

import java.util.List;

/** A version identifies the rules used to play a scheduled game. */
record TournamentPreset(String id, int version, Runner runner) {
    static final TournamentPreset STANDARD =
            new TournamentPreset(TournamentGame.PRESET_ID, TournamentGame.PRESET_VERSION, Comparison::play);

    @FunctionalInterface
    interface Runner {
        GameAttempt play(GameId id, Deal deal, List<Entrant> entrants);
    }

    boolean matches(TournamentRecord record) {
        return id.equals(record.presetId()) && version == record.presetVersion();
    }
}
