package org.jskat.ai.newalgorithm;

import org.jskat.data.SkatGameData.GameState;
import org.jskat.util.Card;
import org.jskat.util.CardList;
import org.jskat.util.Player;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AlgorithmSuitTest {
    @Test
    void completesDiscardWhenSuitHeuristicsSelectOnlyOneCard() {
        var player = new AlgorithmAI();
        var hand = CardList.of(Card.DK, Card.CJ, Card.SQ, Card.ST, Card.CT,
                Card.H9, Card.DJ, Card.CA, Card.S8, Card.DA);
        var skat = CardList.of(Card.SA, Card.S9);
        player.newGame(Player.FOREHAND);
        player.takeCards(hand);
        player.holdBid(18);
        player.setGameState(GameState.DISCARDING);
        player.takeSkat(skat);

        var discarded = player.discardSkat();

        var cardsAfterPickup = new CardList(hand);
        cardsAfterPickup.addAll(skat);
        assertThat(discarded).hasSize(2).doesNotHaveDuplicates()
                .contains(Card.H9).isSubsetOf(cardsAfterPickup);
    }
}
