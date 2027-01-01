package org.jskat.tournament;

/** One-based deal and seating, zero-based indices in saved entrant order. */
public record GameId(int deal, int first, int second, int seating) {
    static final GameId FIRST = new GameId(1, 0, 1, 1);

    GameId next(int entrants) {
        if (seating < 6) return new GameId(deal, first, second, seating + 1);
        if (second + 1 < entrants) return new GameId(deal, first, second + 1, 1);
        if (first + 2 < entrants) return new GameId(deal, first + 1, first + 2, 1);
        return new GameId(deal + 1, 0, 1, 1);
    }
}
