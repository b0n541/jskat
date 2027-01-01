package org.jskat.tournament;

/** A worker returns either an outcome or the failure that prevented it. */
public record GameAttempt(GameId id, GameOutcome outcome, Throwable failure) {
    public GameAttempt {
        if ((outcome == null) == (failure == null)) {
            throw new IllegalArgumentException("Expected either an outcome or a failure");
        }
    }
}
