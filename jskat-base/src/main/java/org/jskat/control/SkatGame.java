package org.jskat.control;

import com.google.common.eventbus.EventBus;
import com.google.common.eventbus.Subscribe;
import org.jskat.ai.AIPlayerDelayWrapper;
import org.jskat.control.command.table.PutCardIntoSkatCommand;
import org.jskat.control.command.table.ShowCardsCommand;
import org.jskat.control.command.table.TakeCardFromSkatCommand;
import org.jskat.control.event.skatgame.*;
import org.jskat.control.event.table.*;
import org.jskat.control.gui.JSkatView;
import org.jskat.control.gui.NullView;
import org.jskat.data.*;
import org.jskat.data.SkatGameData.GameState;
import org.jskat.data.SkatTableOptions.ContraCallingTime;
import org.jskat.data.SkatTableOptions.RamschSkatOwner;
import org.jskat.player.JSkatPlayer;
import org.jskat.util.*;
import org.jskat.util.rule.SkatRule;
import org.jskat.util.rule.SkatRuleFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Controls a skat game.
 */
public class SkatGame {

    private Logger log = LoggerFactory.getLogger(SkatGame.class);
    private int maxSleep;
    private final SkatGameData data;
    private final GameVariant variant;
    private CardDeck deck;
    private final Map<Player, JSkatPlayer> player;
    private Player activePlayer;
    private final String tableName;
    private JSkatView view;
    private SkatRule rules;

    private final EventBus tableBus;
    private final boolean tournament;

    private void post(Object event) {
        if (tournament) {
            tableBus.post(event instanceof TableGameMoveEvent move ? move.gameEvent : event);
        } else {
            JSkatEventBus.INSTANCE.post(event);
        }
    }

    /**
     * Constructor
     *
     * @param newTableName  Table name
     * @param variant       Game variant
     * @param newForeHand   Forehand player
     * @param newMiddleHand Middle hand player
     * @param newRearHand   Rear hand player
     */
    public SkatGame(final String newTableName,
                    final GameVariant variant,
                    final JSkatPlayer newForeHand,
                    final JSkatPlayer newMiddleHand,
                    final JSkatPlayer newRearHand) {

        this(newTableName, variant, newForeHand, newMiddleHand, newRearHand,
                JSkatEventBus.TABLE_EVENT_BUSSES.get(newTableName), false);
    }

    /** Plays standard ISPA on an isolated synchronous table, bypassing personal preferences. */
    public static SkatGame tournament(String name, EventBus bus, JSkatPlayer forehand,
                                      JSkatPlayer middlehand, JSkatPlayer rearhand) {
        var game = new SkatGame(name, GameVariant.STANDARD, forehand, middlehand, rearhand, bus, true);
        game.setView(new NullView());
        return game;
    }

    private SkatGame(String newTableName, GameVariant variant, JSkatPlayer newForeHand,
                     JSkatPlayer newMiddleHand, JSkatPlayer newRearHand, EventBus tableBus, boolean tournament) {
        this.tableBus = tableBus;
        this.tournament = tournament;
        tableName = newTableName;
        data = new SkatGameData();
        data.setPlayerName(Player.FOREHAND, newForeHand.getPlayerName());
        data.setPlayerName(Player.MIDDLEHAND, newMiddleHand.getPlayerName());
        data.setPlayerName(Player.REARHAND, newRearHand.getPlayerName());

        this.variant = variant;

        player = new HashMap<>();
        player.put(Player.FOREHAND, newForeHand);
        player.put(Player.MIDDLEHAND, newMiddleHand);
        player.put(Player.REARHAND, newRearHand);

        // inform all players about the starting of the new game
        for (final Player pos : player.keySet()) {
            getPlayerInstance(pos).newGame(pos);
        }

        setGameState(GameState.GAME_START);
        tableBus.register(data);
        tableBus.register(this);
    }

    /**
     * Runs the skat game.
     *
     * @return Result of the skat game
     */
    public SkatGameResult run() {
        try {
            return play();
        } finally {
            tableBus.unregister(data);
            tableBus.unregister(this);
        }
    }

