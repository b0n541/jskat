package org.jskat.tournament;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TournamentRecoveryTest {
    @TempDir Path folder;
    private final EntrantCatalog catalog = EntrantCatalog.standard(null);
    private final TournamentCoordinator coordinator = new TournamentCoordinator(catalog);

    private Path emptyTournament() throws IOException {
        coordinator.pause();
        coordinator.start(folder, catalog.entries().stream().map(Entrant::identity).toList(), 1, 1);
        return folder.resolve("results.jsonl");
    }

    private static String pass(int seat) {
        return """
                {"id":{"deal":1,"first":0,"second":1,"seating":%d},"passedIn":true}
                """.formatted(seat);
    }

    @Test
    void identicalResultsCountOnceAndOnlyUnterminatedTailIsReplaced() throws IOException {
        var path = emptyTournament();
        var prefix = pass(1) + pass(1) + pass(2) + pass(3) + pass(4) + pass(5);
        var interrupted = prefix + pass(6).strip();
        Files.writeString(path, interrupted);
        assertEquals(5, coordinator.open(folder).savedGames());
        assertEquals(interrupted, Files.readString(path));
        assertEquals(6, coordinator.resume(folder, 1).savedGames());
        assertTrue(Files.readString(path).startsWith(prefix));
        assertEquals(7, Files.readAllLines(path).size());
        assertEquals(1, coordinator.open(folder).ratedComparisons());
    }

    @Test
    void damageBlocksRepairButLeavesOtherTrustworthyResultsReadable() throws IOException {
        var path = emptyTournament();
        var damaged = pass(1) + pass(1).replace("\"passedIn\":true", "\"declarer\":0,\"value\":18")
                + pass(1) + pass(7) + "broken\n" + pass(3).replace("\"first\":0,", "")
                + pass(4).replace("true", "\"true\"") + pass(5).replace("true", "true,\"value\":18")
                + pass(6).strip() + " {}\n" + pass(2) + "tail";
        Files.writeString(path, damaged);
        var opened = coordinator.open(folder);
        assertEquals(1, opened.savedGames());
        assertEquals(new GameId(1, 0, 1, 1), opened.firstMissing());
        var message = String.join("\n", opened.problems());
        for (var detail : List.of("Conflict", "Unknown game", "Malformed", folder.toString(), "Restore")) {
            assertTrue(message.contains(detail), message);
        }
        assertThrows(IllegalArgumentException.class, () -> coordinator.resume(folder, 1));
        assertEquals(damaged, Files.readString(path));
    }

    @Test
    void anotherCoordinatorCannotOpenASecondDescriptorDuringPlay() throws IOException {
        var path = emptyTournament();
        Files.writeString(path, pass(1) + "incomplete");
        var other = new TournamentCoordinator(catalog);
        coordinator.resume(folder, 1, snapshot -> {
            assertThrows(IOException.class, () -> other.open(folder));
            assertThrows(IOException.class, () -> other.resume(folder, 1));
        });
        assertEquals(6, other.open(folder).savedGames());
    }

    @Test
    void fullDiskStopsAppendsAndDispatchUntilExplicitResumeHasRoom() throws IOException {
        var path = emptyTournament();
        var release = new CountDownLatch(1);
        var attempts = new ArrayList<Integer>();
        var standard = TournamentPreset.STANDARD;
        var controlled = new TournamentPreset(standard.id(), standard.version(), (id, deal, entrants) -> {
            if (id.seating() == 2) {
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }
            synchronized (attempts) {
                attempts.add(id.seating());
            }
            return new GameAttempt(id, new GameOutcome(null, 0), null);
        });
        class FullDisk extends ResultsFile.Disk {
            long space = Long.MAX_VALUE;
            int writes;
            @Override OptionalLong availableBytes(Path folder) {
                return OptionalLong.of(space);
            }
            @Override void append(FileChannel channel, ByteBuffer bytes) throws IOException {
                if (++writes == 1) {
                    channel.write(bytes.limit(5));
                    space = 0;
                    throw new IOException("Disk full");
                }
                super.append(channel, bytes);
            }
        }
        var disk = new FullDisk();
        var run = new TournamentCoordinator(catalog, () -> fail(), List.of(controlled), disk);
        var stopped = run.resume(folder, 2, snapshot -> {
            if (snapshot.state() == TournamentSnapshot.State.PAUSING) {
                assertEquals(1, snapshot.activeGames());
                assertThrows(IOException.class, () -> coordinator.resume(folder, 1));
                assertTrue(snapshot.problems().getFirst().contains(folder.toString()));
                assertTrue(snapshot.problems().getFirst().contains("Free"));
                release.countDown();
            }
        });
        assertEquals(0, stopped.savedGames());
        assertEquals(1, disk.writes);
        assertEquals(List.of(1, 2), attempts);
        assertThrows(IOException.class, () -> run.resume(folder, 1));
        assertEquals(5, Files.size(path));
        disk.space = TournamentWorkload.resumeBytes(6);
        assertEquals(6, run.resume(folder, 1).savedGames());
        assertEquals(List.of(1, 2, 1, 2, 3, 4, 5, 6), attempts);
        assertEquals(6, Files.readAllLines(path).size());
    }

    @Test
    void resumeKeepsForcedRecordWhenAcknowledgementNeverReachedDisplay() throws IOException {
        var path = emptyTournament();
        var disk = new ResultsFile.Disk() {
            @Override void append(FileChannel channel, ByteBuffer bytes) throws IOException {
                super.append(channel, bytes);
                throw new IOException("Uncertain force");
            }
        };
        var interrupted = new TournamentCoordinator(catalog, () -> fail(), List.of(TournamentPreset.STANDARD), disk);
        var stopped = interrupted.resume(folder, 1);
        assertEquals(0, stopped.savedGames());
        assertTrue(stopped.problems().getFirst().contains("Uncertain force"));
        var forced = Files.readString(path);
        assertEquals(1, coordinator.open(folder).savedGames());
        assertEquals(6, coordinator.resume(folder, 1).savedGames());
        assertEquals(6, Files.readAllLines(path).size());
        assertTrue(Files.readString(path).startsWith(forced));
    }

    @Test
    void competingResumeCannotRepairTailUnderAnotherWritersLock() throws IOException {
        var path = emptyTournament();
        var interrupted = pass(1) + "x".repeat(150_000);
        Files.writeString(path, interrupted);
        assertEquals(1, coordinator.open(folder).savedGames());
        try (var file = FileChannel.open(path, java.nio.file.StandardOpenOption.WRITE);
             var lock = file.lock()) {
            assertThrows(IOException.class, () -> coordinator.resume(folder, 1));
            assertEquals(interrupted, Files.readString(path));
        }
        assertEquals(6, coordinator.resume(folder, 1).savedGames());
        assertEquals(6, Files.readAllLines(path).size());
    }
}
