package org.jskat.ai.algorithmic;

import org.jskat.ai.AbstractAIPlayer;
import org.jskat.data.GameContract;
import org.jskat.data.SkatGameData;
import org.jskat.player.ImmutablePlayerKnowledge;
import org.jskat.util.Card;
import org.jskat.util.CardList;
import org.jskat.util.GameType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implements the algorithmic a i player strategy for Skat.
 * @author Markus J. Luzius <br>
 * created: 13.05.2011 17:33:05
 */
public class AlgorithmicAIPlayer extends AbstractAIPlayer {
    /**
     * Creates an instance of this type.
     */
    public AlgorithmicAIPlayer() {
    }

    private static final Logger log = LoggerFactory.getLogger(AlgorithmicAIPlayer.class);

    private IAlgorithmicAIPlayer aiPlayer = null;
    BidEvaluator bidEvaluator = null;
    private boolean handGame;

    /*
     *
     */
    @Override
    public void prepareForNewGame() {
        bidEvaluator = null;
        handGame = false;
        log.debug("New game preparation for player <" + playerName + ">");
        aiPlayer = null;
    }

    /*
     *
     */
    @Override
    public void finalizeGame() {
        bidEvaluator = null; // not necessry any more
    }

    /*
     *
     */
    @Override
    public int bidMore(final int nextBidValue) {
        if (bidEvaluator == null) {
            bidEvaluator = new BidEvaluator(knowledge.getOwnCards());
        }
        if (bidEvaluator.getMaxBid() >= nextBidValue) {
            return nextBidValue;
        }
        return 0;
    }

    /*
     *
     */
    @Override
    public boolean holdBid(final int currBidValue) {
        if (bidEvaluator == null) {
            bidEvaluator = new BidEvaluator(knowledge.getOwnCards());
        }
        return (bidEvaluator.getMaxBid() >= currBidValue);
    }

    /*
     *
     */
    @Override
    public boolean pickUpSkat() {
        if (bidEvaluator == null) {
            bidEvaluator = new BidEvaluator(knowledge.getOwnCards());
        }
        handGame = !bidEvaluator.pickUpSkat();
        return !handGame;
    }

    /*
     *
     */
    @Override
    public GameContract announceGame() {
        if (bidEvaluator == null) {
            bidEvaluator = new BidEvaluator(knowledge.getOwnCards());
        }
        aiPlayer = new AlgorithmicSinglePlayer(this);
        return new GameContract(bidEvaluator.getSuggestedGameType(), handGame);
    }

    /*
     *
     */
    @Override
    public Card playCard() {
        if (aiPlayer == null) {
            if (knowledge.getGameType() == GameType.RAMSCH) {
                log.debug("aiPlayer is still null - setting to ramsch player");
                aiPlayer = new AlgorithmicRamschPlayer(this);
            } else {
                throw new IllegalStateException(
                        "AIPlayer has not been correctly set");
            }
        }
        log.debug("-+-+-+-+-+-+-+-+-+- Trick #" + knowledge.getNoOfTricks()
                + " - " + playerName + " is playing a card of "
                + knowledge.getOwnCards() + " (" + aiPlayer.getClass()
                + ") -+-+-+-+-+-+-+-+-+-");
        final Card c = aiPlayer.playCard();
        if (c != null && knowledge.getOwnCards().contains(c)
                && c.isAllowed(knowledge.getGameType(),
                        knowledge.getTrickCards().isEmpty() ? null : knowledge.getTrickCards().get(0),
                        knowledge.getOwnCards())) {
            return c;
        }
        log.warn("Strategy returned no legal card; selecting the first legal card");
        if (knowledge.getTrickCards().size() < 1) {
            return knowledge.getOwnCards().get(0);
        }
        for (final Card c2 : knowledge.getOwnCards()) {
            if (c2.isAllowed(knowledge.getGameType(), knowledge.getTrickCards()
                    .get(0), knowledge.getOwnCards())) {
                return c2;
            }
        }
        log.warn("no valid card found!");
        return knowledge.getOwnCards().get(0);
    }

    @Override
    public CardList getCardsToDiscard() {
        // Before the declarer announces a standard contract the game type is still unknown.
        // The DISCARDING phase distinguishes this from Schieberamsch.
        if (knowledge.getGameState() == SkatGameData.GameState.DISCARDING
                && knowledge.getGameType() == null) {
            if (bidEvaluator == null) bidEvaluator = new BidEvaluator(knowledge.getOwnCards());
            aiPlayer = new AlgorithmicSinglePlayer(this);
            return aiPlayer.discardSkat(bidEvaluator);
        }
        if (aiPlayer == null || !(aiPlayer instanceof AlgorithmicSinglePlayer)) {
            if (knowledge.getGameType() == null
                    || knowledge.getGameType() == GameType.RAMSCH) {
                log.debug("GameType = "
                        + knowledge.getGameType()
                        + (knowledge.getGameType() == null ? " - assuming Ramsch"
                        : ""));
                aiPlayer = new AlgorithmicRamschPlayer(this);
                return aiPlayer.discardSkat(null);
            }
            log.warn("aiPlayer for " + knowledge.getGameType()
                    + " game is not a single player instance: " + aiPlayer);
            aiPlayer = new AlgorithmicSinglePlayer(this);
        }
        return aiPlayer.discardSkat(bidEvaluator);
    }

    /*
     *
     */
    @Override
    public void startGame() {
        if (aiPlayer == null) {
            if (knowledge.getGameType() == GameType.RAMSCH) {
                log.debug("GameType = " + knowledge.getGameType());
                aiPlayer = new AlgorithmicRamschPlayer(this);
            } else {
                log.debug("GameType = " + knowledge.getGameType());
                aiPlayer = new AlgorithmicOpponentPlayer(this);
            }
            log.debug("aiPlayer set to " + aiPlayer);
        } else {
            if (aiPlayer instanceof AlgorithmicRamschPlayer
                    && knowledge.getGameType() != GameType.RAMSCH) {
                log.debug("Game is grand hand - switching from RamschPlayer to OpponentPlayer");
                aiPlayer = new AlgorithmicOpponentPlayer(this);
            }
            log.debug("game started for aiPlayer " + aiPlayer);
        }
    }

    /**
     * Returns or indicates knowledge.
     * @return get knowledge result.
     */
    protected ImmutablePlayerKnowledge getKnowledge() {
        return knowledge;
    }

    @Override
    public boolean callContra() {
        // TODO Auto-generated method stub
        return false;
    }

    @Override
    public boolean callRe() {
        // TODO Auto-generated method stub
        return false;
    }

    @Override
    public boolean playGrandHand() {
        // TODO Auto-generated method stub
        return false;
    }
}