    private SkatGameResult play() {
        // FIXME jan 11.07.2013: this method is too long, break it down to smaller
        // methods or implement it in another way
        do {
            log.debug("Game state: {}", data.getGameState());

            switch (data.getGameState()) {
                case GAME_START:
                    setGameState(GameState.DEALING);
                    break;
                case DEALING:
                    dealCards();
                    setGameState(GameState.BIDDING);
                    break;
                case BIDDING:
                    setActivePlayer(Player.MIDDLEHAND);

                    if (variant == GameVariant.FORCED_RAMSCH) {
                        log.info("Playing forced ramsch");
                        setGameState(GameState.RAMSCH_GRAND_HAND_ANNOUNCING);
                    } else {
                        // "normal" game (i.e. no ramsch)
                        bidding();

                        if (data.getDeclarer() == null) {
                            if (!tournament && JSkatOptions.instance().isPlayRamsch()
                                    && JSkatOptions.instance().isRamschEventNoBid()) {
                                log.info("Playing ramsch due to no bid");
                                setGameState(GameState.RAMSCH_GRAND_HAND_ANNOUNCING);
                            } else {
                                setGameAnnouncement(new GameAnnouncement(new GameContract(GameType.PASSED_IN)));
                                setGameState(GameState.PRELIMINARY_GAME_END);
                            }
                        } else {
                            setGameState(GameState.PICKING_UP_SKAT);
                        }
                    }
                    break;
                case RAMSCH_GRAND_HAND_ANNOUNCING:
                    setActivePlayer(Player.FOREHAND);

                    final boolean grandHandAnnounced = grandHand();

                    if (grandHandAnnounced) {
                        log.debug(data.getDeclarer() + " is playing grand hand");
                        setGameAnnouncement(new GameAnnouncement(new GameContract(GameType.GRAND, true)));
                        setGameState(GameState.TRICK_PLAYING);
                        log.debug("grand hand game started");
                        break;
                    } else {
                        if (JSkatOptions.instance().isSchieberamsch(true)) {
                            log.debug("no grand hand - initiating schieberamsch");
                            setGameState(GameState.SCHIEBERAMSCH);
                        } else {
                            log.debug("no grand hand and no schieberamsch - play ramsch");
                            setGameAnnouncement(new GameAnnouncement(new GameContract(GameType.RAMSCH)));
                            setGameState(GameState.TRICK_PLAYING);
                        }
                    }
                    break;
                case SCHIEBERAMSCH:
                    schieberamsch();
                    setGameAnnouncement(new GameAnnouncement(new GameContract(GameType.RAMSCH)));
                    setGameState(GameState.TRICK_PLAYING);
                    break;
                case PICKING_UP_SKAT:
                    setActivePlayer(data.getDeclarer());
                    if (pickUpSkat()) {
                        setGameState(GameState.DISCARDING);
                    } else {
                        setGameState(GameState.DECLARING);
                    }
                    break;
                case DISCARDING:
                    setActivePlayer(data.getDeclarer());
                    discarding();
                    if (!GameState.PRELIMINARY_GAME_END.equals(data.getGameState())) {
                        log.info("Transitioning to DECLARING state after discarding.");
                        setGameState(GameState.DECLARING);
                    }
                    break;
                case DECLARING:
                    log.info("Entering announceGame() method.");
                    announceGame();
                    if (isContraPlayEnabled(ContraCallingTime.AFTER_GAME_ANNOUNCEMENT, 0)) {
                        setGameState(GameState.CONTRA);
                    } else {
                        setGameState(GameState.TRICK_PLAYING);
                    }
                    break;
                case CONTRA:
                    for (final Player player : Player.getOrderedList()) {
                        if (isContraEnabledForPlayer(player, ContraCallingTime.AFTER_GAME_ANNOUNCEMENT, 0)) {
                            setActivePlayer(player);
                            contraRe();
                        }
                    }
                    setGameState(GameState.TRICK_PLAYING);
                    break;
                case TRICK_PLAYING:
                    playTricks();
                    setGameState(GameState.CALCULATING_GAME_VALUE);
                    break;
                case PRELIMINARY_GAME_END:
                    setGameState(GameState.CALCULATING_GAME_VALUE);
                    break;
                case CALCULATING_GAME_VALUE:
                    calculateGameValue();
                    setGameState(GameState.GAME_OVER);
                    break;
                case GAME_OVER:
                    break;
            }

        } while (data.getGameState() != GameState.GAME_OVER);

        if (log.isDebugEnabled()) {
            log.debug("{}", data.getGameState());
            log.debug("Game moves:");
            for (final SkatGameEvent event : data.getGameMoves()) {
                log.debug("{}", event);
            }
        }

        return getGameResult();
    }

    private void contraRe() {
        if (getActivePlayerInstance().callContra()) {
            post(new TableGameMoveEvent(tableName, new ContraEvent(activePlayer)));
            final Player activePlayerBeforeContraRe = activePlayer;
            setActivePlayer(data.getDeclarer());
            if (getActivePlayerInstance().callRe()) {
                post(new TableGameMoveEvent(tableName, new ReEvent(activePlayer)));
            }
            setActivePlayer(activePlayerBeforeContraRe);
        }
    }

