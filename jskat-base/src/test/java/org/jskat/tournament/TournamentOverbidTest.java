package org.jskat.tournament;

import org.jskat.ai.ml.InferencePolicy;
import org.jskat.ai.ml.MLPlayer;
import org.jskat.ai.ml.ModelManager;
import org.jskat.ai.newalgorithm.AlgorithmAI;
import org.jskat.util.Card;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TournamentOverbidTest {
    @ParameterizedTest
    @EnumSource(InferencePolicy.class)
    void densePlayerLimitsTheLossAfterBiddingAboveAllEstimatedPickupContractValues(InferencePolicy policy) {
        var models = new ModelManager().inspectLocalAvailability().resolvedModelSet();
        assumeTrue(models != null && "1.4.0".equals(models.version()), "Requires local model release 1.4.0");
        var dense = new Entrant(new EntrantIdentity("test-dense", "1", "default"), "Dense",
                () -> new MLPlayer(models, policy));
        // Fix the opponent's bidding so rearhand must bid 54 on every replay.
        var opponent = new Entrant(new EntrantIdentity("test-bidder", "1", "fixed"), "Bidder",
                () -> new AlgorithmAI() {
                    @Override public int bidMore(int nextBid) { return nextBid <= 50 ? nextBid : 0; }
                    @Override public boolean holdBid(int bid) { return bid <= 50; }
                });
        var entrants = List.of(opponent, dense);
        var deal = new Deal(
                List.of(Card.CJ, Card.D7, Card.HA, Card.DQ, Card.CQ, Card.D8, Card.C8, Card.S8, Card.C7, Card.S7),
                List.of(Card.CT, Card.ST, Card.HK, Card.D9, Card.SA, Card.HQ, Card.H9, Card.H8, Card.HT, Card.CK),
                List.of(Card.DJ, Card.C9, Card.DA, Card.CA, Card.S9, Card.DT, Card.SK, Card.SJ, Card.HJ, Card.H7),
                List.of(Card.SQ, Card.DK));

        for (int seating : List.of(1, 5)) {
            var attempt = Comparison.play(new GameId(31, 0, 1, seating), deal, entrants);
            assertNull(attempt.failure(), () -> String.valueOf(attempt.failure()));
            assertEquals(new GameOutcome(2, -108), attempt.outcome());
        }
    }
}
