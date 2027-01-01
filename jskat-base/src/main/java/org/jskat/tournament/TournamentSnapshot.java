package org.jskat.tournament;

import java.util.List;

public record TournamentSnapshot(State state, int activeGames, int savedGames, int totalGames, int ratedComparisons,
                                 int totalComparisons, GameId firstMissing, List<Standing> standings, List<String> problems) {
    public TournamentSnapshot {
        problems = List.copyOf(problems);
        standings = List.copyOf(standings);
    }

    public enum State { RUNNING, PAUSING, PAUSED, COMPLETED }

    public record Standing(EntrantIdentity entrant, double rating, int wins, int draws, int losses) {
        Standing rated(double nextRating, int ownPoints, int otherPoints) {
            return new Standing(entrant, nextRating, wins + (ownPoints > otherPoints ? 1 : 0),
                    draws + (ownPoints == otherPoints ? 1 : 0), losses + (ownPoints < otherPoints ? 1 : 0));
        }
    }
}