    private boolean grandHand() {
        boolean grandHandAnnounced = false;

        for (final Player currPlayer : Player.getOrderedList()) {
            setActivePlayer(currPlayer);
            if (!grandHandAnnounced && playGrandHand()) {
                log.info("Player " + activePlayer + " is playing grand hand.");
                setDeclarer(activePlayer);
                grandHandAnnounced = true;
            } else {
                log.info("Player " + activePlayer + " doesn't want to play grand hand.");
            }
        }
        return grandHandAnnounced;
    }

    private void schieberamsch() {
        for (final Player currPlayer : Player.getOrderedList()) {
            setActivePlayer(currPlayer);
            if (!pickUpSkat()) {
                log.info("Player " + currPlayer + " does schieben.");
                data.addGeschoben();
                view.setGeschoben(tableName, activePlayer);
            } else {
                log.info("Player " + currPlayer + " wants to look into skat.");
                discarding();
            }
        }
    }

    private void setActivePlayer(final Player newPlayer) {
        activePlayer = newPlayer;
        post(new ActivePlayerChangedEvent(tableName, activePlayer));
    }

    private boolean playGrandHand() {
        return getActivePlayerInstance().playGrandHand();
    }

    private boolean pickUpSkat() {
        return getActivePlayerInstance().pickUpSkat();
    }

    /**
     * Deals the cards to the players and the skat
     */
    public void dealCards() {

        final Map<Player, CardList> dealtCards = new HashMap<>();
        for (final Player player : Player.values()) {
            dealtCards.put(player, new CardList());
        }

        if (deck == null) {
            // Skat game has no cards, yet
            deck = new CardDeck();

            log.debug(deck.toString());
        }

        log.info("shuffling...");
        deck.shuffle();

        doSleep(maxSleep);

        log.debug("dealing...");

        // deal three rounds of cards
        // deal three cards
        dealCards(3, dealtCards);
        // and put two cards into the skat
        final CardList skat = new CardList(deck.remove(0), deck.remove(0));
        // deal four cards
        dealCards(4, dealtCards);
        // deal three cards
        dealCards(3, dealtCards);

        post(new TableGameMoveEvent(tableName, new CardDealEvent(dealtCards, skat)));

        doSleep(maxSleep);

        log.debug("Fore hand: " + data.getPlayerCards(Player.FOREHAND));
        log.debug("Middle hand: "
                + data.getPlayerCards(Player.MIDDLEHAND));
        log.debug("Rear hand: " + data.getPlayerCards(Player.REARHAND));
        log.debug("Skat: " + data.getSkat());
    }

    /**
     * Deals a given number of cards to the players
     *
     * @param cardCount Number of cards to be dealt to a player
     */
    private void dealCards(final int cardCount, final Map<Player, CardList> dealtCards) {

        for (final Player hand : Player.getOrderedList()) {
            final CardList cards = new CardList();
            for (int j = 0; j < cardCount; j++) {
                // deal amount of cards
                cards.add(deck.remove(0));
            }
            // player can get original card object because Card is immutable
            getPlayerInstance(hand).takeCards(cards);
            dealtCards.get(hand).addAll(cards);
        }
    }

    /**
     * Controls the bidding of all players
     */
    private void bidding() {

        int bidValue = 0;

        log.debug("ask middle and fore hand...");

        bidValue = twoPlayerBidding(Player.MIDDLEHAND, Player.FOREHAND, bidValue);

        log.debug("Bid value after first bidding: " + bidValue);

        final Player firstWinner = getBiddingWinner(Player.MIDDLEHAND, Player.FOREHAND);

        log.debug("First bidding winner: " + firstWinner);
        log.debug("ask rear hand and first winner...");

        bidValue = twoPlayerBidding(Player.REARHAND, firstWinner, bidValue);

        log.debug("Bid value after second bidding: " + bidValue);

        // get second winner
        Player secondWinner = getBiddingWinner(Player.REARHAND, firstWinner);

        if (secondWinner == Player.FOREHAND && bidValue == 0) {

            log.debug("Check whether fore hand holds at least one bid");

            setActivePlayer(Player.FOREHAND);

            // check whether forehand holds at least one bid
            final int foreHandBidValue = getPlayerInstance(Player.FOREHAND).bidMore(18);
            if (foreHandBidValue > 0) {
                log.debug("Fore hand holds 18");
                post(new TableGameMoveEvent(tableName, new BidEvent(secondWinner, foreHandBidValue)));
            } else {
                log.debug("Fore hand passes too");
                post(new TableGameMoveEvent(tableName, new PassBidEvent(Player.FOREHAND, data.getNextBidValue())));
                secondWinner = null;
            }
        }

        if (secondWinner != null) {
            // there is a winner of the bidding
            setDeclarer(secondWinner);
            setActivePlayer(secondWinner);

            log.debug("Player " + data.getDeclarer() + " wins the bidding.");
        }

        doSleep(maxSleep);
    }

