package org.jskat.tournament;

import org.jskat.util.Card;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Blocking operations intended for use off the application thread. */
public final class TournamentCoordinator {
    private static final String RESULTS = "results.jsonl";
    private final EntrantCatalog catalog;
    private final Supplier<Deal> generator;

    public TournamentCoordinator(EntrantCatalog catalog) {
        this(catalog, TournamentCoordinator::shuffle);
    }

    public TournamentCoordinator(EntrantCatalog catalog, Supplier<Deal> generator) {
        this.catalog = catalog;
        this.generator = generator;
    }

    public TournamentSnapshot open(Path folder) throws IOException {
        var record = TournamentRecord.read(folder);
        return TournamentResults.read(record, folder.resolve(RESULTS)).snapshot();
    }

    public TournamentSnapshot start(Path folder, List<EntrantIdentity> selection, int deals, int workers)
            throws IOException {
        var ids = List.copyOf(selection);
        var workload = TournamentWorkload.preview(ids, deals, workers);
        if (workers != 1) throw new IllegalArgumentException("Only a single worker is supported");
        verify(ids);
        workload.checkStartSpace(folder);
        Files.createDirectories(folder);
        try (var files = Files.list(folder)) {
            if (files.findAny().isPresent()) {
                throw new IOException("Choose a fresh tournament directory: " + folder);
            }
        }
        try (var channel = FileChannel.open(folder.resolve(RESULTS), CREATE_NEW, WRITE);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Tournament already locked: " + folder);
            verify(ids);
            workload.checkStartSpace(folder);
            var entrants = catalog.resolve(ids);
            var record = TournamentRecord.create(folder, ids, deals, workers, generator);
            var results = new TournamentResults(record);
            for (int number = 1; number <= deals; number++) {
                var deal = record.deals().get(number);
                for (int first = 0; first < entrants.size(); first++) {
                    for (int second = first + 1; second < entrants.size(); second++) {
                        for (int seat = 1; seat <= 6; seat++) {
                            var id = new GameId(number, first, second, seat);
                            var attempt = Comparison.play(id, deal, entrants);
                            if (attempt.failure() != null) {
                                throw new IOException("Failed game " + id, attempt.failure());
                            }
                            results.append(channel, id, attempt.outcome());
                        }
                    }
                }
            }
            return results.snapshot();
        } catch (OverlappingFileLockException conflict) {
            throw new IOException("Tournament already locked: " + folder, conflict);
        }
    }

    private void verify(List<EntrantIdentity> ids) {
        var problems = catalog.verify(ids);
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("\n", problems));
    }

    private static Deal shuffle() {
        var deck = new ArrayList<>(List.of(Card.values()));
        Collections.shuffle(deck);
        return new Deal(deck.subList(0, 10), deck.subList(10, 20), deck.subList(20, 30), deck.subList(30, 32));
    }
}
