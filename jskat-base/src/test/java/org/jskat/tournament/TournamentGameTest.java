package org.jskat.tournament;

import com.google.common.eventbus.EventBus;
import com.google.common.eventbus.Subscribe;
import org.jskat.control.SkatGame;
import org.jskat.control.command.table.TakeCardFromSkatCommand;
import org.jskat.control.event.skatgame.CardDealEvent;
import org.jskat.control.event.table.ActivePlayerChangedEvent;
import org.jskat.control.event.table.SkatCardTakenEvent;
import org.jskat.ai.rnd.AIPlayerRND;
import org.jskat.control.JSkatEventBus;
import org.jskat.data.JSkatOptions;
import org.jskat.data.SkatTableOptions.RuleSet;
import org.jskat.util.Card;
import org.jskat.util.GameType;
import org.jskat.data.GameContract;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.ArrayList;
import java.util.function.Supplier;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TournamentGameTest extends org.jskat.AbstractJSkatTest {
    private final List<Card> cards = List.of(Card.values());
    private final Deal deal = new Deal(cards.subList(0, 10), cards.subList(10, 20),
            cards.subList(20, 30), cards.subList(30, 32));
    private final GameId id = new GameId(1, 0, 1, 1);
    private final JSkatOptions options = JSkatOptions.instance();

    @AfterEach
    void reset() {
        options.resetToDefault();
    }

    @Test
    void allPassOnceDespitePubRules() {
        options.setRules(RuleSet.PUB);
        options.setPlayRamsch(true);
        options.setRamschEventNoBid(true);
        var tables = Map.copyOf(JSkatEventBus.TABLE_EVENT_BUSSES);
        var attempt = TournamentGame.play(id, deal, List.of(PassingPlayer::new, PassingPlayer::new, PassingPlayer::new));
        assertEquals(id, attempt.id());
        assertNull(attempt.failure());
        assertEquals(new GameOutcome(null, 0), attempt.outcome());
        assertTrue(options.isPlayRamsch());
        assertEquals(tables, JSkatEventBus.TABLE_EVENT_BUSSES);
    }

    @Test
    void losingNullHandIsSignedAndIgnoresContraAndTrickWait() {
        options.setRules(RuleSet.PUB);
        options.setPlayContra(true);
        options.setWaitTimeAfterTrick(10);
        var attempt = assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                TournamentGame.play(id, deal, List.of(NullPlayer::new, Defender::new, Defender::new)));
        assertNull(attempt.failure());
        assertEquals(new GameOutcome(0, -70), attempt.outcome());
        assertEquals(10, options.getWaitTimeAfterTrick());
        assertTrue(options.isPlayContra(true));
    }

    private static class NullPlayer extends PassingPlayer {
        @Override public int bidMore(int nextBid) { return 18; }
        @Override public boolean pickUpSkat() { return false; }
        @Override public GameContract announceGame() { return new GameContract(GameType.NULL, true); }
        @Override public Card playCard() { return Card.CA; }
    }

    private static class Defender extends PassingPlayer {
        @Override public boolean callContra() { throw new IllegalStateException("Unexpected Contra"); }
    }

    @Test
    void reusedWorkerClosesEveryAcquiredPlayerEvenOnConstructionAndPlayFailures() {
        var acquired = new ArrayList<TrackedPlayer>();
        Supplier<TrackedPlayer> player = () -> {
            var next = new TrackedPlayer();
            acquired.add(next);
            return next;
        };
        var failure = new IllegalStateException("missing model");
        var partial = TournamentGame.play(id, deal, List.of(player, player, () -> { throw failure; }));
        assertEquals(id, partial.id());
        assertSame(failure, partial.failure());
        assertEquals(2, acquired.size());
        acquired.forEach(p -> assertEquals(1, p.closes));

        var broken = new TrackedPlayer() {
            @Override public int bidMore(int bid) { return 18; }
            @Override public boolean pickUpSkat() { return false; }
            @Override public GameContract announceGame() { return new GameContract(GameType.NULL, true); }
            @Override public Card playCard() { throw failure; }
        };
        var played = TournamentGame.play(id, deal, List.of(() -> broken, player, player));
        assertSame(failure, played.failure());
        assertEquals(1, broken.closes);

        var retry = TournamentGame.play(id, deal, List.of(player, player, player));
        assertEquals(new GameOutcome(null, 0), retry.outcome());
        assertEquals(7, acquired.size());
        acquired.forEach(p -> assertEquals(1, p.closes));
    }

    private static class TrackedPlayer extends PassingPlayer implements AutoCloseable {
        int closes;
        @Override public void close() { closes++; }
    }

    @Test
    void privateTablesDeliverOnlyTheirOwnEventsAndReleaseListenersAfterSuccessAndFailure() throws Exception {
        var first = new EventBus();
        var second = new EventBus();
        var tags = new ArrayList<String>();
        var skat = new ArrayList<Card>();
        first.register(new Object() {
            @Subscribe public void active(ActivePlayerChangedEvent event) { tags.add(event.tableName); }
            @Subscribe public void dealt(CardDealEvent event) { event.skat.forEach(skat::add); }
        });
        var barrier = new CyclicBarrier(2);
        class SynchronizedBidder extends PassingPlayer {
            @Override public int bidMore(int bid) {
                try {
                    barrier.await(5, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                return 0;
            }
        }
        var successful = SkatGame.tournament("first", first, new PassingPlayer(), new SynchronizedBidder(), new PassingPlayer());
        var failed = SkatGame.tournament("second", second, new NullPlayer() {
            @Override public GameContract announceGame() { return new GameContract(GameType.RAMSCH); }
        }, new SynchronizedBidder(), new PassingPlayer());
        successful.setCardDeck(deal.deck());
        failed.setCardDeck(deal.deck());
        try (var worker = Executors.newSingleThreadExecutor()) {
            var result = worker.submit(() -> successful.run());
            assertEquals("Invalid ISPA contract", assertThrows(IllegalArgumentException.class, failed::run).getMessage());
            result.get(10, TimeUnit.SECONDS);
        }
        assertFalse(tags.isEmpty());
        assertTrue(tags.stream().allMatch("first"::equals));
        assertEquals(deal.skat(), skat);
        var taken = new ArrayList<Card>();
        for (var bus : List.of(first, second)) {
            bus.register(new Object() {
                @Subscribe public void taken(SkatCardTakenEvent event) { taken.add(event.card); }
            });
            bus.post(new TakeCardFromSkatCommand("probe", Card.CA));
        }
        assertTrue(taken.isEmpty());
    }

    @Test
    void nativeModelLoadingFailureIsTaggedAndReleasesEarlierSeats() {
        var nativeFailure = new UnsatisfiedLinkError("ONNX unavailable");
        var first = new TrackedPlayer();
        var attempt = TournamentGame.play(id, deal, List.of(() -> first,
                () -> { throw nativeFailure; }, PassingPlayer::new));
        assertEquals(id, attempt.id());
        assertSame(nativeFailure, attempt.failure());
        assertEquals(1, first.closes);
    }

    private static class PassingPlayer extends AIPlayerRND {
        @Override public int bidMore(int nextBid) { return 0; }
        @Override public boolean holdBid(int bid) { return false; }
        @Override public boolean playGrandHand() { throw new AssertionError("Unexpected Ramsch"); }
    }
}
