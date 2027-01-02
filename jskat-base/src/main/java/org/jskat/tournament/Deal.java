package org.jskat.tournament;

import org.jskat.util.Card;
import org.jskat.util.CardDeck;

import java.util.EnumSet;
import java.util.List;

/** Immutable hands shared by every seating on this deal. */
public record Deal(List<Card> forehand, List<Card> middlehand, List<Card> rearhand, List<Card> skat) {
    public Deal {
        forehand = List.copyOf(forehand);
        middlehand = List.copyOf(middlehand);
        rearhand = List.copyOf(rearhand);
        skat = List.copyOf(skat);
        var cards = EnumSet.noneOf(Card.class);
        cards.addAll(forehand);
        cards.addAll(middlehand);
        cards.addAll(rearhand);
        cards.addAll(skat);
        if (forehand.size() != 10 || middlehand.size() != 10 || rearhand.size() != 10
                || skat.size() != 2 || cards.size() != 32) {
            throw new IllegalArgumentException("Expected three hands and a skat covering 32 distinct cards");
        }
    }

    static Deal fromDeck(List<Card> deck) {
        return new Deal(deck.subList(0, 10), deck.subList(10, 20), deck.subList(20, 30), deck.subList(30, deck.size()));
    }

    CardDeck deck() {
        return new CardDeck(forehand, middlehand, rearhand, skat);
    }
}
