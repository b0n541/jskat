package org.jskat.tournament;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class TournamentWorkloadTest {
    @Test
    void previewsEveryPairOnEveryDeal() {
        var preview = TournamentWorkload.preview(List.of("A", "B", "C", "D", "E"), 100, 2);
        assertEquals(1_000, preview.comparisons());
        assertEquals(6_000, preview.games());
    }

    private static final List<String> PAIR = List.of("A", "B");

    @Test
    void rejectsInvalidSelectionsAndCounts() {
        for (var entrants : List.of(List.of(), List.of("A"), List.of("A", "A"), List.of("A", "B", "A"))) {
            assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.preview(entrants, 1, 1));
        }
        for (int invalid : List.of(0, -1)) {
            assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.preview(PAIR, invalid, 1));
            assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.preview(PAIR, 1, invalid));
        }
    }

    @Test
    void defaultsToOneFewerWorkerThanAvailableProcessorsWithAtLeastOneWorker() {
        assertEquals(Math.max(1, Runtime.getRuntime().availableProcessors() - 1), TournamentWorkload.defaultWorkers());
    }

    @Test
    void warnsOnlyForLargeAcceptedRuns() {
        assertFalse(TournamentWorkload.preview(PAIR, 166_666, 1).largeRun());
        assertTrue(TournamentWorkload.preview(PAIR, 166_667, 1).largeRun());
        assertTrue(TournamentWorkload.preview(PAIR, 1_666_666, 1).largeRun());
        assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.preview(PAIR, 1_666_667, 1));
    }

    @Test
    void rejectsOverflowInComparisonOrGameCount() {
        assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.preview(List.of("A", "B", "C"), Long.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.preview(PAIR, Long.MAX_VALUE, 1));
    }

    @Test
    void budgetsDealsAndGamesForStartAndOnlyMissingGamesForResume() {
        var preview = TournamentWorkload.preview(List.of("A", "B", "C", "D", "E"), 100, 1);
        assertEquals(106_444_800L, preview.startBytes());
        assertEquals(104_859_392L, TournamentWorkload.resumeBytes(7));
        assertEquals(104_857_600L, TournamentWorkload.resumeBytes(0));
        assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.resumeBytes(-1));
        assertThrows(IllegalArgumentException.class, () -> TournamentWorkload.resumeBytes(Long.MAX_VALUE));
    }

    @Test
    void allowsExactAndUnknownSpaceButRejectsEvenOneByteShort() throws IOException {
        var folder = Path.of("selected", "tournament");
        var preview = TournamentWorkload.preview(PAIR, 100, 1);
        for (long required : List.of(preview.startBytes(), TournamentWorkload.resumeBytes(7))) {
            TournamentWorkload.checkSpace(folder, required, OptionalLong.of(required));
            TournamentWorkload.checkSpace(folder, required, OptionalLong.empty());
            var failure = assertThrows(IOException.class,
                    () -> TournamentWorkload.checkSpace(folder, required, OptionalLong.of(required - 1)));
            assertTrue(failure.getMessage().contains(folder.toString()));
            assertTrue(failure.getMessage().contains("Free up at least 1 B"));
            assertTrue(failure.getMessage().contains("Required " + TournamentWorkload.formatBytes(required)));
        }
    }

    @Test
    void checksTheTournamentVolumeBeforeCreatingTheFolderAndOnResume(@TempDir Path parent) throws IOException {
        var folder = parent.resolve("new");
        var available = TournamentWorkload.availableBytes(folder);
        assertTrue(available.isPresent());
        org.junit.jupiter.api.Assumptions.assumeTrue(available.getAsLong() >= 105_000_000L);
        TournamentWorkload.preview(PAIR, 1, 1).checkStartSpace(folder);
        Files.createDirectory(folder);
        TournamentWorkload.checkResumeSpace(folder, 7);
    }
}
