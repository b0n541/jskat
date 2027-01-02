package org.jskat.tournament;

import com.fasterxml.jackson.annotation.JsonProperty;

/** One-based deal and seating, zero-based indices in saved entrant order. */
public record GameId(int deal, @JsonProperty(required = true) int first, int second, int seating) {
    static final GameId FIRST = new GameId(1, 0, 1, 1);

    GameId next(int entrants) {
        if (seating < Comparison.SEATING_COUNT) return new GameId(deal, first, second, seating + 1);
        if (second + 1 < entrants) return new GameId(deal, first, second + 1, 1);
        if (first + 2 < entrants) return new GameId(deal, first + 1, first + 2, 1);
        return new GameId(deal + 1, 0, 1, 1);
    }
}
