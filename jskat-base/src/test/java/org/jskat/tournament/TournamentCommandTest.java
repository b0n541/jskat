package org.jskat.tournament;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class TournamentCommandTest {
    @TempDir Path directory;
    @Test void rejectsMalformedControlsWithoutReadingConfiguration() {
        for (String[] args : new String[][] {
                {"--resume"}, {"--tournament", "missing.json", "--recover-stale-lock"},
                {"--tournament", "missing.json", "--workers", "0"},
                {"--tournament", "missing.json", "--workers", "715827883"},
                {"--tournament", "missing.json", "--verbose", "--verbose"},
                {"--tournament", "missing.json", "--developer-mode"},
                {"--tournament=missing.json"}, {"--tournament-help", "--resume"},
                {"--tournament", "missing.json", "--stall-warning-seconds", "1.5"}}) {
            var err = new ByteArrayOutputStream();
            assertThat(new TournamentCommand().execute(args, new PrintStream(OutputStream.nullOutputStream()), new PrintStream(err))).isEqualTo(2);
            assertThat(err.toString()).contains("Usage:").doesNotContain("FILE_READ");
        }
    }
    @Test void printsEverySharedConfigurationIssueInStablePathOrder() throws Exception {
        var config = Files.writeString(directory.resolve("invalid.json"), "{\"schemaVersion\":2,\"epochs\":1.5,\"unknown\":true}");
        var errors = new ByteArrayOutputStream();
        var output = new ByteArrayOutputStream();
        int exit = new TournamentCommand().execute(new String[]{"--tournament", config.toString()}, new PrintStream(output), new PrintStream(errors));
        assertThat(exit).isEqualTo(2);
        var expected = new TournamentService().read(config).issues().stream()
                .map(i -> i.severity() + " " + i.code() + " " + i.path() + ": " + i.message()).toList();
        assertThat(errors.toString().lines().toList()).containsExactlyElementsOf(expected);
        assertThat(output.toString()).contains("Status: CONFIGURATION_ERROR");
    }

    @Test void coalescesFastPublicationUpdatesButShowsStallsAndFailuresImmediately() {
        var bytes = new ByteArrayOutputStream();
        var display = new TournamentCommand.ProgressOutput(new PrintStream(bytes), false);
        for (int i = 0; i < 10; i++) {
            var metrics = new TournamentMetrics(i, Duration.ofMillis(i * 10), 10,
                    Optional.empty(), List.of(), Optional.of(UUID.randomUUID()), Optional.empty());
            display.onProgress(new TournamentProgress(TournamentProgress.State.RUNNING, 60, i, i, 0, i / 6, false, true, "Epoch reports published", metrics));
        }
        assertThat(bytes.toString().lines().count()).isEqualTo(1);
        display.onProgress(new TournamentProgress(TournamentProgress.State.RUNNING, 60, 10, 10, 0, 1, false, true, "Slow callback a", TournamentMetrics.empty(), TournamentProgress.Kind.STALL_WARNING));
        display.onProgress(new TournamentProgress(TournamentProgress.State.RUNNING, 60, 10, 10, 0, 1, false, true, "Callback unavailable", TournamentMetrics.empty(), TournamentProgress.Kind.FAILURE));
        assertThat(bytes.toString()).contains("Slow callback a", "Callback unavailable");
    }

    @Test void routineMessageWordingDoesNotBypassProgressCoalescing() {
        var bytes = new ByteArrayOutputStream();
        var display = new TournamentCommand.ProgressOutput(new PrintStream(bytes), false);
        display.onProgress(new TournamentProgress(TournamentProgress.State.RUNNING, 60, 0, 0, 0, 0,
                false, true, "First observation", TournamentMetrics.empty()));
        display.onProgress(new TournamentProgress(TournamentProgress.State.RUNNING, 60, 0, 0, 0, 0,
                false, true, "Reading /models/failure-analysis", TournamentMetrics.empty()));
        assertThat(bytes.toString().lines().count()).isEqualTo(1);
    }

    @Test void standaloneHelpIsDisplayFreeAndSuccessful() {
        var out = new ByteArrayOutputStream();
        assertThat(new TournamentCommand().execute(new String[]{"--tournament-help"}, new PrintStream(out), System.err)).isZero();
        assertThat(out.toString()).contains("--workers", "--stall-warning-seconds", "--recover-stale-lock");
        assertThat(TournamentCommand.handles(new String[]{"--developer-mode"})).isFalse();
        assertThat(TournamentCommand.handles(new String[]{"--workers=2"})).isTrue();
    }
}
