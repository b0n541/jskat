package org.jskat.tournament;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jskat.ai.rnd.AIPlayerRND;
import org.jskat.control.JSkatEventBus;
import org.jskat.data.GameContract;
import org.jskat.util.Card;
import org.jskat.util.GameType;
import org.jskat.util.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TournamentCoordinatorTest {
    @TempDir Path folder;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final EntrantCatalog catalog = new EntrantCatalog(List.of(passing("A"), passing("B"), passing("C")));
    private final List<EntrantIdentity> ids = catalog.entries().stream().map(Entrant::identity).toList();

    @Test
    void closingFirstGapRatesEverySavedComparisonExactlyAsInSequentialPlay() throws IOException {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var holdFirst = new AtomicBoolean(true);
        var a = new Entrant(ids.getFirst(), "A", () -> new AIPlayerRND() {
            @Override public int bidMore(int bid) {
                if (knowledge.getPlayerPosition() == Player.MIDDLEHAND && holdFirst.compareAndSet(true, false)) {
                    started.countDown();
                    await(release);
                }
                return knowledge.getPlayerPosition() == Player.FOREHAND ? 18 : 0;
            }
            @Override public boolean holdBid(int bid) { return false; }
            @Override public boolean pickUpSkat() { return false; }
            @Override public GameContract announceGame() { return new GameContract(GameType.NULL, true); }
            @Override public Card playCard() { return Card.CA; }
        });
        var controlled = new EntrantCatalog(List.of(a, passing("B"), passing("C")));
        var coordinator = new TournamentCoordinator(controlled, () -> fixedDeal(0));
        var updates = new ArrayList<TournamentSnapshot>();
        var parallel = folder.resolve("parallel");
        var completed = coordinator.start(parallel, ids, 1, 2, snapshot -> {
            if (snapshot.savedGames() == 0) await(started);
            updates.add(snapshot);
            if (snapshot.savedGames() == 17) release.countDown();
        });
        var gap = updates.get(updates.size() - 2);
        assertEquals(TournamentSnapshot.State.RUNNING, gap.state());
        assertEquals(1, gap.activeGames());
        assertEquals(17, gap.savedGames());
        assertEquals(new GameId(1, 0, 1, 1), gap.firstMissing());
        assertEquals(0, gap.ratedComparisons());
        assertTrue(gap.standings().stream().allMatch(row -> row.rating() == 1500));
        assertEquals(completed, updates.getLast());
        assertEquals(0, completed.activeGames());
        assertNull(completed.firstMissing());
        assertEquals(3, completed.ratedComparisons());
        assertEquals(2, completed.standings().getFirst().losses());
        assertEquals(coordinator.open(parallel), completed);
        assertEquals(coordinator.start(folder.resolve("sequential"), ids, 1, 1), completed);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
    }

    @Test
    void twoWorkersOverlapInsideBiddingAndCloseEachSeatBeforeReuse() throws IOException {
        var tables = Map.copyOf(JSkatEventBus.TABLE_EVENT_BUSSES);
        var created = new AtomicInteger();
        var closed = new AtomicInteger();
        var barrier = new CyclicBarrier(2, () -> {
            assertEquals(6, created.get() - closed.get());
            assertEquals(tables, JSkatEventBus.TABLE_EVENT_BUSSES);
        });
        class TrackedPlayer extends AIPlayerRND implements AutoCloseable {
            final int index = created.getAndIncrement();
            @Override public int bidMore(int bid) {
                if (index < 6 && knowledge.getPlayerPosition() == Player.MIDDLEHAND) {
                    try {
                        barrier.await(5, TimeUnit.SECONDS);
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                }
                return 0;
            }
            @Override public boolean holdBid(int bid) { return false; }
            @Override public void close() { closed.incrementAndGet(); }
        }
        var entries = ids.stream().map(id -> new Entrant(id, id.toString(), TrackedPlayer::new)).toList();
        var coordinator = new TournamentCoordinator(new EntrantCatalog(entries));
        var result = coordinator.start(folder, ids, 1, 2);
        assertEquals(18, result.savedGames());
        assertEquals(54, created.get());
        assertEquals(54, closed.get());
        assertEquals(tables, JSkatEventBus.TABLE_EVENT_BUSSES);
    }

    @Test
    void savesEverySeatingInScheduleOrderAndReopensWithoutPlaying() throws IOException {
        var generated = new AtomicInteger();
        var coordinator = new TournamentCoordinator(catalog, () -> fixedDeal(generated.incrementAndGet()));
        var completed = coordinator.start(folder, ids, 2, 1);
        assertEquals(TournamentSnapshot.State.COMPLETED, completed.state());
        assertEquals(36, completed.savedGames());
        assertEquals(6, completed.ratedComparisons());
        for (var standing : completed.standings()) {
            assertEquals(1500, standing.rating());
            assertEquals(4, standing.draws());
        }

        var metadata = JSON.readTree(folder.resolve("tournament.json").toFile());
        assertEquals(1, metadata.get("formatVersion").intValue());
        for (int i = 0; i < 2; i++) {
            var deal = metadata.get("deals").get(i);
            assertEquals(i + 1, deal.get("number").intValue());
            assertEquals(fixedDeal(i + 1), JSON.treeToValue(deal.get("cards"), Deal.class));
        }
        var results = folder.resolve("results.jsonl");
        assertTrue(Files.readString(results).endsWith("\n"));
        var lines = Files.readAllLines(results);
        assertEquals(36, lines.size());
        int index = 0;
        for (int number : List.of(1, 2)) {
            for (var pair : List.of(List.of(0, 1), List.of(0, 2), List.of(1, 2))) {
                for (int seat = 1; seat <= 6; seat++) {
                    var line = JSON.readTree(lines.get(index++));
                    assertEquals(new GameId(number, pair.getFirst(), pair.getLast(), seat),
                            JSON.treeToValue(line.get("id"), GameId.class));
                    assertTrue(line.get("passedIn").booleanValue());
                }
            }
        }
        assertEquals(completed, new TournamentCoordinator(catalog).open(folder));
        assertEquals(2, generated.get());
        assertEquals(lines, Files.readAllLines(results));
    }

    @Test
    void opensPartialResultsThroughLastCompleteLineAndRatesOnlyCompleteComparisons() throws IOException {
        var coordinator = new TournamentCoordinator(catalog);
        coordinator.start(folder, ids, 1, 1);
        var results = folder.resolve("results.jsonl");
        var lines = Files.readAllLines(results);
        lines.set(0, """
                {"id":{"deal":1,"first":0,"second":1,"seating":1},"declarer":0,"value":18}""");
        Files.writeString(results, String.join("\n", lines.subList(0, 8)));
        var partial = coordinator.open(folder);
        assertEquals(TournamentSnapshot.State.PAUSED, partial.state());
        assertEquals(7, partial.savedGames());
        assertEquals(1, partial.ratedComparisons());
        assertEquals(new TournamentSnapshot.Standing(ids.get(0), 1508, 1, 0, 0), partial.standings().get(0));
        assertEquals(new TournamentSnapshot.Standing(ids.get(1), 1492, 0, 0, 1), partial.standings().get(1));
        assertEquals(new TournamentSnapshot.Standing(ids.get(2), 1500, 0, 0, 0), partial.standings().get(2));
    }

    @Test
    void standardRandomAndAlgorithmCompleteAndReopen() throws IOException {
        var standard = EntrantCatalog.standard(null);
        var selected = standard.entries().stream().map(Entrant::identity).toList();
        var coordinator = new TournamentCoordinator(standard, () -> fixedDeal(3));
        var completed = coordinator.start(folder, selected, 1, 1);
        assertEquals(6, completed.savedGames());
        assertEquals(1, completed.ratedComparisons());
        assertEquals(completed, coordinator.open(folder));
    }

    @Test
    void rejectsInvalidSelectionsAndSchedulesBeforeCreatingFilesOrGeneratingDeals() throws IOException {
        var coordinator = new TournamentCoordinator(catalog, () -> fail("Must validate first"));
        var unknown = new EntrantIdentity("missing", "1", "default");
        assertThrows(IllegalArgumentException.class,
                () -> coordinator.start(folder, List.of(ids.getFirst(), unknown), 1, 1));
        assertThrows(IllegalArgumentException.class, () -> coordinator.start(folder, ids, 1_666_667, 1));
        try (var files = Files.list(folder)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    @Test
    void holdsExclusiveLockDuringStartAndNeverOverwritesAnExistingTournament() throws IOException {
        var results = folder.resolve("results.jsonl");
        var coordinator = new TournamentCoordinator(catalog, () -> {
            try (var channel = FileChannel.open(results, StandardOpenOption.WRITE)) {
                assertEquals(0, channel.size());
                assertThrows(OverlappingFileLockException.class, channel::tryLock);
            } catch (IOException failure) {
                fail(failure);
            }
            return fixedDeal(1);
        });
        var completed = coordinator.start(folder, ids, 1, 1);
        try (var channel = FileChannel.open(results, StandardOpenOption.WRITE);
             var lock = channel.tryLock()) {
            assertNotNull(lock);
            assertThrows(IOException.class, () -> coordinator.start(folder, ids, 1, 1));
        }
        assertEquals(completed, coordinator.open(folder));
    }

    private static Deal fixedDeal(int rotation) {
        var cards = new ArrayList<>(List.of(Card.values()));
        Collections.rotate(cards, rotation);
        return new Deal(cards.subList(0, 10), cards.subList(10, 20),
                cards.subList(20, 30), cards.subList(30, 32));
    }

    private static Entrant passing(String name) {
        return new Entrant(new EntrantIdentity(name, "1", "default"), name, () -> new AIPlayerRND() {
            @Override public int bidMore(int bid) { return 0; }
            @Override public boolean holdBid(int bid) { return false; }
        });
    }
}
