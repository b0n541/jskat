package org.jskat.tournament;

import org.jskat.ai.rnd.AIPlayerRND;
import org.jskat.util.Card;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ComparisonTest {
    private static final GameOutcome PASS = new GameOutcome(null, 0);

    @Test
    void losingDeclarerAndDefendingCopyBothScoreForFirstEntrant() {
        var outcomes = List.of(new GameOutcome(0, -36), PASS, PASS, PASS, PASS, PASS);
        var result = Comparison.rate(Comparison.INITIAL_RATING, Comparison.INITIAL_RATING, outcomes).orElseThrow();

        assertEquals(-46, result.firstPoints());
        assertEquals(40, result.secondPoints());
        assertEquals(1492, result.firstRating());
        assertEquals(1508, result.secondRating());
    }

    @Test
    void bothDefendingCopiesScoreButTheWinningMarginDoesNotAffectElo() {
        var outcomes = List.of(new GameOutcome(2, -36), PASS, PASS, PASS, PASS, PASS);
        var win = Comparison.rate(1500, 1500, outcomes).orElseThrow();
        assertEquals(new Comparison.Result(80, -86, 1508, 1492), win);
    }

    @Test
    void equalDeclarerWinsDrawTheComparison() {
        var outcomes = List.of(new GameOutcome(0, 18), PASS, PASS, PASS, PASS, new GameOutcome(1, 18));
        var draw = Comparison.rate(1500, 1500, outcomes).orElseThrow();
        assertEquals(new Comparison.Result(68, 68, 1500, 1500), draw);
    }

    @Test
    void sixPassesRateOneDrawOnlyAfterTheLastMissingOutcomeArrives() {
        var outcomes = new ArrayList<>(List.of(PASS, PASS, PASS, PASS, PASS));
        assertTrue(Comparison.rate(1300, 1700, outcomes).isEmpty());
        outcomes.add(1, null);
        assertTrue(Comparison.rate(1300, 1700, outcomes).isEmpty());

        outcomes.set(1, PASS);
        var draw = Comparison.rate(1300, 1700, outcomes).orElseThrow();
        assertEquals(1306.5454545454545, draw.firstRating(), 1e-12);
        assertEquals(1693.4545454545455, draw.secondRating(), 1e-12);
    }

    @Test
    void allSixSeatingsUseTheSameHandsWithoutReplacingPassedGames() {
        var cards = List.of(Card.values());
        var deal = new Deal(cards.subList(0, 10), cards.subList(10, 20),
                cards.subList(20, 30), cards.subList(30, 32));
        var hands = List.of(deal.forehand(), deal.middlehand(), deal.rearhand());
        var players = new ArrayList<PassingPlayer>();
        var entrants = List.of(entrant("A", players), entrant("B", players));
        int seating = 0;
        for (String expected : List.of("AAB", "ABA", "BAA", "ABB", "BAB", "BBA")) {
            players.clear();
            var id = new GameId(1, 0, 1, ++seating);
            assertEquals(new GameAttempt(id, PASS, null), Comparison.play(id, deal, entrants));
            assertEquals(3, players.size());
            for (var player : players) {
                int seat = player.position();
                assertEquals(expected.charAt(seat), player.name.charAt(0));
                assertEquals(EnumSet.copyOf(hands.get(seat)), player.hand());
            }
        }
    }

    private static Entrant entrant(String name, List<PassingPlayer> players) {
        return new Entrant(new EntrantIdentity(name, "1", "default"), name, () -> {
            var player = new PassingPlayer(name);
            players.add(player);
            return player;
        });
    }

    private static class PassingPlayer extends AIPlayerRND {
        private final String name;

        PassingPlayer(String name) {
            this.name = name;
        }

        int position() {
            return knowledge.getPlayerPosition().getOrder();
        }

        EnumSet<Card> hand() {
            var hand = EnumSet.noneOf(Card.class);
            knowledge.getOwnCards().forEach(hand::add);
            return hand;
        }

        @Override public int bidMore(int bid) { return 0; }
        @Override public boolean holdBid(int bid) { return false; }
    }
}