    private void informPlayersAboutBid(final Player bidPlayer, final int bidValue) {
        // inform all players about the last bid
        for (final JSkatPlayer playerInstance : player.values()) {
            playerInstance.bidByPlayer(bidPlayer, bidValue);
        }
    }

    /**
     * Controls the bidding between two players
     *
     * @param announcer     Announcing player
     * @param hearer        Hearing player
     * @param startBidValue Bid value to start from
     * @return the final bid value
     */
    private int twoPlayerBidding(final Player announcer, final Player hearer, final int startBidValue) {

        int currBidValue = startBidValue;
        boolean announcerPassed = false;
        boolean hearerPassed = false;

        while (!announcerPassed && !hearerPassed) {

            // get bid value
            final int nextBidValue = SkatConstants.getNextBidValue(currBidValue);
            // ask player
            setActivePlayer(announcer);
            final int announcerBidValue = getPlayerInstance(announcer).bidMore(nextBidValue);

            if (announcerBidValue > 0 && SkatConstants.bidOrder.contains(Integer.valueOf(announcerBidValue))) {

                log.debug("announcer bids " + announcerBidValue);

                // announcing hand holds bid
                currBidValue = announcerBidValue;

                data.addPlayerBid(announcer, announcerBidValue);
                informPlayersAboutBid(announcer, announcerBidValue);
                post(new TableGameMoveEvent(tableName, new BidEvent(announcer, announcerBidValue)));

                setActivePlayer(hearer);
                if (getPlayerInstance(hearer).holdBid(currBidValue)) {

                    log.debug("hearer holds " + currBidValue);

                    // hearing hand holds bid
                    data.addPlayerBid(hearer, announcerBidValue);
                    informPlayersAboutBid(hearer, announcerBidValue);
                    post(new TableGameMoveEvent(tableName, new HoldBidEvent(hearer, announcerBidValue)));

                } else {

                    log.debug("hearer passed at " + announcerBidValue);

                    // hearing hand passed
                    hearerPassed = true;
                    data.setPlayerPass(hearer, true);
                    post(new TableGameMoveEvent(tableName, new PassBidEvent(hearer, data.getNextBidValue())));
                }
            } else {

                log.debug("announcer passed at " + nextBidValue);

                // announcing hand passes
                announcerPassed = true;
                data.setPlayerPass(announcer, true);
                post(new TableGameMoveEvent(tableName, new PassBidEvent(announcer, data.getNextBidValue())));
            }
        }

        return currBidValue;
    }

    private Player getBiddingWinner(final Player announcer, final Player hearer) {

        Player biddingWinner = null;

        if (data.isPlayerPass(announcer)) {
            biddingWinner = hearer;
        } else if (data.isPlayerPass(hearer)) {
            biddingWinner = announcer;
        }

        return biddingWinner;
    }

    private void discarding() {

        final JSkatPlayer activePlayerInstance = getActivePlayerInstance();

        log.info("Player " + activePlayer + " looks into the skat...");
        log.info("Skat before discarding: " + data.getSkat());

        final CardList skatBefore = data.getSkat().getImmutableCopy();
        tableBus.post(new SkatCardsPickedUpEvent(tableName, skatBefore));

        // create a clone of the skat before sending it to the player
        // otherwise the player could change the skat after discarding
        activePlayerInstance.takeSkat(skatBefore);

        post(new TableGameMoveEvent(tableName, new PickUpSkatEvent(activePlayer, skatBefore)));

        // ask player for the cards to be discarded
        // cloning is done to prevent the player
        // from manipulating the skat afterward
        final CardList discardedSkat = activePlayerInstance.discardSkat().getImmutableCopy();

        if (!checkDiscardedCards(activePlayer, discardedSkat)) {
            view.showAIPlayedSchwarzMessageDiscarding(activePlayerInstance.getPlayerName(), discardedSkat);
            endGameBecauseOfSchwarzPlaying(activePlayer);
        } else {
            log.info("Discarded cards: " + discardedSkat);

            post(new TableGameMoveEvent(tableName, new DiscardSkatEvent(activePlayer, discardedSkat)));
            post(new SkatCardsChangedEvent(tableName, discardedSkat));
        }
    }

    private boolean checkDiscardedCards(final Player player, final CardList discardedSkat) {

        // TODO move this to skat rules?
        boolean result = true;

        if (discardedSkat == null) {
            log.error("Player is fooling!!! Skat is empty!");
            result = false;
        }
        if (discardedSkat.size() != 2) {
            log.error("Player is fooling!!! Skat doesn't have two cards! (is {})", discardedSkat == null ? 0 : discardedSkat.size());
            result = false;
        }
        if (discardedSkat.get(0).equals(discardedSkat.get(1))) {
            log.error("Player is fooling!!! Skat cards are identical!");
            result = false;
        }

        if (GameState.SCHIEBERAMSCH == getGameState()
                && !JSkatOptions.instance().isSchieberamschJacksInSkat()
                && (discardedSkat.get(0).getRank() == Rank.JACK || discardedSkat.get(1).getRank() == Rank.JACK)) {
            log.error("Player is fooling!!! Jacks are not allowed to be discarded.");
            result = false;
        }

        return result;
    }

