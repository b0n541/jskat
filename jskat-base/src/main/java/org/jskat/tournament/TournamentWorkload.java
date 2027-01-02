package org.jskat.tournament;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.Collection;
import java.util.HashSet;
import java.util.OptionalLong;

public final class TournamentWorkload {
    static final long MAX_GAMES = 10_000_000;
    private static final long RESERVE_BYTES = 100L * 1024 * 1024;
    private static final long BYTES_PER_DEAL = 512;
    private static final long BYTES_PER_GAME = 256;

    private final long startBytes;
    private final long comparisons;
    private final long games;

    static long pairCount(long entrants) {
        return Math.multiplyExact(entrants, entrants - 1) / 2;
    }

    private TournamentWorkload(long entrants, long deals) {
        comparisons = Math.multiplyExact(deals, pairCount(entrants));
        games = Math.multiplyExact(comparisons, Comparison.SEATING_COUNT);
        if (games > MAX_GAMES) {
            throw new IllegalArgumentException("Schedule exceeds 10,000,000 games. Reduce deals or entrants.");
        }
        startBytes = Math.addExact(resumeBytes(games), Math.multiplyExact(deals, BYTES_PER_DEAL));
    }

    public long startBytes() {
        return startBytes;
    }

    public static long resumeBytes(long missingGames) {
        if (missingGames < 0 || missingGames > MAX_GAMES) {
            throw new IllegalArgumentException("Missing games must be between 0 and 10,000,000.");
        }
        return Math.addExact(RESERVE_BYTES, Math.multiplyExact(missingGames, BYTES_PER_GAME));
    }

    public static TournamentWorkload preview(Collection<?> entrants, long deals, int workers) {
        var identities = new HashSet<>(entrants);
        if (identities.size() < 2 || identities.size() != entrants.size() || identities.contains(null)) {
            throw new IllegalArgumentException("Select at least two distinct entrants without duplicates.");
        }
        if (deals <= 0) {
            throw new IllegalArgumentException("Deal count must be a positive integer.");
        }
        if (workers <= 0) {
            throw new IllegalArgumentException("Worker limit must be a positive integer.");
        }
        try {
            return new TournamentWorkload(entrants.size(), deals);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Schedule size overflow. Reduce deals or entrants.", overflow);
        }
    }

    public long comparisons() {
        return comparisons;
    }

    public boolean largeRun() {
        return games > 1_000_000;
    }

    public static int defaultWorkers() {
        return Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
    }

    public long games() {
        return games;
    }

    public static String formatBytes(long bytes) {
        String[] units = {"B", "KB", "MB", "GB", "TB", "PB", "EB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1000 && unit < units.length - 1) {
            value /= 1000;
            unit++;
        }
        var format = NumberFormat.getNumberInstance();
        format.setMaximumFractionDigits(1);
        return format.format(value) + " " + units[unit];
    }

    public static void checkSpace(Path folder, long requiredBytes, OptionalLong availableBytes) throws IOException {
        if (availableBytes.isPresent() && availableBytes.getAsLong() < requiredBytes) {
            throw new IOException("Insufficient space for " + folder + ". Free up at least "
                    + formatBytes(requiredBytes - availableBytes.getAsLong()) + " and retry. Required "
                    + formatBytes(requiredBytes) + ", available " + formatBytes(availableBytes.getAsLong()) + ".");
        }
    }

    public void checkStartSpace(Path folder) throws IOException {
        checkSpace(folder, startBytes, availableBytes(folder));
    }

    public static void checkResumeSpace(Path folder, long missingGames) throws IOException {
        checkSpace(folder, resumeBytes(missingGames), availableBytes(folder));
    }

    public static OptionalLong availableBytes(Path folder) {
        Path candidate = folder.toAbsolutePath();
        while (candidate != null) {
            try {
                return OptionalLong.of(Files.getFileStore(candidate).getUsableSpace());
            } catch (NoSuchFileException missing) {
                // A new tournament folder inherits the volume of its nearest existing parent.
                candidate = candidate.getParent();
            } catch (IOException | UnsupportedOperationException | SecurityException unknown) {
                return OptionalLong.empty();
            }
        }
        return OptionalLong.empty();
    }
}
