package org.jskat.tournament;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jskat.tournament.TournamentSnapshot.EloSample;
import org.jskat.tournament.TournamentSnapshot.Standing;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.jskat.tournament.TournamentRecord.JSON;

final class TournamentResults {
    private final TournamentRecord record;
    private final long recordBytes;
    private long resultBytes;
    // 0 is missing, 1 passed in, 2..4 forehand through rearhand.
    private final byte[] outcomes;
    private final int[] values;
    private final int pairs;
    private int saved;
    private final ArrayList<Standing> standings = new ArrayList<>();
    private final int eloSampleInterval;
    private final ArrayList<EloSample> eloSamples = new ArrayList<>();
    private List<EloSample> eloHistory = List.of();
    private final ArrayList<GameOutcome> comparison = new ArrayList<>(Comparison.SEATING_COUNT);
    private int cursor;
    private GameId firstMissing = GameId.FIRST;

    TournamentResults(TournamentRecord record, long recordBytes) {
        this.record = record;
        this.recordBytes = recordBytes;
        record.entrants().forEach(id -> standings.add(new Standing(id, Comparison.INITIAL_RATING, 0, 0, 0)));
        pairs = Math.toIntExact(TournamentWorkload.pairCount(record.entrants().size()));
        outcomes = new byte[record.dealCount() * pairs * Comparison.SEATING_COUNT];
        values = new int[outcomes.length];
        int totalComparisons = outcomes.length / Comparison.SEATING_COUNT;
        // Bound chart data for long schedules and tournaments with many entrants.
        int sampleBudget = Math.clamp(4000 / standings.size(), 1, 400);
        eloSampleInterval = Math.ceilDiv(totalComparisons, sampleBudget);
        recordElo(0);
    }

    static TournamentResults read(TournamentRecord record, FileChannel channel, Path folder,
                                  List<String> problems) throws IOException {
        var results = new TournamentResults(record, TournamentRecord.size(folder));
        // A result is committed only by its terminating newline. Carry a split
        // line into the next buffer and leave an incomplete final line untouched.
        var input = Channels.newInputStream(channel);
        var bytes = new byte[64 * 1024];
        long end = 0;
        long offset = 0;
        long line = 0;
        int carried = 0;
        boolean oversized = false;
        int reported = 0;
        int count;
        while ((count = input.read(bytes, carried, bytes.length - carried)) != -1) {
            int start = 0;
            for (int i = carried; i < carried + count; i++) {
                if (bytes[i] == '\n') {
                    line++;
                    try {
                        if (oversized) throw new IllegalArgumentException("Malformed oversized result");
                        results.readGame(bytes, start, i - start);
                    } catch (IllegalArgumentException damage) {
                        if (reported++ < 10) problems.add(damage.getMessage() + " at line " + line);
                    }
                    oversized = false;
                    start = i + 1;
                    end = offset + start - carried;
                }
            }
            offset += count;
            carried += count - start;
            if (carried == bytes.length) oversized = true;
            if (oversized) carried = 0;
            else System.arraycopy(bytes, start, bytes, 0, carried);
        }
        if (reported > 0) {
            problems.add("Damaged results in " + folder + " (" + reported + " records). "
                    + "Restore a verified backup or start a new tournament.");
        }
        channel.position(end);
        results.resultBytes = offset;
        return results;
    }

    void truncateIncompleteResult(FileChannel channel) throws IOException {
        resultBytes = channel.position();
        channel.truncate(resultBytes);
    }