    private void announceGame() {
        log.info("Entering announceGame() method.");
        log.debug("declaring game...");

        final var contract = getPlayerInstance(data.getDeclarer()).announceGame();
        if (tournament && (contract == null || GameType.RAMSCH_PASSED_IN.contains(contract.gameType()))) {
            throw new IllegalArgumentException("Invalid ISPA contract");
        }
        if (contract != null) {
            // TODO check for valid game announcements
            if (contract.hand()) {
                setGameAnnouncement(new GameAnnouncement(contract));
            } else {
                setGameAnnouncement(new GameAnnouncement(contract, data.getSkat()));
            }
        } else {
            view.showErrorMessage(JSkatResourceBundle.INSTANCE.getString("invalidGameAnnouncementTitle"),
                    JSkatResourceBundle.INSTANCE.getString("invalidGameAnnouncementMessage", contract));
        }

        doSleep(maxSleep);
    }

    private void playTricks() {

        setGameState(GameState.TRICK_PLAYING);
        for (int trickNo = 0; trickNo < 10; trickNo++) {

            log.debug("=============== Play trick " + (trickNo + 1) + " ===============");
            doSleep(maxSleep);

            final Player trickForehand = getTrickForeHand(trickNo);
            setActivePlayer(trickForehand);

            informPlayersAboutNewTrick(trickNo, trickForehand);

            // Ask players for their cards
            log.debug("fore hand plays");
            if (isContraEnabledForPlayer(activePlayer, ContraCallingTime.BEFORE_FIRST_CARD, trickNo)) {
                setGameState(GameState.CONTRA);
                contraRe();
                setGameState(GameState.TRICK_PLAYING);
            }

            playCard(trickForehand, null, activePlayer);

            if (data.isGameFinished()) {
                break;
            }

            doSleep(maxSleep);

            log.debug("middle hand plays");
            setActivePlayer(activePlayer.getLeftNeighbor());
            if (isContraEnabledForPlayer(activePlayer, ContraCallingTime.BEFORE_FIRST_CARD, trickNo)) {
                setGameState(GameState.CONTRA);
                contraRe();
                setGameState(GameState.TRICK_PLAYING);
            }

            playCard(trickForehand, data.getCurrentTrick().getFirstCard(), activePlayer);

            if (data.isGameFinished()) {
                break;
            }

            doSleep(maxSleep);

            log.debug("rear hand plays");
            setActivePlayer(activePlayer.getLeftNeighbor());
            if (isContraEnabledForPlayer(activePlayer, ContraCallingTime.BEFORE_FIRST_CARD, trickNo)) {
                setGameState(GameState.CONTRA);
                contraRe();
                setGameState(GameState.TRICK_PLAYING);
            }

            playCard(trickForehand, data.getCurrentTrick().getFirstCard(), activePlayer);

            if (data.isGameFinished()) {
                break;
            }

            doSleep(maxSleep);

            final Trick lastTrick = data.getLastCompletedTrick();

            informPlayersAboutCompletedTrick(lastTrick);

            // Check for preliminary ending of a null game
            if (GameType.NULL.equals(data.getGameType())) {

                if (lastTrick.getTrickWinner() == data.getDeclarer()) {
                    // declarer has won a trick
                    setGameState(GameState.PRELIMINARY_GAME_END);
                }
            }

            log.debug("Trick cards: " + lastTrick.getCardList());
            logPlayerPoints();

            if (!tournament && getActivePlayerInstance().isAIPlayer()) {
                doSleep(JSkatOptions.instance().getWaitTimeAfterTrick() * 1000);
            }

            if (data.isGameFinished()) {
                break;
            }
        }

        addSkatPointsToPlayerPoints();

        // set schneider/schwarz/jungfrau/durchmarsch flags
        switch (data.getGameType()) {
            case CLUBS:
            case SPADES:
            case HEARTS:
            case DIAMONDS:
            case GRAND:
                data.setSchneiderSchwarz();
                break;
            case RAMSCH:
                data.setJungfrauDurchmarsch();
                break;
            case NULL:
            case PASSED_IN:
                // do nothing
                break;
        }
    }

