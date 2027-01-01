package org.jskat.tournament;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.jskat.tournament.TournamentSnapshot.Standing;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class TournamentResults {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();
    private final TournamentRecord record;
    // 0 is missing, 1 passed in, 2..4 forehand through rearhand.
    private final byte[] outcomes;
    private final int[] values;
    private final int pairs;
    private int saved;
    private final ArrayList<Standing> standings = new ArrayList<>();
    private final ArrayList<GameOutcome> comparison = new ArrayList<>(6);
    private int cursor;
    private GameId firstMissing = GameId.FIRST;

    TournamentResults(TournamentRecord record) {
        this.record = record;
        record.entrants().forEach(id -> standings.add(new Standing(id, Comparison.INITIAL_RATING, 0, 0, 0)));
        int n = record.entrants().size();
        pairs = n * (n - 1) / 2;
        outcomes = new byte[record.dealCount() * pairs * 6];
        values = new int[outcomes.length];
    }

    static TournamentResults read(TournamentRecord record, FileChannel channel, Path folder,
                                  List<String> problems) throws IOException {
        var results = new TournamentResults(record);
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
        return results;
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
        disk.append(channel, buffer);
        accept(id, outcome);
    }

    private int index(GameId id) {
        int n = record.entrants().size();
        if (id.deal() < 1 || id.deal() > record.dealCount() || id.first() < 0 || id.first() >= id.second()
                || id.second() >= n || id.seating() < 1 || id.seating() > 6) {
            throw new IllegalArgumentException("Unknown game " + id);
        }
        // Triangular rows of unordered pairs in saved entrant order.
        int preceding = id.first() * (2 * n - id.first() - 1) / 2;
        int pair = preceding + id.second() - id.first() - 1;
        return ((id.deal() - 1) * pairs + pair) * 6 + id.seating() - 1;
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

    TournamentSnapshot snapshot(int active, boolean pausing, List<String> problems) {
        // Both live updates and a reopen consume the saved prefix only once.
        while (cursor < outcomes.length && outcomes[cursor] > 0) {
            int code = outcomes[cursor];
            comparison.add(new GameOutcome(code == 1 ? null : code - 2, values[cursor]));
            if (comparison.size() == 6) {
                int a = firstMissing.first();
                int b = firstMissing.second();
                var first = standings.get(a);
                var second = standings.get(b);
                var result = Comparison.rate(first.rating(), second.rating(), comparison).orElseThrow();
                standings.set(a, first.rated(result.firstRating(), result.firstPoints(), result.secondPoints()));
                standings.set(b, second.rated(result.secondRating(), result.secondPoints(), result.firstPoints()));
                comparison.clear();
            }
            cursor++;
            firstMissing = cursor == outcomes.length ? null : firstMissing.next(standings.size());
        }
        var state = saved == outcomes.length ? TournamentSnapshot.State.COMPLETED
                : active > 0 && pausing ? TournamentSnapshot.State.PAUSING
                : active > 0 ? TournamentSnapshot.State.RUNNING : TournamentSnapshot.State.PAUSED;
        return new TournamentSnapshot(state, active, saved, outcomes.length, cursor / 6,
                outcomes.length / 6, firstMissing, standings, problems);
    }
}
