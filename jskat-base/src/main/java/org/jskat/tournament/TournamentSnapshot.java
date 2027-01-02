package org.jskat.tournament;

import java.util.List;

public record TournamentSnapshot(State state, int activeGames, int savedGames, int totalGames, int ratedComparisons,
                                 int totalComparisons, GameId firstMissing, List<Standing> standings,
                                 List<String> problems, long usedBytes, List<EloSample> eloHistory) {
    public TournamentSnapshot(State state, int activeGames, int savedGames, int totalGames, int ratedComparisons,
                              int totalComparisons, GameId firstMissing, List<Standing> standings,
                              List<String> problems) {
        this(state, activeGames, savedGames, totalGames, ratedComparisons, totalComparisons, firstMissing,
                standings, problems, 0, List.of());
    }

    public TournamentSnapshot {
        problems = List.copyOf(problems);
        standings = List.copyOf(standings);
        eloHistory = List.copyOf(eloHistory);
    }

    public enum State { RUNNING, PAUSING, PAUSED, COMPLETED }

    /** Ratings in the same entrant order as the standings. */
    public record EloSample(int completedComparisons, List<Double> ratings) {
        public EloSample {
            ratings = List.copyOf(ratings);
        }
    }

    public record Standing(EntrantIdentity entrant, double rating, int wins, int draws, int losses) {
        Standing rated(double nextRating, int ownPoints, int otherPoints) {
            return new Standing(entrant, nextRating, wins + (ownPoints > otherPoints ? 1 : 0),
                    draws + (ownPoints == otherPoints ? 1 : 0), losses + (ownPoints < otherPoints ? 1 : 0));
        }
    }
}