    private Boolean isContraPlayEnabled(final ContraCallingTime gameTime, final int trickNo) {
        if (tournament) {
            return false;
        }
        final JSkatOptions options = JSkatOptions.instance();
        if (!GameVariant.FORCED_RAMSCH.equals(variant) && options.isPlayContra(true)
                && options.getContraCallingTime() == gameTime && isGameWithDeclarer()) {
            if (ContraCallingTime.AFTER_GAME_ANNOUNCEMENT == gameTime) {
                return true;
            } else {
                return ContraCallingTime.BEFORE_FIRST_CARD == gameTime && trickNo == 0;
            }
        }
        return false;
    }

    private Boolean isGameWithDeclarer() {
        final GameType gameType = data.getGameType();
        return gameType == GameType.CLUBS || gameType == GameType.SPADES || gameType == GameType.HEARTS
                || gameType == GameType.DIAMONDS || gameType == GameType.GRAND || gameType == GameType.NULL;
    }

    private Boolean isContraEnabledForPlayer(final Player player, final ContraCallingTime gameTime, final int trickNo) {
        return isContraPlayEnabled(gameTime, trickNo) && isNoContraCalledYet() && isPlayerOpponent(player)
                && isPlayerBidHighEnoughForContra(player);
    }

    private boolean isPlayerBidHighEnoughForContra(final Player player) {
        final JSkatOptions options = JSkatOptions.instance();
        if (options.isContraAfterBid18() && data.getMaxPlayerBid(player) > 0) {
            return true;
        }
        return true;
    }

    private boolean isPlayerOpponent(final Player player) {
        return player != data.getDeclarer();
    }

    private boolean isNoContraCalledYet() {
        return !data.isContra();
    }

    private void informPlayersAboutCompletedTrick(final Trick trick) {
        for (final Player currPosition : Player.getOrderedList()) {
            getPlayerInstance(currPosition).showTrick((Trick) trick.clone());
        }
    }

    private void informPlayersAboutNewTrick(final int trickNo, final Player trickForehand) {
        for (final Player currPosition : Player.getOrderedList()) {
            getPlayerInstance(currPosition).newTrick(trickNo, trickForehand);
        }
    }

    private Player getTrickForeHand(final int currentTrickNo) {
        Player trickForeHand = null;
        if (currentTrickNo == 0) {
            // first trick
            trickForeHand = Player.FOREHAND;
        } else {
            // get last trick winner as fore hand of next trick
            trickForeHand = data.getTrickWinner(currentTrickNo - 1);
        }
        return trickForeHand;
    }

    private void logPlayerPoints() {
        log.debug("Points: fore hand: " + data.getPlayerPoints(Player.FOREHAND) +
                " middle hand: "
                + data.getPlayerPoints(Player.MIDDLEHAND) + " rear hand: "
                + data.getPlayerPoints(Player.REARHAND));
    }

    private void addSkatPointsToPlayerPoints() {
        log.debug("Skat: " + data.getSkat());
        if (data.getGameType() == GameType.RAMSCH) {
            addSkatPointsToPlayerPointsInRamschGames();
        } else {
            // for all the other games, points to the declarer
            data.addPlayerPoints(data.getDeclarer(), data.getSkat().getTotalValue());
        }
        logPlayerPoints();
    }

    private void addSkatPointsToPlayerPointsInRamschGames() {
        if (JSkatOptions.instance().getRamschSkatOwner() == RamschSkatOwner.LAST_TRICK) {
            try {
                final Player lastTrickWinner = data.getLastTrickWinner();
                if (lastTrickWinner != null) {
                    log.debug("Skat cards (" + data.getSkat().getTotalValue() + " points) are added to player @ "
                            + lastTrickWinner + " (= last trick)");
                    data.addPlayerPoints(lastTrickWinner, data.getSkat().getTotalValue());
                }
            } catch (final IllegalArgumentException exception) {
                // IllegalArgumentException can be thrown if a game was ended
                // preliminary by a player playing Schwarz
                log.warn("Skat cards cannot be added to winner of final trick - trick winner is unknown");
            }
        } else if (JSkatOptions.instance().getRamschSkatOwner() == RamschSkatOwner.LOSER) {
            int maxPoints = -1;
            Player looser = null;
            for (final Player player : Player.values()) {
                final int playerPoints = data.getPlayerPoints(player);
                if (playerPoints > maxPoints) {
                    maxPoints = playerPoints;
                    looser = player;
                }
            }
            data.addPlayerPoints(looser, data.getSkat().getTotalValue());
        }
    }