    private void readGame(byte[] bytes, int start, int length) {
        SavedGame game;
        GameOutcome outcome;
        try {
            game = JSON.readValue(bytes, start, length, SavedGame.class);
            if (game == null || game.id() == null) throw new IllegalArgumentException();
            outcome = game.outcome();
        } catch (IOException | IllegalArgumentException malformed) {
            throw new IllegalArgumentException("Malformed result", malformed);
        }
        accept(game.id(), outcome);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record SavedGame(GameId id, Boolean passedIn, Integer declarer, Integer value) {
        GameOutcome outcome() {
            if (Boolean.TRUE.equals(passedIn) && declarer == null && value == null) return new GameOutcome(null, 0);
            if (passedIn == null && declarer != null && value != null) return new GameOutcome(declarer, value);
            throw new IllegalArgumentException("Expected either a pass or a declarer and value");
        }
    }

    void append(ResultsFile.Disk disk, FileChannel channel, GameId id, GameOutcome outcome) throws IOException {
        var game = outcome.declarer() == null ? new SavedGame(id, true, null, null)
                : new SavedGame(id, null, outcome.declarer(), outcome.value());
        var bytes = JSON.writeValueAsBytes(game);
        var buffer = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte) '\n').flip();
        try {
            disk.append(channel, buffer);
        } catch (IOException failure) {
            try {
                resultBytes = channel.position();
            } catch (IOException positionFailure) {
                failure.addSuppressed(positionFailure);
            }
            throw failure;
        }
        resultBytes += bytes.length + 1L;
        accept(id, outcome);
    }

    private int index(GameId id) {
        int n = record.entrants().size();
        if (id.deal() < 1 || id.deal() > record.dealCount() || id.first() < 0 || id.first() >= id.second()
                || id.second() >= n || id.seating() < 1 || id.seating() > Comparison.SEATING_COUNT) {
            throw new IllegalArgumentException("Unknown game " + id);
        }
        // Triangular rows of unordered pairs in saved entrant order.
        int preceding = id.first() * (2 * n - id.first() - 1) / 2;
        int pair = preceding + id.second() - id.first() - 1;
        return ((id.deal() - 1) * pairs + pair) * Comparison.SEATING_COUNT + id.seating() - 1;
    }

    boolean saved(GameId id) {
        return outcomes[index(id)] > 0;
    }

    private void accept(GameId id, GameOutcome outcome) {
        int position = index(id);
        byte code = (byte) (outcome.declarer() == null ? 1 : outcome.declarer() + 2);
        if (outcomes[position] == code && values[position] == outcome.value()) return;
        if (outcomes[position] != 0) {
            if (outcomes[position] > 0) saved--;
            outcomes[position] = -1; // No version of a disputed result can be trusted.
            throw new IllegalArgumentException("Conflicting outcomes for " + id);
        }
        outcomes[position] = code;
        values[position] = outcome.value();
        saved++;
    }

    TournamentSnapshot snapshot() {
        return snapshot(0, false, List.of());
    }

    private void recordElo(int completedComparisons) {
        eloSamples.add(new EloSample(completedComparisons, standings.stream().map(Standing::rating).toList()));
    }

    TournamentSnapshot snapshot(int active, boolean pausing, List<String> problems) {
        // Both live updates and a reopen consume the saved prefix only once.
        while (cursor < outcomes.length && outcomes[cursor] > 0) {
            int code = outcomes[cursor];
            comparison.add(new GameOutcome(code == 1 ? null : code - 2, values[cursor]));
            if (comparison.size() == Comparison.SEATING_COUNT) {
                int a = firstMissing.first();
                int b = firstMissing.second();
                var first = standings.get(a);
                var second = standings.get(b);
                var result = Comparison.rate(first.rating(), second.rating(), comparison).orElseThrow();
                standings.set(a, first.rated(result.firstRating(), result.firstPoints(), result.secondPoints()));
                standings.set(b, second.rated(result.secondRating(), result.secondPoints(), result.firstPoints()));
                int completedComparisons = (cursor + 1) / Comparison.SEATING_COUNT;
                if (completedComparisons % eloSampleInterval == 0 || cursor + 1 == outcomes.length) {
                    recordElo(completedComparisons);
                }
                comparison.clear();
            }
            cursor++;
            firstMissing = cursor == outcomes.length ? null : firstMissing.next(standings.size());
        }
        var state = saved == outcomes.length ? TournamentSnapshot.State.COMPLETED
                : active > 0 && pausing ? TournamentSnapshot.State.PAUSING
                : active > 0 ? TournamentSnapshot.State.RUNNING : TournamentSnapshot.State.PAUSED;
        if (eloHistory.size() != eloSamples.size()) eloHistory = List.copyOf(eloSamples);
        return new TournamentSnapshot(state, active, saved, outcomes.length, cursor / Comparison.SEATING_COUNT,
                outcomes.length / Comparison.SEATING_COUNT, firstMissing, standings, problems, recordBytes + resultBytes,
                eloHistory);
    }
}
