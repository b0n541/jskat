package org.jskat.tournament;

import org.jskat.util.SkatConstants;

import java.util.List;
import java.util.Optional;

/** Six seatings of one pair on the same deal. A denotes the first entrant, B the second. */
public final class Comparison {
    public static final double INITIAL_RATING = 1500;
    private static final List<String> SEATINGS = List.of("AAB", "ABA", "BAA", "ABB", "BAB", "BBA");

    static final int SEATING_COUNT = SEATINGS.size();

    private Comparison() {}

    /** Play only the requested seating so missing games can be retried independently. */
    public static GameAttempt play(GameId id, Deal deal, List<Entrant> entrants) {
        var seating = SEATINGS.get(id.seating() - 1);
        var seats = seating.chars()
                .mapToObj(side -> entrants.get(side == 'A' ? id.first() : id.second()).factory())
                .toList();
        return TournamentGame.play(id, deal, seats);
    }

    public record Result(int firstPoints, int secondPoints, double firstRating, double secondRating) {}

    /** Rate saved outcomes in seating order, using both entrants' pre-comparison ratings. */
    public static Optional<Result> rate(double firstRating, double secondRating, List<GameOutcome> outcomes) {
        if (outcomes.size() != SEATING_COUNT) {
            return Optional.empty();
        }
        int first = 0;
        int second = 0;
        for (int i = 0; i < SEATING_COUNT; i++) {
            var outcome = outcomes.get(i);
            if (outcome == null) {
                return Optional.empty();
            }
            if (outcome.declarer() == null) {
                continue;
            }
            for (int seat = 0; seat < 3; seat++) {
                int points = SkatConstants.getTournamentGameValue(seat == outcome.declarer(), outcome.value(), 3);
                if (SEATINGS.get(i).charAt(seat) == 'A') {
                    first += points;
                } else {
                    second += points;
                }
            }
        }
        double score = first > second ? 1 : first == second ? 0.5 : 0;
        double expected = 1 / (1 + Math.pow(10, (secondRating - firstRating) / 400));
        double transfer = 16 * (score - expected);
        return Optional.of(new Result(first, second, firstRating + transfer, secondRating - transfer));
    }
}