    private void playCard(final Player trickForeHand, final Card firstTrickCard, final Player currPlayer) {

        Card playedCard = null;
        final JSkatPlayer skatPlayer = getActivePlayerInstance();

        boolean cardAccepted = false;
        boolean aiPlayerPlayedSchwarz = false;

        while (!cardAccepted && !aiPlayerPlayedSchwarz) {

            try {
                // ask player for the next card
                playedCard = skatPlayer.playCard();
            } catch (final Exception exp) {
                if (tournament) {
                    throw exp;
                }
                log.error("Exception thrown by player " + skatPlayer + " playing " + currPlayer + ": " + exp);
                if (!skatPlayer.isHumanPlayer()) {
                    aiPlayerPlayedSchwarz = true;
                }
            }

            log.debug("{} {}", playedCard, data);

            if (isCardSchwarzPlay(skatPlayer, currPlayer, firstTrickCard, playedCard)) {
                if (skatPlayer.isHumanPlayer()) {
                    post(new CardNotAllowedToPlayEvent(playedCard));
                } else {
                    view.showAIPlayedSchwarzMessageCardPlay(skatPlayer.getPlayerName(), playedCard);
                    aiPlayerPlayedSchwarz = true;
                }
            } else {
                cardAccepted = true;
            }
        }

        if (playedCard != null) {
            // TODO: code duplication with SkatGameReplayer.oneStepForward()
            if (data.getCurrentTrick() != null && data.getCurrentTrick().getFirstCard() == null) {
                tableBus.post(new TrickCompletedEvent(data.getLastCompletedTrick()));
            }

            post(new TableGameMoveEvent(tableName, new TrickCardPlayedEvent(currPlayer, playedCard)));

            for (final JSkatPlayer playerInstance : player.values()) {
                // inform all players
                // cloning of card is not necessary, because Card is immutable
                playerInstance.cardPlayed(currPlayer, playedCard);
            }

            log.debug("playing card " + playedCard);
        }

        if (aiPlayerPlayedSchwarz) {
            // end game immediately
            endGameBecauseOfSchwarzPlaying(currPlayer);
        }
    }

    private void endGameBecauseOfSchwarzPlaying(final Player schwarzPlayer) {
        data.getResult().setSchwarz(true);
        // declarer played schwarz
        // opponent played schwarz
        data.getResult().setWon(!schwarzPlayer.equals(data.getDeclarer()));
        data.setGameState(GameState.PRELIMINARY_GAME_END);
    }

    private boolean isCardSchwarzPlay(final JSkatPlayer skatPlayer, final Player position, final Card firstTrickCard,
                                      final Card playedCard) {
        boolean isSchwarz = false;
        if (playedCard == null) {

            log.error("Player is fooling!!! Did not play a card!");
            isSchwarz = true;

        } else if (!playerHasCard(position, playedCard)) {

            log.error("Player (" + skatPlayer + ") is fooling!!! Doesn't have card " + playedCard + "!");
            isSchwarz = true;

        } else if (!rules.isCardAllowed(data.getGameType(), firstTrickCard, data.getPlayerCards(position),
                playedCard)) {

            log.error(
                    "Player " + skatPlayer.getClass() + " card not allowed: " + playedCard + " game type: "
                            + data.getGameType() + " first trick card: "
                            + firstTrickCard + " player cards: "
                            + data.getPlayerCards(position));
            isSchwarz = true;
        }

        return isSchwarz;
    }

    private JSkatPlayer getActivePlayerInstance() {
        return player.get(activePlayer);
    }

    private JSkatPlayer getPlayerInstance(final Player position) {
        return player.get(position);
    }

    /**
     * Checks whether a player has the card on it's hand or not
     *
     * @param card Card to check
     * @return TRUE if the card is on player's hand
     */
    private boolean playerHasCard(final Player player, final Card card) {

        boolean result = false;

        var hand = data.getPlayerCards(player);
        log.debug("Player {} has card: player cards: {} card to check: {}", player, hand, card);

        for (final Card handCard : hand) {

            if (handCard.equals(card)) {

                result = true;
                break;
            }
        }

        return result;
    }

    private void calculateGameValue() {

        log.info("Calculating game value");

        // FIXME (jan 07.12.2010) don't let a data class calculate it's values
        data.calcResult();

        log.info("game value={}, bid value={}", data.getResult(), data.getMaxBidValue());
        log.info("Final game result: lost:{} game value: {}", data.isGameLost(), data.getResult());
        log.info("Final result: {}/{}", data.getDeclarerScore(), data.getOpponentScore());

        for (final JSkatPlayer playerInstance : player.values()) {
            playerInstance.setGameSummary(data.getGameSummary());
            playerInstance.finalizeGame();
        }

        doSleep(maxSleep);
    }

    private void doSleep(final int milliseconds) {

        if (!tournament && milliseconds > 0) {
            try {
                Thread.sleep(milliseconds);
            } catch (final InterruptedException e) {
                log.warn("sleep was interrupted...");
            }
        }
    }

