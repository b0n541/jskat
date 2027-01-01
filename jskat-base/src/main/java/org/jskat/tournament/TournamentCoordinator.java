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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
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
        return start(folder, selection, deals, workers, snapshot -> {});
    }

    /** Publishes immutable snapshots on the coordinating thread. */
    public TournamentSnapshot start(Path folder, List<EntrantIdentity> selection, int deals, int workers,
                                    Consumer<TournamentSnapshot> progress) throws IOException {
        var ids = List.copyOf(selection);
        var workload = TournamentWorkload.preview(ids, deals, workers);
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
            return play(record, new TournamentResults(record), entrants, workers, channel, progress);
        } catch (OverlappingFileLockException conflict) {
            throw new IOException("Tournament already locked: " + folder, conflict);
        }
    }

    private TournamentSnapshot play(TournamentRecord record, TournamentResults results, List<Entrant> entrants,
                                    int workers, FileChannel channel, Consumer<TournamentSnapshot> progress) throws IOException {
        try (var pool = Executors.newFixedThreadPool(workers)) {
            var completed = new ExecutorCompletionService<GameAttempt>(pool);
            var next = GameId.FIRST;
            int active = 0;
            while (true) {
                while (active < workers && next.deal() <= record.dealCount()) {
                    var id = next;
                    var deal = record.deals().get(id.deal());
                    completed.submit(() -> Comparison.play(id, deal, entrants));
                    active++;
                    next = id.next(entrants.size());
                }
                var snapshot = results.snapshot(active);
                progress.accept(snapshot);
                if (active == 0) return snapshot;
                var attempt = completed.take().get();
                active--;
                if (attempt.failure() != null) {
                    throw new IOException("Failed game " + attempt.id(), attempt.failure());
                }
                results.append(channel, attempt.id(), attempt.outcome());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Tournament interrupted", interrupted);
        } catch (ExecutionException failed) {
            throw new IOException("Tournament worker failed", failed.getCause());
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
