package org.jskat.tournament;

/** Zero-based declarer position and signed game value. A pass has no declarer. */
public record GameOutcome(Integer declarer, int value) {
    public GameOutcome {
        if (declarer == null ? value != 0 : declarer < 0 || declarer > 2 || value == 0) {
            throw new IllegalArgumentException("Invalid declarer or game value");
        }
    }
}