    /**
     * Sets the view for the game
     *
     * @param newView View
     * @deprecated don't rely on setting a view anymore as we want to use event
     * busses now.
     */
    @Deprecated
    public void setView(final JSkatView newView) {

        view = newView;

        if (view != null && view.usesAiActionDelay()) {
            wrapAiPlayers();
        }
    }

    /**
     * Wraps all AI players with a delay when the game is visible to a human.
     */
    private void wrapAiPlayers() {
        for (final Player pos : Player.values()) {
            final JSkatPlayer currentPlayer = player.get(pos);
            if (currentPlayer.isAIPlayer() && !(currentPlayer instanceof AIPlayerDelayWrapper)) {
                player.put(pos, new AIPlayerDelayWrapper(currentPlayer));
            }
        }
    }

    /**
     * Sets a new logger for the skat game
     *
     * @param newLogger New logger
     */
    public void setLogger(final Logger newLogger) {
        log = newLogger;
    }

    /**
     * Sets the cards from outside
     *
     * @param newDeck Card deck
     */
    public void setCardDeck(final CardDeck newDeck) {

        deck = newDeck;
    }

    /**
     * Sets the game announcement from the outside
     *
     * @param announcement Game announcement
     */
    public void setGameAnnouncement(final GameAnnouncement announcement) {

        data.setAnnouncement(announcement);
        rules = SkatRuleFactory.getSkatRules(data.getGameType());
        post(new TableGameMoveEvent(tableName, new GameAnnouncementEvent(data.getDeclarer(), announcement)));

        // inform all players
        for (final JSkatPlayer playerInstance : player.values()) {
            playerInstance.startGame(data.getDeclarer(), announcement.contract());
        }

        log.info(".setGameAnnouncement(): " + data.getAnnouncement() + " by " + data.getDeclarer() + ", rules=" + rules);
    }

    /**
     * Sets the game state.
     *
     * @param newState Game state
     */
    public void setGameState(final GameState newState) {

        data.setGameState(newState);

        for (final JSkatPlayer playerInstance : player.values()) {
            playerInstance.setGameState(newState);
        }

        if (view != null) {

            post(new SkatGameStateChangedEvent(tableName, newState));

            if (newState == GameState.GAME_OVER) {

                // FIXME: merge this event with the command
                post(new TableGameMoveEvent(tableName, new GameFinishEvent(data.getPlayerName(data.getDeclarer()), getGameSummary())));
                post(new ShowCardsCommand(tableName, data.getCardsAfterDiscard(), data.getSkat()));
            }
        }
    }

    /**
     * Sets the single player from outside
     *
     * @param declarer Declarer
     */
    public void setDeclarer(final Player declarer) {
        data.setDeclarer(declarer);
        post(new DeclarerChangedEvent(tableName, declarer));
    }

    /**
     * Gets the single player
     *
     * @return Single player
     */
    public Player getDeclarer() {
        return data.getDeclarer();
    }

    /**
     * Gets whether a game was won or not
     *
     * @return TRUE if the game was won
     */
    public boolean isGameWon() {

        return data.isGameWon();
    }

    /**
     * Gets the maximum sleep time
     *
     * @return Maximum sleep time
     */
    public int getMaxSleep() {

        return maxSleep;
    }

    /**
     * Sets the maximum sleep time
     *
     * @param newMaxSleep Maximum sleep time
     */
    public void setMaxSleep(final int newMaxSleep) {

        maxSleep = newMaxSleep;
    }

    /**
     * Gets the game result
     *
     * @return Game result
     */
    public SkatGameResult getGameResult() {

        return data.getGameResult();
    }

    /**
     * Gets the game moves.
     *
     * @return List of game moves
     */
    public List<SkatGameEvent> getGameMoves() {
        return data.getGameMoves();
    }

    /**
     * Gets a summary of the game
     *
     * @return Game summary
     */
    public GameSummary getGameSummary() {
        return data.getGameSummary();
    }

    /**
     * @see Object#toString()
     */
    @Override
    public String toString() {

        return data.getGameState().toString();
    }

    /**
     * Gets the game announcement
     *
     * @return Game announcement
     */
    public GameAnnouncement getGameAnnouncement() {
        return data.getAnnouncement();
    }

    /**
     * Gets the game state
     *
     * @return Game state
     */
    public GameState getGameState() {
        return data.getGameState();
    }

    /**
     * Moves a card from the skat into the player's hand.
     * @param command command identifying the card to take
     */
    @Subscribe
    public void takeCardFromSkatOn(final TakeCardFromSkatCommand command) {
        post(new SkatCardTakenEvent(tableName, command.card));
    }

    /**
     * Moves a card from the player's hand into the skat.
     * @param command command identifying the card to discard
     */
    @Subscribe
    public void putCardIntoSkatOn(final PutCardIntoSkatCommand command) {
        post(new SkatCardPutEvent(tableName, command.card));
    }
}
