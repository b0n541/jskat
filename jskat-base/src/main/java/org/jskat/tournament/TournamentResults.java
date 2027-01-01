package org.jskat.tournament;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jskat.tournament.TournamentSnapshot.Standing;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

final class TournamentResults {
    private static final ObjectMapper JSON = new ObjectMapper();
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

    static TournamentResults read(TournamentRecord record, FileChannel channel) throws IOException {
        var results = new TournamentResults(record);
        // A result is committed only by its terminating newline. Carry a split
        // line into the next buffer and leave an incomplete final line untouched.
        var input = Channels.newInputStream(channel);
        var bytes = new byte[64 * 1024];
        int carried = 0;
        int count;
        while ((count = input.read(bytes, carried, bytes.length - carried)) != -1) {
            if (count == 0) throw new IOException("Oversized result");
            int start = 0;
            for (int i = carried; i < carried + count; i++) {
                if (bytes[i] == '\n') {
                    var game = JSON.readValue(bytes, start, i - start, SavedGame.class);
                    results.accept(game.id(), game.outcome());
                    start = i + 1;
                }
            }
            carried += count - start;
            System.arraycopy(bytes, start, bytes, 0, carried);
        }
        channel.position(channel.position() - carried);
        return results;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record SavedGame(GameId id, Boolean passedIn, Integer declarer, Integer value) {
        GameOutcome outcome() {
            return Boolean.TRUE.equals(passedIn) ? new GameOutcome(null, 0) : new GameOutcome(declarer, value);
        }
    }

    void append(FileChannel channel, GameId id, GameOutcome outcome) throws IOException {
        var game = outcome.declarer() == null ? new SavedGame(id, true, null, null)
                : new SavedGame(id, null, outcome.declarer(), outcome.value());
        var bytes = JSON.writeValueAsBytes(game);
        var buffer = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte) '\n').flip();
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
        channel.force(true);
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
        return outcomes[index(id)] != 0;
    }

    private void accept(GameId id, GameOutcome outcome) {
        int position = index(id);
        if (outcomes[position] != 0) {
            throw new IllegalArgumentException("Duplicate game " + id);
        }
        outcomes[position] = (byte) (outcome.declarer() == null ? 1 : outcome.declarer() + 2);
        values[position] = outcome.value();
        saved++;
    }

    TournamentSnapshot snapshot() {
        return snapshot(0, false, List.of());
    }

    TournamentSnapshot snapshot(int active, boolean pausing, List<String> problems) {
        // Both live updates and a reopen consume the saved prefix only once.
        while (cursor < outcomes.length && outcomes[cursor] != 0) {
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
